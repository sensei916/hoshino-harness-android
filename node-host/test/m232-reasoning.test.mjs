// m2.32 推理等级滑块 + Ultra：纯逻辑（各模型档位映射、子代理保底、提示词策略、并发池的并发/超时/取消）
// + 真内核端到端（node-host 真实启动路径、原版 dsh 子代理运行时、mock OpenAI 兼容模型）：
//   Ultra 才看得到 subagent_batch；Ultra 下主代理派 3 个子代理，并发上限 2 生效、子代理推理等级保底「高」、结果汇总回主代理、
//   subagent-progress 把每个子代理的步骤推给 App；非原生推理模型注入「深度思考」提示词；reasoning_level 查询/设置。
// 先 build（读 dist/）：node --test test/m232-reasoning.test.mjs
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
import {mkdtemp, mkdir, rm, access} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join, resolve, dirname} from 'node:path';
import {fileURLToPath, pathToFileURL} from 'node:url';
import {once} from 'node:events';
import {setTimeout as pause} from 'node:timers/promises';
import WebSocket from 'ws';

const here = dirname(fileURLToPath(import.meta.url));
const core = await import(pathToFileURL(resolve(here, '../dist/plugins/hoshino-reasoning/core.js')).href);
const mask = await import(pathToFileURL(resolve(here, '../dist/plugins/hoshino-m2/tool-mask.js')).href);

test('档位映射：原生推理模型取「不高于所选档」的最高一档，Max/Ultra 取最高', () => {
  const {wireEffort} = core;
  // Claude Opus 4.6 式：low/medium/high/max（无 xhigh）
  const opus46 = ['low', 'medium', 'high', 'max'];
  assert.equal(wireEffort('xhigh', opus46), 'high');
  assert.equal(wireEffort('max', opus46), 'max');
  assert.equal(wireEffort('ultra', opus46), 'max');
  assert.equal(wireEffort('off', opus46), undefined);
  // OpenAI GPT-5 式：minimal/low/medium/high
  const gpt5 = ['minimal', 'low', 'medium', 'high'];
  assert.equal(wireEffort('max', gpt5), 'high');
  assert.equal(wireEffort('ultra', gpt5), 'high');
  assert.equal(wireEffort('low', gpt5), 'low');
  // ChatGPT codex 式：low/medium/high/xhigh
  assert.equal(wireEffort('ultra', ['low', 'medium', 'high', 'xhigh']), 'xhigh');
  // 只有 high 的模型（DeepSeek 式）：低档也只能发它有的最低档
  assert.equal(wireEffort('low', ['high', 'max']), 'high');
  // 未声明：按档原样发（routes.ts 的默认集合里 xhigh/max 由内核再映射）
  assert.equal(wireEffort('ultra', undefined), 'max');
  assert.equal(wireEffort('medium', []), 'medium');
});

test('子代理保底等级：高（≥high 的最低档）或 Max（最高档）；非原生模型不发参数', () => {
  const {childEffort} = core;
  assert.equal(childEffort('high', ['low', 'medium', 'high', 'max'], 'max'), 'high');
  assert.equal(childEffort('max', ['low', 'medium', 'high', 'max'], 'max'), 'max');
  assert.equal(childEffort('high', ['low', 'medium', 'high', 'xhigh'], 'xhigh'), 'high');
  assert.equal(childEffort('high', ['low', 'medium'], 'medium'), 'medium', '模型最高只有 medium 时只能给到它的最高');
  assert.equal(childEffort('high', ['xhigh', 'max'], 'max'), 'xhigh');
  assert.equal(childEffort('high', undefined, 'max'), 'high');
  assert.equal(childEffort('max', undefined, 'max'), 'max');
  assert.equal(childEffort('high', ['low', 'high'], undefined), undefined);
});

