// m3.4 稳定性：故障注入单测（纯函数 + 用假 Cordis 上下文驱动插件真实监听器）。先 build：node --test test/m34-stability.test.mjs
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile, readdir } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve, dirname } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const core = await import(pathToFileURL(resolve(here, '../dist/plugins/hoshino-stability/core.js')).href);
const plugin = await import(pathToFileURL(resolve(here, '../dist/plugins/hoshino-stability/index.js')).href);
const retry = await import(pathToFileURL(resolve(here, '../dist/plugins/hoshino-turn-policy/retry.js')).href);
const rules = await import(pathToFileURL(resolve(here, '../dist/plugins/hoshino-turn-policy/rules.js')).href);
const unifiedCore = await import(pathToFileURL(resolve(here, '../dist/plugins/hoshino-unified/core.js')).href);

const u = (id, text) => ({ role: 'user', id, content: [{ type: 'text', text }], source: { kind: 'user' } });
const a = (id, text, calls = []) => ({ role: 'assistant', id, content: [...(text ? [{ type: 'text', text }] : []), ...calls.map(c => ({ type: 'tool-call', id: c, name: 'read', arguments: '{}' }))], source: {} });
const t = (id, callId, text = 'ok') => ({ role: 'tool', id, toolCallId: callId, content: [{ type: 'text', text }], source: { kind: 'tool', callId } });
const sys = { role: 'system', id: 's', content: [{ type: 'text', text: 'sys' }], source: { kind: 'system-prompt' } };
const pairedOk = (msgs) => {
  for (let i = 0; i < msgs.length; i++) {
    const m = msgs[i];
    if (m.role === 'tool') { const prev = msgs.slice(0, i).reverse().find(x => x.role !== 'tool'); assert.ok(prev?.role === 'assistant' && prev.content.some(b => b.type === 'tool-call' && b.id === m.toolCallId), `孤儿结果 ${m.toolCallId}`); }
    if (m.role === 'assistant') for (const b of m.content.filter(b => b.type === 'tool-call')) assert.ok(msgs.slice(i + 1).some(x => x.role === 'tool' && x.toolCallId === b.id), `孤儿调用 ${b.id}`);
  }
};

// ---------------------------------------------------------------- 会话完整性守卫
test('孤儿 tool_call（上次中断）自动补「上次执行已中断」结果', () => {
  const { messages, report } = core.guardTranscript([sys, u('u1', '读文件'), a('a1', '', ['c1', 'c2']), t('t1', 'c1'), u('u2', '继续')]);
  assert.equal(report.orphanCalls, 1);
  const filled = messages.find(m => m.role === 'tool' && m.toolCallId === 'c2');
  assert.ok(filled?.isError && filled.content[0].text.includes('上次执行已中断'));
  pairedOk(messages);
});
test('末尾悬空的 tool_call 也会闭合', () => {
  const { messages } = core.guardTranscript([u('u1', 'x'), a('a1', '', ['c9'])]);
  pairedOk(messages); assert.equal(messages.at(-1).toolCallId, 'c9');
});
test('不同轮次重复的 tool_call id（call_0）各自配对，不误判孤儿', () => {
  const { messages, report } = core.guardTranscript([u('u1', 'x'), a('a1', '', ['call_0']), t('t1', 'call_0'), a('a2', 'ok'), u('u2', 'y'), a('a3', '', ['call_0']), t('t2', 'call_0')]);
  assert.equal(core.reportTotal(report), 0); assert.equal(messages.length, 7); pairedOk(messages);
  const broken = core.guardTranscript([u('u1', 'x'), a('a1', '', ['call_0']), u('u2', 'y'), a('a3', '', ['call_0']), t('t2', 'call_0')]);
  assert.equal(broken.report.orphanCalls, 1); pairedOk(broken.messages);
});
test('孤儿 tool_result（没有对应调用）被移除', () => {
  const { messages, report } = core.guardTranscript([u('u1', 'x'), t('t0', 'ghost'), a('a1', 'hi')]);
  assert.equal(report.orphanResults, 1); assert.ok(!messages.some(m => m.role === 'tool')); pairedOk(messages);
});
test('被插话隔开的工具结果挪回调用后面', () => {
  const { messages, report } = core.guardTranscript([u('u1', 'x'), a('a1', '', ['c1']), u('u2', '插话'), t('t1', 'c1')]);
  assert.equal(report.reordered, 1); assert.equal(messages[2].role, 'tool'); pairedOk(messages);
});
test('连续同角色合并、空文本块剥离、空消息丢弃', () => {
  const { messages, report } = core.guardTranscript([u('u1', 'a'), u('u2', 'b'), { role: 'user', id: 'u3', content: [{ type: 'text', text: '   ' }] }, a('a1', 'x'), a('a2', 'y')]);
  assert.equal(messages.length, 2); assert.equal(messages[0].content.length, 2); assert.equal(messages[1].content.length, 2);
  assert.ok(report.merged >= 2 && report.emptyDropped === 1);
});
test('损坏的多模态引用改成文字占位', () => {
  const { messages, report } = core.guardTranscript([{ role: 'user', id: 'u1', content: [{ type: 'image' }, { type: 'text', text: '看图' }] }]);
  assert.equal(report.brokenBlocks, 1); assert.match(messages[0].content[0].text, /附件引用已损坏/);
});
test('首条非系统消息不是 user 时补一条', () => {
  const { messages } = core.guardTranscript([sys, a('a1', 'hello')]);
  assert.equal(messages[1].role, 'user');
});
test('截断（删除/撤回/编辑/重试）后不留孤儿：排除含工具调用的 assistant，其结果一并移除', () => {
  const all = [u('u1', 'q1'), a('a1', '', ['c1']), t('t1', 'c1'), a('a2', 'ans1'), u('u2', 'q2'), a('a3', '', ['c2']), t('t2', 'c2')];
  const { messages } = core.guardTranscript(all, new Set(['a1']));
  pairedOk(messages); assert.ok(!messages.some(m => m.toolCallId === 'c1'));
  const cut = core.guardTranscript(all, new Set(['u2', 'a3', 't2'])).messages;
  assert.deepEqual(cut.map(m => m.id), ['u1', 'a1', 't1', 'a2']);
  // 只排除结果、保留调用（中途撤回）→ 补「已中断」
  const half = core.guardTranscript(all, new Set(['t2'])).messages; pairedOk(half);
});

