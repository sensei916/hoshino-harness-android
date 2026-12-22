// 287: GPT speed adaptation tests (wire boundary, prompt-cache stability, epoch folding, Turn-1 prompt delivery).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { spawn } from 'node:child_process';
import { mkdtemp, mkdir, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  adaptGptReasoning,
  applyChatCacheKey,
  getGptFastConfig,
  gptFastStats,
  gradeImageDetail,
  isCleanPhoneContinuation,
  isCleanPhoneToolResult,
  isPhoneOnlyToolbox,
  prepareResponsesChain,
  recordResponsesChainResult,
  resetGptFastState,
  setGptFastConfig,
} from '../dist/plugins/android-api/gpt-fast.js';
import { hostedFetch, resetLearnedSearch, setHostedSearchRoutes } from '../dist/plugins/android-api/hosted-search.js';
import { scopedWireCapacity } from '../dist/plugins/android-api/wire-capacity.js';
import {
  compactPhoneHistory,
  IMAGE_EVICTED,
  PHONE_HISTORY_FOLDED,
  shapeImagesCacheAligned,
} from '../dist/plugins/hoshino-stability/core.js';
import { taskMode, toolSnapshot } from '../dist/plugins/hoshino-stability/unified.js';
import { render } from '../dist/plugins/android-phone/steps.js';
import { createMockLlm } from '../../tools/mock-llm/server.mjs';

const listen = async server => { server.listen(0, '127.0.0.1'); await once(server, 'listening'); return server.address().port; };
const phoneTools = [
  { type: 'function', name: 'phone_observe', parameters: { type: 'object', properties: {} } },
  { type: 'function', name: 'phone_do_steps', parameters: { type: 'object', properties: {} } },
];
const richUpdateScreen = [
  '{"ok":true,"completed":true,"results":[{"i":0,"step":"tap e5","ok":true}],"effect":"done","tree_blind":false,"actionable_nodes":14,"unchanged_actions":0,"observation_id":"obs-2"}',
  'screen com.tencent.mm update: +3 -1 ~2, 12 unchanged (refs still valid)',
  '+ e21 input "搜索" @500,120 input focused',
  '+ e22 btn "联系人" @200,260 click',
  '+ e23 btn "聊天记录" @500,260 click',
  '~ e5 btn "取消" @910,120 click',
].join('\n');

test('isCleanPhoneToolResult distinguishes normal ScreenDiff updates from truly unchanged/stalled screens', () => {
  // CRITICAL regression: ScreenDiff.render() emits ", 12 unchanged (refs still valid)" on normal updates!
  assert.equal(isCleanPhoneToolResult(richUpdateScreen), true);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"app":"com.tencent.mm"}\nscreen com.tencent.mm unchanged (15 items, refs still valid)'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":false,"error":"tap failed"}'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"effect":"no_effect"}'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"tree_blind":true}'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"needs_user":{"reason":"captcha"}}'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"unchanged_actions":1}'), false);
  assert.equal(isCleanPhoneToolResult('Error: no_focus: tap the field first'), false);
});