test('提示词策略：非原生模型按档加深度思考；Ultra 编排说明带并发与保底', () => {
  assert.equal(core.deepThinkPrompt('off'), '');
  assert.equal(core.deepThinkPrompt('low'), '');
  assert.match(core.deepThinkPrompt('medium'), /make a short plan/);
  assert.doesNotMatch(core.deepThinkPrompt('medium'), /edge cases/);
  assert.match(core.deepThinkPrompt('high'), /edge cases/);
  assert.match(core.deepThinkPrompt('max'), /correctness over speed/);
  const u = core.ultraPrompt(3, 'high');
  assert.match(u, /subagent_batch ONCE with 2-3/); assert.match(u, /High or above/);
  assert.match(core.ultraPrompt(4, 'max'), /children reason at Max/);
  assert.equal(core.parseLevel('超高'), 'xhigh'); assert.equal(core.parseLevel('ULTRA'), 'ultra'); assert.equal(core.parseLevel('bogus'), undefined);
  assert.equal(core.clampConcurrency(9), 5); assert.equal(core.clampConcurrency(0), 1); assert.equal(core.clampConcurrency('x'), 3);
});

test('subagent_batch 只在 Ultra 会话可见', () => {
  const all = ['read', 'subagent', 'subagent_batch', 'reasoning_level', 'system_shell'];
  assert.ok(mask.sessionToolDeny(all, undefined, 'workspace-write', 'max').includes('subagent_batch'));
  assert.ok(mask.sessionToolDeny(all, undefined, 'workspace-write', undefined).includes('subagent_batch'));
  assert.ok(!mask.sessionToolDeny(all, undefined, 'workspace-write', 'ultra').includes('subagent_batch'));
  assert.ok(!mask.sessionToolDeny(all, undefined, 'workspace-write', 'ultra').includes('reasoning_level'));
});

test('并发池：上限、超时、取消', async () => {
  let live = 0, peak = 0;
  const job = ms => ({run: async signal => { live++; peak = Math.max(peak, live); try { await pause(ms, undefined, {signal}); return ms; } finally { live--; } }});
  const ok = await core.runPool([job(80), job(80), job(80), job(80), job(80)].map((j, index) => ({index, ...j})), 2, 5000, new AbortController().signal);
  assert.equal(peak, 2, '同时最多 2 个');
  assert.deepEqual(ok.map(r => r.status), Array(5).fill('fulfilled'));
  // 超时：第二个超时，其余正常
  peak = 0;
  const timed = await core.runPool([job(30), job(2000), job(30)].map((j, index) => ({index, ...j})), 3, 300, new AbortController().signal);
  assert.equal(timed[1].status, 'rejected'); assert.equal(timed[1].reason, 'timeout');
  assert.equal(timed[0].status, 'fulfilled'); assert.equal(timed[2].status, 'fulfilled');
  // 取消：外部 abort → 在跑的中止、没开始的直接取消；被中止的任务确实收到 signal
  const controller = new AbortController(); let sawAbort = 0;
  const watch = {run: async signal => { signal.addEventListener('abort', () => sawAbort++); await pause(5000, undefined, {signal}).catch(() => {}); return 'late'; }};
  setTimeout(() => controller.abort(), 100);
  const t0 = Date.now();
  const cancelled = await core.runPool([watch, watch, watch, watch].map((j, index) => ({index, ...j})), 2, 10000, controller.signal);
  assert.ok(Date.now() - t0 < 2000, '取消后立即返回');
  assert.deepEqual(cancelled.map(r => r.status), Array(4).fill('rejected'));
  assert.ok(cancelled.every(r => r.reason === 'cancelled'));
  assert.equal(sawAbort, 2, '两个在跑的都收到中止');
});