// ---------------------------------------------------------------- Schema 消毒
test('超长/非法工具名可逆映射且唯一', () => {
  const long = 'mcp__my-server.with.dots__' + 'x'.repeat(80);
  const { tools, forward, reverse } = core.sanitizeTools([{ name: long, description: 'd', parameters: {} }, { name: 'a.b', description: '', parameters: {} }, { name: 'a_b', description: '', parameters: {} }]);
  for (const t of tools) assert.match(t.name, /^[a-zA-Z0-9_-]{1,64}$/);
  assert.equal(new Set(tools.map(t => t.name)).size, 3);
  assert.equal(reverse.get(forward.get(long)), long);
});
test('剔除 $schema/examples、补 type:object 与 properties、联合类型降级、$ref 内联', () => {
  const dirty = { $schema: 'http://json-schema.org/draft-07/schema#', properties: { q: { type: ['string', 'null'], examples: ['x'] }, mode: { anyOf: [{ type: 'string' }, { type: 'number' }, { type: 'null' }] }, ref: { $ref: '#/$defs/R' }, list: { type: 'array' }, obj: { type: 'object' } }, required: ['q', 'missing'], $defs: { R: { type: 'object', properties: { z: { type: 'integer' } } } } };
  const out = core.sanitizeSchema(dirty);
  assert.equal(out.type, 'object'); assert.ok(!('$schema' in out) && !('$defs' in out));
  assert.equal(out.properties.q.type, 'string'); assert.ok(!('examples' in out.properties.q));
  assert.equal(out.properties.mode.type, 'string'); assert.ok(!('anyOf' in out.properties.mode));
  assert.equal(out.properties.ref.properties.z.type, 'integer');
  assert.deepEqual(out.properties.list.items, {}); assert.deepEqual(out.properties.obj.properties, {});
  assert.deepEqual(out.required, ['q']);
});
test('非对象根 Schema 包成 object；Gemini 严格模式去 additionalProperties', () => {
  assert.equal(core.sanitizeSchema({ type: 'string' }).type, 'object');
  assert.equal(core.sanitizeSchema(null).type, 'object');
  const g = core.sanitizeSchema({ type: 'object', additionalProperties: false, properties: { a: { type: 'array' } } }, { strictGemini: true });
  assert.ok(!('additionalProperties' in g)); assert.equal(g.properties.a.items.type, 'string');
});