test('adaptGptReasoning: keeps full effort on step 1 & recovery, steps down clean phone continuations and strips summary', () => {
  resetGptFastState();
  // Step 1 (right after user message): planning step -> keep medium + summary.
  const step1 = {
    model: 'gpt-6.1-terra',
    tools: phoneTools,
    reasoning: { effort: 'medium', summary: 'auto' },
    input: [{ role: 'user', content: [{ type: 'input_text', text: '打开微信给张三发你好' }] }],
  };
  assert.equal(isCleanPhoneContinuation('responses', step1), false);
  assert.equal(adaptGptReasoning('responses', step1), false);
  assert.deepEqual(step1.reasoning, { effort: 'medium', summary: 'auto' });

  // Step 2 (clean phone diff output): downgrade medium -> low & drop summary.
  const step2 = {
    model: 'gpt-6.3-astra',
    tools: phoneTools,
    reasoning: { effort: 'high', summary: 'auto' },
    input: [
      { role: 'user', content: [{ type: 'input_text', text: '打开微信' }] },
      { type: 'function_call', call_id: 'c1', name: 'phone_do_steps', arguments: '{}' },
      { type: 'function_call_output', call_id: 'c1', output: richUpdateScreen },
    ],
  };
  assert.equal(adaptGptReasoning('responses', step2), true);
  assert.deepEqual(step2.reasoning, { effort: 'low' });
  assert.equal(gptFastStats.reasoningDowngraded, 1);
  assert.equal(gptFastStats.summaryStripped, 1);

  // Already at low effort with summary='auto': still strips summary on clean mechanical step.
  const alreadyLow = {
    model: 'gpt-6.1-terra',
    tools: phoneTools,
    reasoning: { effort: 'low', summary: 'auto' },
    input: step2.input,
  };
  assert.equal(adaptGptReasoning('responses', alreadyLow), true);
  assert.deepEqual(alreadyLow.reasoning, { effort: 'low' });
  assert.equal(gptFastStats.summaryStripped, 2);

  // Recovery step (no_effect): keep full user effort!
  const recovery = {
    model: 'gpt-6.1-terra',
    tools: phoneTools,
    reasoning: { effort: 'high', summary: 'auto' },
    input: [
      { role: 'user', content: [{ type: 'input_text', text: '打开微信' }] },
      { type: 'function_call', call_id: 'c1', name: 'phone_do_steps', arguments: '{}' },
      { type: 'function_call_output', call_id: 'c1', output: '{"ok":true,"effect":"no_effect"}\nscreen com.tencent.mm unchanged (10 items, refs still valid)' },
    ],
  };
  assert.equal(adaptGptReasoning('responses', recovery), false);
  assert.deepEqual(recovery.reasoning, { effort: 'high', summary: 'auto' });

  // Chat Completions reasoning_effort downgrade on GPT-6.x, never touching non-GPT models.
  const chatReq = {
    model: 'openai/gpt-6.1-sol',
    tools: [{ type: 'function', function: { name: 'phone_do_steps' } }],
    reasoning_effort: 'medium',
    messages: [
      { role: 'user', content: '打开设置' },
      { role: 'assistant', tool_calls: [{ id: 'tc1', type: 'function', function: { name: 'phone_do_steps', arguments: '{}' } }] },
      { role: 'tool', tool_call_id: 'tc1', content: richUpdateScreen },
    ],
  };
  assert.equal(adaptGptReasoning('chat', chatReq), true);
  assert.equal(chatReq.reasoning_effort, 'low');

  // 288: protocol-first — non-GPT models and arbitrary aliases with reasoning_effort also step down on clean mechanical steps.
  const nonGpt = { ...chatReq, model: 'deepseek-reasoner', reasoning_effort: 'high' };
  assert.equal(adaptGptReasoning('chat', nonGpt), true);
  assert.equal(nonGpt.reasoning_effort, 'low');
});

test('gradeImageDetail sets detail=low only when same tool output already carries a rich native UI tree', () => {
  resetGptFastState();
  const req = {
    model: 'gpt-6.1-terra',
    input: [
      {
        type: 'function_call_output',
        call_id: 'c1',
        output: [
          { type: 'input_text', text: richUpdateScreen },
          { type: 'input_image', detail: 'auto', image_url: 'data:image/jpeg;base64,AAA' },
        ],
      },
      {
        type: 'function_call_output',
        call_id: 'c2',
        output: [
          { type: 'input_text', text: '{"ok":true,"ocr":true,"actionable_nodes":1}\nscreen com.game 1080x2400 · 1 items · ocr' },
          { type: 'input_image', detail: 'auto', image_url: 'data:image/jpeg;base64,BBB' },
        ],
      },
      {
        type: 'function_call_output',
        call_id: 'c3',
        output: [
          { type: 'input_text', text: '{"ok":true,"actionable_nodes":8}\nvisual_evidence={"kind":"crop","frame_seq":4}' },
          { type: 'input_image', detail: 'auto', image_url: 'data:image/jpeg;base64,CCC' },
        ],
      },
    ],
  };
  assert.equal(gradeImageDetail('responses', req), 1);
  assert.equal(req.input[0].output[1].detail, 'low');
  assert.equal(req.input[1].output[1].detail, 'auto');
  assert.equal(req.input[2].output[1].detail, 'auto');
});