// ------------------------------------------------------------------ 真内核端到端
function createUltraMock() {
  const requests = []; let inflight = 0, peak = 0;
  const server = createServer(async (req, res) => {
    const path = new URL(req.url, 'http://127.0.0.1').pathname;
    if (req.method === 'GET' && path === '/v1/models') { res.writeHead(200, {'Content-Type': 'application/json'}).end(JSON.stringify({object: 'list', data: [{id: 'ult-model', object: 'model'}]})); return; }
    if (req.method !== 'POST' || path !== '/v1/chat/completions') { res.writeHead(404).end(); return; }
    let raw = ''; for await (const c of req) raw += c; const body = JSON.parse(raw);
    const all = JSON.stringify(body.messages);
    const child = all.match(/Task:\\nchild-task-([A-Z])/)?.[1];
    const last = body.messages.at(-1); const hasResult = last?.role === 'tool';
    const kind = child ? 'child' : /ultra-fixture/.test(all) ? 'parent' : /deep-fixture/.test(all) ? 'deep' : /level-fixture/.test(all) ? 'level' : 'other';
    requests.push({kind, child, body, tools: (body.tools ?? []).map(t => t.function?.name)});
    res.writeHead(200, {'Content-Type': 'text/event-stream'});
    const chunk = async (delta, finish = null) => { res.write(`data: ${JSON.stringify({id: 'c', object: 'chat.completion.chunk', created: 1, model: body.model, choices: [{index: 0, delta, finish_reason: finish}], ...(finish ? {usage: {prompt_tokens: 100, completion_tokens: 20}} : {})})}\n\n`); await pause(5); };
    await chunk({role: 'assistant', content: ''});
    if (kind === 'child') {
      inflight++; peak = Math.max(peak, inflight);
      await pause(600);
      inflight--;
      await chunk({content: `result-${child} 完成`}); await chunk({}, 'stop');
    } else if (kind === 'parent' && !hasResult) {
      const args = {tasks: ['A', 'B', 'C'].map(x => ({name: `调研 ${x}`, prompt: `child-task-${x} 请给出结论`})), timeout_s: 120};
      await chunk({tool_calls: [{index: 0, id: 'call_batch', type: 'function', function: {name: 'subagent_batch', arguments: JSON.stringify(args)}}]});
      await chunk({}, 'tool_calls');
    } else if (kind === 'parent') {
      const content = typeof last.content === 'string' ? last.content : JSON.stringify(last.content);
      await chunk({content: '汇总：' + ['A', 'B', 'C'].filter(x => content.includes(`result-${x}`)).join(',')}); await chunk({}, 'stop');
    } else if (kind === 'level' && !hasResult) {
      const n = body.messages.filter(m => m.role === 'tool').length;
      await chunk({tool_calls: [{index: 0, id: 'call_level', type: 'function', function: {name: 'reasoning_level', arguments: JSON.stringify({action: 'set', level: 'ultra'})}}]});
      await chunk({}, 'tool_calls');
    } else if (kind === 'level') {
      await chunk({content: 'level:' + (typeof last.content === 'string' ? last.content : JSON.stringify(last.content))}); await chunk({}, 'stop');
    } else { await chunk({content: 'ok'}); await chunk({}, 'stop'); }
    res.write('data: [DONE]\n\n'); res.end();
  });
  return {server, requests, peak: () => peak};
}
const listen = server => new Promise(r => server.listen(0, '127.0.0.1', () => r(server.address().port)));