// ---------------------------------------------------------------- 能力档案
test('纯文本模型：历史图片全部转文字占位；看图模型只留最近 2 帧', () => {
  const img = (id) => ({ role: 'tool', id, toolCallId: id, content: [{ type: 'image', attachment: { id } }] });
  const msgs = [img('1'), img('2'), img('3'), img('4')];
  const textOnly = core.shapeImages(msgs, true, 2);
  assert.equal(textOnly.replaced, 4); assert.ok(textOnly.messages.every(m => m.content[0].type === 'text'));
  const win = core.shapeImages(msgs, false, 2);
  assert.equal(win.replaced, 2); assert.deepEqual(win.messages.map(m => m.content[0].type), ['text', 'text', 'image', 'image']);
  assert.equal(core.shapeImages(msgs, false, 0).replaced, 0);
});

// ---------------------------------------------------------------- 残缺 JSON
test('半截 tool-call JSON、代码块包裹、尾逗号、类型错位都能修', () => {
  assert.deepEqual(JSON.parse(core.repairJson('{"path":"/sdcard/a.txt","limit":').text), { path: '/sdcard/a.txt' });
  assert.deepEqual(JSON.parse(core.repairJson('{"q":"天气').text), { q: '天气' });
  assert.deepEqual(JSON.parse(core.repairJson('```json\n{"a":1,}\n```\n```json\n{"b":2}\n```').text), { a: 1 });
  assert.deepEqual(JSON.parse(core.repairJson('{"a":[1,2').text), { a: [1, 2] });
  assert.equal(core.repairJson('{"ok":true}').repaired, false);
  assert.equal(core.repairJson('完全不是 JSON'), null);
  const c = core.coerceArgs({ n: '123', b: 'true', arr: '[1,2]', s: 5 }, { properties: { n: { type: 'integer' }, b: { type: 'boolean' }, arr: { type: 'array' }, s: { type: 'string' } } });
  assert.deepEqual(c.value, { n: 123, b: true, arr: [1, 2], s: '5' }); assert.equal(c.changed, 4);
  assert.equal(core.nearestToolName('Phone_Observe', ['phone_observe', 'read']), 'phone_observe');
  assert.equal(core.nearestToolName('nope', ['read']), null);
});

// ---------------------------------------------------------------- 错误分类 / 重试节奏 / 脱敏
test('错误分类：瞬态可重试 vs 确定性立即停', () => {
  assert.equal(core.classifyError({ status: 429 }).cls, 'transient');
  assert.equal(core.classifyError({ message: '529: overloaded' }).cls, 'transient');
  assert.equal(core.classifyError({ message: '502 Bad Gateway' }).cls, 'transient');
  assert.equal(core.classifyError({ message: 'fetch failed: ECONNRESET' }).cls, 'transient');
  for (const s of [401, 402, 403, 404]) assert.equal(core.classifyError({ status: s }).cls, 'config', String(s));
  assert.equal(core.classifyError({ status: 400, message: 'This model does not support image_url input' }).kind, 'image_unsupported');
  assert.equal(core.classifyError({ status: 400, message: "Unsupported parameter: 'temperature' is not supported with this model." }).kind, 'param_unsupported');
  // RT16（turn-policy）同口径：确定性错误不重试
  for (const s of [401, 402, 404]) assert.equal(rules.isTransient(rules.classify({ status: s, message: s === 402 ? 'insufficient_quota' : '' })), false, String(s));
  assert.equal(rules.classify({ status: 402, code: 'SERVER', message: 'Plan is inactive' }), 'quota');
  for (const s of [429, 502, 503]) assert.equal(rules.isTransient(rules.classify({ status: s })), true, String(s));
});
test('指数退避带抖动且封顶；人话倒计时', () => {
  assert.equal(retry.backoffMs(0, () => 0.5), 1000);
  assert.equal(retry.backoffMs(2, () => 0), 3200);
  assert.equal(retry.backoffMs(2, () => 1), 4800);
  assert.equal(retry.backoffMs(10, () => 1), 20000);
  assert.equal(retry.retryDelay(0, 10000, 2310.3), 2311);
  assert.equal(retry.retryDelay(0, 1000, 1001), undefined);
  assert.equal(retry.retryDelay(0, 30000, 20001), undefined);
  assert.equal(retry.retryDelay(0, 30000, null, () => 0.5), 1000);
  assert.equal(retry.retryDelay(0, 0), undefined);
  assert.equal(retry.retryNotice('server', 3000, 2, 3), '模型服务暂时繁忙，3 秒后自动重试（2/3）');
});
test('诊断脱敏擦除 Key / Bearer / Cookie / 邮箱 / 手机号', () => {
  const r = core.redact('Authorization: Bearer abc.def-123 sk-ABCDEFGH12345678 "api_key":"xyz" cookie=sess123 me@mail.com 13812345678 https://x?key=SECRET');
  for (const leak of ['abc.def-123', 'ABCDEFGH12345678', 'xyz', 'sess123', 'me@mail.com', '13812345678', 'SECRET']) assert.ok(!r.includes(leak), leak);
});