test('Responses previous_response_id chaining: records on response.completed before EOF, chains delta input, degrades on relay refusal', async t => {
  resetGptFastState();
  resetLearnedSearch();
  const seen = [];
  let mode = 'chain_ok';
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw);
    seen.push(body);
    if (mode === 'reject_store' && body.store === true) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Expected stateless streaming Responses request' } }));
      return;
    }
    if (mode === 'reject_prev' && body.previous_response_id) {
      res.writeHead(404, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'previous_response_id not found' } }));
      return;
    }
    const id = `resp_${seen.length}`;
    const callItem = { type: 'function_call', id: `fc_${seen.length}`, call_id: `call_${seen.length}`, name: 'phone_do_steps', arguments: '{"steps":[{"action":"back"}]}' };
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    res.write(`data: ${JSON.stringify({ type: 'response.created', response: { id, status: 'in_progress', output: [] } })}\n\n`);
    res.write(`data: ${JSON.stringify({ type: 'response.output_item.added', output_index: 0, item: callItem })}\n\n`);
    res.write(`data: ${JSON.stringify({ type: 'response.output_item.done', output_index: 0, item: callItem })}\n\n`);
    res.write(`data: ${JSON.stringify({ type: 'response.completed', response: { id, status: 'completed', output: [callItem] } })}\n\n`);
    // Simulate trailing hang / unconsumed [DONE]: test cancels stream right after reading response.completed!
    res.write('data: [DONE]\n\n');
    res.end();
  });
  const port = await listen(server);
  t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'openai', provider: 'openai', kind: 'responses', base: `http://127.0.0.1:${port}/v1`, models: { 'gpt-6.1-terra': { mode: 'auto' } } }]);

  const bigSystem = 'S'.repeat(6000);
  const step1Body = {
    model: 'gpt-6.1-terra',
    stream: true,
    store: false,
    tools: phoneTools,
    reasoning: { effort: 'medium', summary: 'auto' },
    input: [
      { role: 'developer', content: bigSystem },
      { role: 'user', content: [{ type: 'input_text', text: '打开微信' }] },
    ],
  };

  // Step 1: read until `response.completed`, then CANCEL stream immediately (reproduces OpenAI SDK behavior).
  const r1 = await scopedWireCapacity({ provider: 'openai', model: 'gpt-6.1-terra', sessionId: 'sess-chain-1' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer sk-test' }, body: JSON.stringify(step1Body) }));
  assert.equal(r1.status, 200);
  const reader = r1.body.getReader();
  const dec = new TextDecoder();
  let buf = '';
  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    buf += dec.decode(value, { stream: true });
    if (buf.includes('"response.completed"')) { await reader.cancel(); break; }
  }
  assert.equal(seen[0].store, true);
  assert.equal(seen[0].previous_response_id, undefined);
  assert.equal(seen[0].tools.some(t => t.type === 'web_search'), false, 'phone-only toolbox skips hosted web_search');
  assert.equal(gptFastStats.hostedSearchSkipped, 1);

  // Step 2: must chain onto resp_1 and send ONLY delta input (saving >5,500 bytes of repeated prefix!).
  const step2Body = {
    ...step1Body,
    input: [
      ...step1Body.input,
      { type: 'function_call', id: 'fc_1', call_id: 'call_1', name: 'phone_do_steps', arguments: '{"steps":[{"action":"back"}]}' },
      { type: 'function_call_output', call_id: 'call_1', output: richUpdateScreen },
    ],
  };
  const r2 = await scopedWireCapacity({ provider: 'openai', model: 'gpt-6.1-terra', sessionId: 'sess-chain-1' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer sk-test' }, body: JSON.stringify(step2Body) }));
  assert.equal(r2.status, 200);
  await r2.text();
  assert.equal(seen[1].previous_response_id, 'resp_1');
  assert.equal(seen[1].input.length, 1);
  assert.equal(seen[1].input[0].type, 'function_call_output');
  assert.deepEqual(seen[1].reasoning, { effort: 'low' });
  assert.ok(gptFastStats.chainSavedBytes > 5500, `expected >5500 saved bytes, got ${gptFastStats.chainSavedBytes}`);

  // Step 3 with relay rejecting previous_response_id -> falls back to full stateless input automatically & disables route.
  mode = 'reject_prev';
  const step3Body = {
    ...step1Body,
    input: [
      ...step2Body.input,
      { type: 'function_call', id: 'fc_2', call_id: 'call_2', name: 'phone_do_steps', arguments: '{"steps":[{"action":"back"}]}' },
      { type: 'function_call_output', call_id: 'call_2', output: richUpdateScreen },
    ],
  };
  const r3 = await scopedWireCapacity({ provider: 'openai', model: 'gpt-6.1-terra', sessionId: 'sess-chain-1' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer sk-test' }, body: JSON.stringify(step3Body) }));
  assert.equal(r3.status, 200);
  await r3.text();
  assert.equal(seen.at(-2).previous_response_id, 'resp_2');
  assert.equal(seen.at(-1).previous_response_id, undefined);
  assert.equal(seen.at(-1).store, false);
  assert.equal(seen.at(-1).input.length, step3Body.input.length);
  assert.equal(gptFastStats.chainFallbacks, 1);

  // Relay rejecting store:true ("Expected stateless...") on step 1 degrades immediately without error.
  resetGptFastState();
  mode = 'reject_store';
  const beforeLen = seen.length;
  const r4 = await scopedWireCapacity({ provider: 'openai', model: 'gpt-6.1-terra', sessionId: 'sess-stateless' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer sk-test' }, body: JSON.stringify(step1Body) }));
  assert.equal(r4.status, 200);
  await r4.text();
  assert.equal(seen[beforeLen].store, true);
  assert.equal(seen[beforeLen + 1].store, false);
});

test('applyChatCacheKey attaches deterministic prompt_cache_key on GPT chat relays and learns 400 fallback', async t => {
  resetGptFastState();
  resetLearnedSearch();
  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push(body);
    if (body.prompt_cache_key) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unknown parameter: prompt_cache_key' } }));
      return;
    }
    res.writeHead(200, { 'Content-Type': 'text/event-stream' }).end('data: {"id":"c1","choices":[{"index":0,"delta":{"content":"ok"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n');
  });
  const port = await listen(server); t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'relay', provider: 'relay', kind: 'chat', base: `http://127.0.0.1:${port}/v1`, models: { 'gpt-6.1-terra': { mode: 'off' } } }]);
  const reqBody = { model: 'gpt-6.1-terra', stream: true, messages: [{ role: 'user', content: 'hi' }], tools: [{ type: 'function', function: { name: 'phone_observe' } }] };
  const r1 = await scopedWireCapacity({ provider: 'relay', model: 'gpt-6.1-terra', sessionId: 's-chat' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer sk-1' }, body: JSON.stringify(reqBody) }));
  assert.equal(r1.status, 200); await r1.text();
  assert.match(seen[0].prompt_cache_key, /^hh_[0-9a-f]{48}$/);
  assert.equal(seen[1].prompt_cache_key, undefined);
  assert.equal(gptFastStats.chatCacheKeyFallbacks, 1);
  // Second request remembers this relay rejects prompt_cache_key and sends directly without extra RTT.
  const before = seen.length;
  const r2 = await scopedWireCapacity({ provider: 'relay', model: 'gpt-6.1-terra', sessionId: 's-chat' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer sk-1' }, body: JSON.stringify(reqBody) }));
  assert.equal(r2.status, 200); await r2.text();
  assert.equal(seen.length - before, 1);
  assert.equal(seen.at(-1).prompt_cache_key, undefined);
});

test('shapeImagesCacheAligned & compactPhoneHistory maintain byte-stable prefixes across epochs and protect data outputs', () => {
  const mkImg = i => ({ role: 'tool', toolCallId: `c${i}`, content: [{ type: 'image', attachment: { id: `img${i}` } }] });
  const imgs = Array.from({ length: 6 }, (_, i) => mkImg(i + 1));
  const s3 = shapeImagesCacheAligned(imgs.slice(0, 3), false, 2);
  const s4 = shapeImagesCacheAligned(imgs.slice(0, 4), false, 2);
  assert.equal(s3.replaced, 2);
  assert.equal(s4.replaced, 2);
  // Prefix [0..2] is BYTE-IDENTICAL between step 3 and step 4 (prompt cache HIT!).
  assert.deepEqual(s4.messages.slice(0, 3), s3.messages.slice(0, 3));
  assert.equal(s3.messages[0].content[0].text, IMAGE_EVICTED);

  const bigTree = i => ({
    role: 'tool',
    toolCallId: `t${i}`,
    content: [{
      type: 'text',
      text: `{"ok":true,"app":"com.shop","observation_id":"o${i}"}\nscreen com.shop 1080x2400 · 40 items\n` +
        Array.from({ length: 20 }, (_, k) => `e${k} btn "商品项 ${k} 详情按钮" @500,${k * 40} click`).join('\n'),
    }],
  });
  const collectMsg = {
    role: 'tool',
    toolCallId: 'collect1',
    content: [{ type: 'text', text: '{"ok":true,"items":25,"screens":3}\nscreen com.shop\n' + 'row '.repeat(200) }],
  };
  const seq = [bigTree(1), collectMsg, bigTree(2), bigTree(3), bigTree(4), bigTree(5), bigTree(6)];
  const f5 = compactPhoneHistory(seq.slice(0, 6)); // 5 screen candidates + 1 collect
  const f6 = compactPhoneHistory(seq);             // 6 screen candidates + 1 collect
  assert.equal(f5.folded, 4);
  assert.equal(f6.folded, 4);
  assert.ok(f5.savedChars > 2000);
  // Epoch stability: prefix [0..5] is byte-identical between step 5 and step 6!
  assert.deepEqual(f6.messages.slice(0, 6), f5.messages.slice(0, 6));
  // Folded screen tree keeps JSON header + screen head, replaces element list.
  assert.ok(f5.messages[0].content[0].text.includes(PHONE_HISTORY_FOLDED));
  // phone_collect output is NEVER folded.
  assert.equal(f5.messages[1].content[0].text, collectMsg.content[0].text);
});

test('taskMode routes real app operations to device and keeps follow-up turns sticky; render() strips verbose timing bloat', () => {
  assert.equal(taskMode('打开微信给张三发你好'), 'device');
  assert.equal(taskMode('去淘宝搜一下蓝牙耳机'), 'device');
  assert.equal(taskMode('搜索张三', 'device'), 'device');
  assert.equal(taskMode('点第二个', 'device'), 'device');
  assert.equal(taskMode('打开网页 https://example.com', 'device'), 'browser');
  assert.equal(taskMode('重构这个仓库的代码', 'device'), 'development');
  assert.equal(isPhoneOnlyToolbox(phoneTools), true);
  assert.equal(isPhoneOnlyToolbox([...phoneTools, { type: 'function', name: 'web_search' }]), false);

  const verbose = {
    ok: true, completed: true, app: 'com.tencent.mm', secure: false, observation_id: 'obs-9', total_ms: 420,
    results: [
      { index: 0, step: 'tap e5', ok: true, detail: null, waited_ms: 180, met: null, changed: true, ms: { resolve: 12, act: 15, wait: 130, read: 23, total: 180 } },
      { index: 1, step: 'type e6 text(2 chars)', ok: true, detail: 'set_text', waited_ms: 95, met: true, changed: true, ms: { resolve: 8, act: 40, wait: 25, read: 22, total: 95 } },
    ],
    screen: 'screen com.tencent.mm update: +1 -0 ~1, 8 unchanged (refs still valid)\n+ e9 btn "发送" @900,800 click',
  };
  const compact = render(verbose);
  const raw = JSON.stringify({ ...verbose, screen: undefined }) + '\n' + verbose.screen;
  assert.ok(compact.length < raw.length - 120, `expected >120 chars saved, got ${raw.length - compact.length}`);
  assert.equal(compact.includes('"ms":'), false);
  assert.equal(compact.includes('"waited_ms":'), false);
  assert.equal(compact.includes('"detail":null'), false);
});

test('real kernel Turn 1 Step 1 delivers PHONE_PROMPT + NO_APPROVAL_PHONE_PROMPT and keeps Step 2 cache-clean', { timeout: 60000 }, async t => {
  const root = await mkdtemp(join(tmpdir(), 'hh-gptfast-'));
  const workspace = join(root, 'workspace'); await mkdir(workspace);
  const mock = createMockLlm({
    toolFor: body => body.tools?.some(x => x.function?.name === 'phone_launch_app')
      ? { name: 'phone_launch_app', args: { app: '微信' } }
      : undefined,
  });
  const mockPort = await listen(mock.server);
  let ready; const kernelReady = new Promise(r => ready = r);
  const callback = createServer(async (req, res) => {
    if (req.headers.authorization !== 'Bearer gpt-fast-secret') { res.writeHead(401).end(); return; }
    let raw = ''; for await (const b of req) raw += b;
    let result = {};
    if (req.url === '/providers') result = [{ id: 'mock', type: 'openai-compatible', baseURL: `http://127.0.0.1:${mockPort}/v1/chat/completions`, apiKey: 'KEY_M', models: ['gpt-6.1-terra'], metadata: { models: [{ id: 'gpt-6.1-terra', reasoning: true, vision: true }] } }];
    if (req.url === '/credential') result = { value: 'sk-mock', source: 'test-memory' };
    if (req.url === '/phone') result = { ok: true, completed: true, app: 'com.tencent.mm', results: [{ index: 0, step: 'open_app app=微信', ok: true }], screen: 'screen com.tencent.mm 1080x2400 · 5 items\ne1 btn "搜索" @500,100 click' };
    if (req.url === '/system-access') result = { authorized: false };
    if (req.url === '/ready') ready(JSON.parse(raw));
    res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(result));
  });
  const callbackPort = await listen(callback);
  let logs = '';
  const child = spawn(process.execPath, ['dist/node-host/src/main.js'], { cwd: resolve('.'), stdio: ['pipe', 'pipe', 'pipe'] });
  child.stdout.on('data', b => logs += b); child.stderr.on('data', b => logs += b);
  child.stdin.end(JSON.stringify({ callbackPort, callbackToken: 'gpt-fast-secret', workspace, home: join(root, 'home') }) + '\n');
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) { const stopped = once(child, 'exit'); child.kill(); await stopped; }
    mock.server.closeAllConnections(); callback.closeAllConnections();
    await Promise.all([new Promise(r => mock.server.close(r)), new Promise(r => callback.close(r))]);
    await rm(root, { recursive: true, force: true });
  });
  const info = await Promise.race([kernelReady, once(child, 'exit').then(([code]) => { throw new Error(`exit ${code}: ${logs}`); })]);
  const base = `http://127.0.0.1:${info.port}`;
  const cookie = (await fetch(`${base}/mobile/connect?token=${info.token}`, { redirect: 'manual' })).headers.get('set-cookie').split(';')[0];
  const rpc = async (method, request, allowFail = false) => {
    const r = await fetch(`${base}/api/${method}`, { method: 'POST', headers: { Cookie: cookie, 'Content-Type': 'application/json' }, body: JSON.stringify({ type: 'client-request', rpcId: crypto.randomUUID(), method, payload: { args: { request } } }) });
    const j = await r.json(); if (allowFail) return j.result; assert.equal(j.result.ok, true, JSON.stringify(j)); return j.result.value;
  };
  const { sessionId } = await rpc('session/create', { cwd: workspace });
  for (let i = 0; ; i++) { const r = await rpc('session/selectModel', { sessionId, provider: 'mock', model: 'gpt-6.1-terra', reasoningEffort: 'medium' }, true); if (r.ok) break; if (i > 40) assert.fail(JSON.stringify(r)); await new Promise(r => setTimeout(r, 100)); }
  await rpc('session/prompt', { sessionId, requestId: crypto.randomUUID(), mode: 'queue', content: [{ type: 'text', text: '打开微信给张三发消息' }] });
  const deadline = Date.now() + 25000;
  while (mock.requests.length < 2 && Date.now() < deadline) await new Promise(r => setTimeout(r, 50));
  assert.equal(mock.requests.length, 2, `expected exactly 2 model calls (step1 tool + step2 final), got ${mock.requests.length}`);
  const req1 = mock.requests[0].body;
  const req2 = mock.requests[1].body;
  const req1Text = JSON.stringify(req1.messages);
  assert.match(req1Text, /Batch 2–10\+ known actions/, 'Step 1 MUST already receive PHONE_PROMPT');
  assert.match(req1Text, /No-approval mode is on/, 'Step 1 MUST already receive NO_APPROVAL_PHONE_PROMPT');
  assert.equal(req1.reasoning_effort, 'medium', 'Step 1 planning keeps user medium effort');
  assert.equal(req1.web_search_options, undefined, 'Phone-only toolbox skips hosted web_search probe');
  assert.match(req1.prompt_cache_key ?? '', /^hh_[0-9a-f]{48}$/, 'Chat relay gets deterministic prompt_cache_key');
  assert.equal(req2.messages.at(-1).role, 'tool', 'Step 2 MUST end with role:tool (no stray runtime-context user message)');
  assert.equal(req2.reasoning_effort, 'low', 'Step 2 clean phone continuation downgrades reasoning_effort to low');
});