test('真内核：Ultra 派子代理（并发上限、保底高、汇总、步骤推送）+ 非原生模型深度思考 + reasoning_level', {timeout: 600000}, async t => {
  const dist = resolve(here, '..');
  const root = await mkdtemp(join(tmpdir(), 'hoshino-m232-'));
  const workspace = join(root, 'workspace'); await mkdir(workspace);
  const mock = createUltraMock(); const mockPort = await listen(mock.server);
  const progress = []; const levelCalls = []; let ready;
  const kernelReady = new Promise(r => ready = r);
  const callback = createServer(async (req, res) => {
    if (req.headers.authorization !== 'Bearer m232-secret') { res.writeHead(401).end(); return; }
    let raw = ''; for await (const b of req) raw += b; const body = JSON.parse(raw || '{}');
    let result = {};
    if (req.url === '/providers') result = [
      {id: 'ult', type: 'openai-compatible', baseURL: `http://127.0.0.1:${mockPort}/v1/chat/completions`, apiKey: 'KEY_ULT', models: ['ult-model', 'plain-model'],
        metadata: {models: [{id: 'ult-model', contextLength: 64000, maxOutput: 4096, reasoning: true, reasoningLevels: ['low', 'medium', 'high', 'max']}, {id: 'plain-model', contextLength: 64000, maxOutput: 4096, reasoning: false}]}}];
    if (req.url === '/credential') result = {value: 'sk-test-m232', source: 'test-memory'};
    if (req.url === '/approve') result = {approved: true, remember: true};
    if (req.url === '/subagent-progress') progress.push(body);
    if (req.url === '/reasoning-level') levelCalls.push(body);
    if (req.url === '/ready') ready(body);
    res.writeHead(200, {'Content-Type': 'application/json'}).end(JSON.stringify(result));
  });
  const callbackPort = await listen(callback);
  let logs = '';
  const child = spawn(process.execPath, ['dist/node-host/src/main.js'], {cwd: dist, stdio: ['pipe', 'pipe', 'pipe']});
  child.stdout.on('data', b => logs += b); child.stderr.on('data', b => logs += b);
  child.stdin.end(JSON.stringify({callbackPort, callbackToken: 'm232-secret', workspace, home: join(root, 'home'), timeZone: 'Asia/Shanghai'}) + '\n');
  t.after(async () => { if (child.exitCode === null && child.signalCode === null) { const s = once(child, 'exit'); child.kill(); await s; } mock.server.closeAllConnections(); callback.closeAllConnections(); await Promise.all([new Promise(r => mock.server.close(r)), new Promise(r => callback.close(r))]); await rm(root, {recursive: true, force: true}); });
  const info = await Promise.race([kernelReady, once(child, 'exit').then(([code]) => { throw new Error(`Kernel exit ${code}: ${logs}`); }), pause(300000, undefined, {ref: false}).then(() => { throw new Error('ready timeout ' + logs); })]);
  const base = `http://127.0.0.1:${info.port}`;
  const manifest = join(root, 'home', 'hoshino', 'self', 'manifest.json');
  for (const deadline = Date.now() + 120000; ; await pause(200)) { try { await access(manifest); break; } catch { if (Date.now() > deadline) throw new Error('deferred init ' + logs); } }
  const exchange = await fetch(`${base}/mobile/connect?token=${info.token}`, {redirect: 'manual'});
  const cookie = exchange.headers.get('set-cookie').split(';')[0];
  const rpc = async (method, request) => { const r = await fetch(`${base}/api/${method}`, {method: 'POST', headers: {Cookie: cookie, 'Content-Type': 'application/json'}, body: JSON.stringify({type: 'client-request', rpcId: crypto.randomUUID(), method, payload: {args: {request}}})}); const j = await r.json(); assert.equal(j.result.ok, true, JSON.stringify(j)); return j.result.value; };
  const control = async (action, request) => { const r = await fetch(`${base}/mobile/control`, {method: 'POST', headers: {Cookie: cookie, 'Content-Type': 'application/json'}, body: JSON.stringify({action, request})}); assert.equal(r.status, 200, await r.clone().text()); return r.json(); };
  const socket = new WebSocket(base.replace('http', 'ws') + '/api/remote.mux', {headers: {Cookie: cookie}}); await once(socket, 'open'); t.after(() => socket.terminate());
  const frames = []; socket.on('message', d => frames.push(JSON.parse(d.toString())));
  const events = from => frames.slice(from).map(f => f.value?.event).filter(Boolean);
  const wait = async (pred, ms = 120000) => { const end = Date.now() + ms; while (!pred()) { if (Date.now() > end) throw new Error('timeout ' + JSON.stringify(events(Math.max(0, frames.length - 30))).slice(-5000) + logs.slice(-3000)); await pause(50); } };
  const open = async () => { const {sessionId} = await rpc('session/create', {cwd: workspace}); socket.send(JSON.stringify({type: 'open', streamId: 'f-' + sessionId, endpoint: 'session/follow', payload: {args: {request: {address: {kind: 'session', sessionId}, assistantStream: false}}}})); return sessionId; };
  const prompt = async (sessionId, text) => { const before = frames.length; await rpc('session/prompt', {sessionId, requestId: crypto.randomUUID(), mode: 'queue', content: [{type: 'text', text}]}); await wait(() => events(before).some(e => e.type === 'turn/end' && e.sessionId !== undefined ? true : e.type === 'turn/end')); return events(before); };

  // ---- 非 Ultra（Max）：看不到 subagent_batch，原生模型不加深度思考提示
  const s1 = await open();
  await control('session-options', {sessionId: s1, tier: 'workspace-write', mode: 'standard', reasoning: 'max', nativeReasoning: true, wireEffort: 'max', ultraConcurrency: 2, ultraFloor: 'high'});
  await rpc('session/selectModel', {sessionId: s1, provider: 'ult', model: 'ult-model', reasoningEffort: 'max'});
  await prompt(s1, 'hello there');
  const maxReq = mock.requests.filter(r => r.kind === 'other').at(-1);
  assert.ok(maxReq.tools.includes('reasoning_level'), 'reasoning_level 已注册');
  assert.ok(!maxReq.tools.includes('subagent_batch'), 'Max 档看不到 subagent_batch');
  assert.ok(!JSON.stringify(maxReq.body.messages).includes('Reasoning level Ultra'));
  assert.equal(maxReq.body.reasoning_effort, 'max', 'Max 档原生参数发最高档');

  // ---- Ultra：派 3 个子代理，并发 2，子代理保底 high，结果汇总
  await control('session-options', {sessionId: s1, tier: 'workspace-write', mode: 'standard', reasoning: 'ultra', nativeReasoning: true, wireEffort: 'max', ultraConcurrency: 2, ultraFloor: 'high'});
  const t0 = Date.now();
  const turn = await prompt(s1, 'ultra-fixture 帮我并行调研三件事');
  const parentFirst = mock.requests.find(r => r.kind === 'parent');
  assert.ok(parentFirst.tools.includes('subagent_batch'), 'Ultra 档可见 subagent_batch');
  assert.ok(JSON.stringify(parentFirst.body.messages).includes('Reasoning level Ultra'), 'Ultra 编排策略已注入');
  assert.equal(parentFirst.body.reasoning_effort, 'max', 'Ultra 主代理 = Max 推理');
  const children = mock.requests.filter(r => r.kind === 'child');
  assert.deepEqual([...new Set(children.map(r => r.child))].sort(), ['A', 'B', 'C']);
  for (const c of children) assert.equal(c.body.reasoning_effort, 'high', '子代理推理保底「高」');
  assert.equal(mock.peak(), 2, '并发上限 2 生效');
  assert.ok(Date.now() - t0 >= 1100, '3 个 600ms 子代理、并发 2 → 至少两批');
  const result = turn.find(e => e.type === 'tool/result');
  const resultText = JSON.stringify(result?.data?.message?.content ?? '');
  assert.match(resultText, /Subagents: 3\/3 done, concurrency 2, child reasoning high/);
  assert.match(resultText, /result-A/); assert.match(resultText, /result-C/);
  const answer = turn.filter(e => e.type === 'assistant/message').map(e => e.data.message.content.filter(b => b.type === 'text').map(b => b.text).join('')).filter(Boolean).at(-1);
  assert.equal(answer, '汇总：A,B,C', '主代理拿到全部子代理结果并汇总');
  // App 收到的步骤组：3 个子代理、最终都 done、带耗时与 token
  await wait(() => progress.some(p => p.tasks?.length === 3 && p.tasks.every(x => x.status === 'done')));
  const final = progress.filter(p => p.tasks?.every(x => x.status === 'done')).at(-1);
  assert.equal(final.sessionId, s1); assert.equal(final.callId, 'call_batch');
  assert.ok(final.tasks.every(x => x.durationMs >= 500 && x.tokens.input > 0 && x.effort === 'high'), JSON.stringify(final.tasks));
  assert.ok(progress.some(p => p.tasks?.some(x => x.status === 'running')), '过程中推送了 running');

  // ---- 非原生推理模型：高档 → 深度思考提示词，不发 reasoning_effort
  const s2 = await open();
  await control('session-options', {sessionId: s2, tier: 'workspace-write', mode: 'standard', reasoning: 'high', nativeReasoning: false, wireEffort: null, ultraConcurrency: 3, ultraFloor: 'high'});
  await rpc('session/selectModel', {sessionId: s2, provider: 'ult', model: 'plain-model'});
  await prompt(s2, 'deep-fixture 想一想');
  const deep = mock.requests.filter(r => r.kind === 'deep').at(-1);
  assert.match(JSON.stringify(deep.body.messages), /no native reasoning parameter/);
  assert.equal(deep.body.reasoning_effort, undefined);
  assert.ok(!deep.tools.includes('subagent_batch'));

  // ---- 非原生模型也能 Ultra：子代理走提示词保底
  await control('session-options', {sessionId: s2, tier: 'workspace-write', mode: 'standard', reasoning: 'ultra', nativeReasoning: false, wireEffort: null, ultraConcurrency: 3, ultraFloor: 'high'});
  const before = mock.requests.length; progress.length = 0;
  await prompt(s2, 'ultra-fixture 非原生模型');
  const kids = mock.requests.slice(before).filter(r => r.kind === 'child');
  assert.equal(kids.length, 3);
  for (const k of kids) { assert.equal(k.body.reasoning_effort, undefined); assert.match(JSON.stringify(k.body.messages), /no native reasoning parameter/); }
  const parent2 = mock.requests.slice(before).find(r => r.kind === 'parent');
  assert.match(JSON.stringify(parent2.body.messages), /no native reasoning parameter[\s\S]*Reasoning level Ultra|Reasoning level Ultra[\s\S]*no native reasoning parameter/);
  await wait(() => progress.some(p => p.tasks?.every(x => x.status === 'done' && x.effort === 'prompt:high')));
  assert.ok(mock.peak() <= 3);

  // ---- AI 用 reasoning_level 把会话设成 Ultra：经桥通知 App，subagent_batch 随即可见
  const s3 = await open();
  await control('session-options', {sessionId: s3, tier: 'workspace-write', mode: 'standard', reasoning: 'high', nativeReasoning: true, wireEffort: 'high', ultraConcurrency: 3, ultraFloor: 'max'});
  await rpc('session/selectModel', {sessionId: s3, provider: 'ult', model: 'ult-model', reasoningEffort: 'high'});
  const lv = await prompt(s3, 'level-fixture 用最强的推理');
  const levelReqs = mock.requests.filter(r => r.kind === 'level');
  assert.ok(!levelReqs[0].tools.includes('subagent_batch'), '设之前看不到');
  assert.deepEqual(levelCalls.at(-1), {sessionId: s3, level: 'ultra'}, 'App 收到 reasoning-level');
  assert.match(JSON.stringify(lv.find(e => e.type === 'tool/result')?.data?.message?.content ?? ''), /level\\*":\\*"ultra/);
  // 工具表按轮固定：下一条消息起 subagent_batch 可见、带 Ultra 编排策略
  // 注意：mock 按整段对话分类（s3 历史里有 level-fixture，下一条仍归为 'level'），且同期可能有标题生成等旁路请求；
  // 按「最后一条 user 消息是 hello again」认出这条消息的模型请求。
  const nextFrom = mock.requests.length;
  await prompt(s3, 'hello again');
  const lastUser = r => JSON.stringify((r.body.messages ?? []).filter(m => m.role === 'user').at(-1) ?? '');
  const nextReq = mock.requests.slice(nextFrom).find(r => r.kind !== 'child' && lastUser(r).includes('hello again'));
  assert.ok(nextReq, '下一条消息发出了模型请求');
  assert.ok(nextReq.tools.includes('subagent_batch'), '设成 Ultra 后下一条消息就能看到 subagent_batch');
  assert.match(JSON.stringify(nextReq.body.messages), /Reasoning level Ultra/);
});