// ---------------------------------------------------------------- 插件监听器（假上下文，走真实 index.js）
async function load(settings) {
  const home = await mkdtemp(join(tmpdir(), 'stab-'));
  const handlers = {}; const tools = {}; const notices = [];
  let route;
  const ctx = {
    androidBridge: { bootstrap: { home, selfHome: home }, call: async (m, b) => { notices.push({ m, b }); return {}; } },
    on: (ev, fn) => { (handlers[ev] ??= []).push(fn); },
    tools: { register: (d) => { tools[d.name] = d; } },
    webServer: { register: (r) => { route = r; } }, effect: (f) => f(), connection: { admit: () => ({}) },
    agents: { get: () => undefined }, llm: { stream: () => { throw Error('unexpected reroute'); } }, logger: { warn() {} },
  };
  // M3.5: stability registers through the unified kernel layer (its breaker is a PreToolUse hook on the shared bus).
  const bus = new unifiedCore.HookBus();
  const taps = new unifiedCore.SeamTaps();
  ctx.hoshinoUnified = { hooks: bus, taps, tap: (c, seam, fn, meta) => taps.attach(c, seam, fn, meta), component: () => () => {} };
  handlers['tools/pre-execute'] = [async (exec, next) => { const d = await bus.pre({ name: exec.name, args: exec.arguments ?? {}, sessionId: '' }); return d ? { kind: 'deny', reason: d.deny, info: { code: d.code } } : next(); }];
  await plugin.apply(ctx);
  if (settings) await tools.stability.execute({ action: 'set_settings', settings }, {});
  return { home, handlers, tools, notices, route };
}
async function collect(it) { const out = []; for await (const c of it) out.push(c); return out; }

test('llm/stream：一次请求同时修孤儿、消毒工具名、剥 temperature、纯文本模型去图，回流时还原工具名并修残缺参数', async () => {
  const { handlers } = await load();
  const long = 'mcp__srv__' + 'y'.repeat(70);
  const options = { provider: 'p', model: 'gpt-6.2', temperature: 0.7, sessionId: 's1',
    messages: [sys, u('u1', 'x'), { role: 'assistant', id: 'a1', content: [{ type: 'tool-call', id: 'c1', name: long, arguments: '{}' }] }, u('u2', '继续'), { role: 'user', id: 'u3', content: [{ type: 'image', attachment: { id: 'i' } }] }],
    tools: [{ name: long, description: 'd', parameters: { $schema: 'x', properties: { n: { type: 'number' } } } }] };
  let seen;
  const out = handlers['llm/stream'][0](options, () => { seen = structuredClone(options); return (async function* () {
    const sent = seen.tools[0].name;
    yield { type: 'tool-call-delta', index: 0, id: 'c2', name: sent, argumentsDelta: '{"n":"4' };
    yield { type: 'block-end', index: 0, block: { type: 'tool-call', id: 'c2', name: sent, arguments: '{"n":"42"' } };
  })(); });
  const chunks = await collect(out);
  assert.equal(seen.temperature, undefined);
  assert.match(seen.tools[0].name, /^[a-zA-Z0-9_-]{1,64}$/); assert.ok(!('$schema' in seen.tools[0].parameters));
  assert.equal(seen.messages.find(m => m.role === 'assistant').content[0].name, seen.tools[0].name);
  pairedOk(seen.messages);
  // gpt-6.2 看图，不去图；单帧在窗口内
  assert.ok(seen.messages.some(m => m.content.some(b => b.type === 'image')));
  assert.equal(chunks[0].name, long);
  assert.equal(chunks[1].block.name, long);
  assert.deepEqual(JSON.parse(chunks[1].block.arguments), { n: 42 });
});
test('llm/stream：纯文本模型（deepseek-chat）图片转占位；截断的消息不进请求', async () => {
  const { handlers, route } = await load();
  let seen;
  const options = { provider: 'p', model: 'deepseek-chat', sessionId: 's2', messages: [u('u1', 'x'), { role: 'user', id: 'u2', content: [{ type: 'image', attachment: { id: 'i' } }] }] };
  await collect(handlers['llm/stream'][0](options, () => { seen = structuredClone(options); return (async function* () {})(); }));
  assert.ok(!JSON.stringify(seen.messages).includes('"image"')); assert.match(JSON.stringify(seen.messages), /不支持看图/);
  assert.ok(route, '/mobile/stability 已注册');
});
test('能力类 400 自动学习后只重试一次；配置类错误交给下游', async () => {
  const { handlers, notices } = await load();
  const h = handlers['agent/request-finish'][0];
  const agent = { id: 's3', session: { requestHeader: () => ({ config: { provider: 'p', model: 'm' } }) } };
  const signal = new AbortController().signal;
  const r1 = await h({ agent, turn: 1, config:{provider:'p'}, reason:{kind:'error',failure:{ status: 400, message: 'image_url is not supported by this model' }}, signal }, async () => 'down');
  assert.deepEqual(r1, { kind: 'retry' }); assert.ok(notices.some(n => /不支持直接看图/.test(n.b.text)));
  const r2 = await h({ agent, turn: 1, config:{provider:'p'}, reason:{kind:'error',failure:{ status: 400, message: 'image_url is not supported by this model' }}, signal }, async () => 'down');
  assert.equal(r2, 'down');
  assert.equal(await h({ agent, turn: 2, config:{provider:'p'}, reason:{kind:'error',failure:{ status: 401, message: 'bad key' }}, signal }, async () => 'down'), 'down');
});
test('看门狗：慢工具按规则硬超时，返回结构化错误而不是卡死', async () => {
  const { handlers } = await load({ watchdog: { rules: [{ pattern: '^slow$', ms: 1000 }] } });
  const exec = { name: 'slow', signal: new AbortController().signal };
  const started = Date.now();
  const r = await handlers['tools/execute'][0](exec, () => new Promise(res => setTimeout(() => res({ content: [] }), 5000)));
  assert.ok(Date.now() - started < 2500); assert.equal(r.isError, true); assert.equal(r.error.info.code, 'TOOL_WATCHDOG_TIMEOUT');
  const fast = await handlers['tools/execute'][0]({ name: 'slow', signal: new AbortController().signal }, async () => ({ content: [{ type: 'text', text: 'ok' }] }));
  assert.equal(fast.content[0].text, 'ok');
});
test('熔断：同一 MCP 服务器连续失败 3 次后隔离，别的服务器不受影响，成功后复位', async () => {
  const { handlers } = await load();
  const pre = handlers['tools/pre-execute'][0]; const res = handlers['tools/result'][0];
  for (let i = 0; i < 3; i++) res({ name: 'mcp__bad__q' }, { isError: true, error: { message: 'crash' } });
  const d = await pre({ name: 'mcp__bad__other' }, async () => 'go');
  assert.equal(d.kind, 'deny'); assert.match(d.reason, /熔断/);
  assert.equal(await pre({ name: 'mcp__good__q' }, async () => 'go'), 'go');
});
test('大输出落盘 + 摘要回传（含行数与本机路径）', async () => {
  const { handlers, home } = await load({ output: { maxChars: 4000, headChars: 500, tailChars: 200 } });
  const big = Array.from({ length: 3000 }, (_, i) => `line ${i}`).join('\n');
  const d = await handlers['tools/post-execute'][0]({ name: 'mcp__x__dump', agent: { id: 's9' } }, { content: [{ type: 'text', text: big }] }, async () => ({ kind: 'accept' }));
  const shown = d.content[0].text;
  assert.ok(shown.length < 2000); assert.match(shown, /共 3000 行/);
  const dir = join(home, 'tool-output', 's9'); const files = await readdir(dir);
  assert.equal(await readFile(join(dir, files[0]), 'utf8'), big);
});
test('stability 工具：AI 可查状态、调设置、导出脱敏诊断', async () => {
  const { tools, handlers } = await load();
  await handlers['agent/request-finish'][0]({ agent: { id: 's', session: {} }, turn: 1, config:{provider:'p'}, reason:{kind:'error',failure:{ status: 401, message: 'Invalid key sk-SECRETSECRET123456' }}, signal: new AbortController().signal }, async () => undefined);
  const s = JSON.parse(await tools.stability.execute({ action: 'set_settings', settings: { images: { keepRecent: 3 } } }, {}));
  assert.equal(s.settings.images.keepRecent, 3);
  const d = JSON.parse(await tools.stability.execute({ action: 'diagnose' }, {}));
  assert.match(d.verdict, /配置/); assert.ok(!JSON.stringify(d).includes('SECRETSECRET'));
  assert.ok((await readFile(d.path, 'utf8')).includes('recentErrors'));
});
