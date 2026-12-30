import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { spawn } from 'node:child_process';
import { mkdtemp, mkdir, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { getRouteCapability, resetModelFastState } from '../dist/plugins/android-api/model-fast.js';
import { hostedFetch, resetLearnedSearch, setHostedSearchRoutes } from '../dist/plugins/android-api/hosted-search.js';
import { scopedWireCapacity } from '../dist/plugins/android-api/wire-capacity.js';
import { buildProviderRoutes } from '../dist/plugins/android-api/routes.js';
import { createMockLlm } from '../../tools/mock-llm/server.mjs';
import { richUpdateScreen, listen, chatPhoneTools } from './provider-aliases.mjs';

test('domestic silent no-op advancement & DeepSeek combo fallback (keep reasoning_effort=low when thinking:disabled refused)', async t => {
  resetModelFastState();
  resetLearnedSearch();
  const baseMessages = [
    { role: 'user', content: '打开淘宝' },
    { role: 'assistant', tool_calls: [{ id: 'tc1', type: 'function', function: { name: 'phone_do_steps', arguments: '{}' } }] },
    { role: 'tool', tool_call_id: 'tc1', content: richUpdateScreen },
  ];

  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push(body);
    if (body.model === 'deepseek-reasoner-relay' && body.thinking?.type === 'disabled') {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'thinking cannot be disabled for this model' } }));
      return;
    }
    // Silent no-op server for `silent-qwen-alias`: accepts `thinking:disabled` with 200 but STILL thinks heavily unless `enable_thinking:false` is set!
    const stillThinks = body.model === 'silent-qwen-alias' && body.enable_thinking !== false;
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    if (stillThinks) {
      res.write(`data: ${JSON.stringify({ id: 'c', choices: [{ index: 0, delta: { reasoning_content: '大量重复推理'.repeat(120) } }] })}\n\n`);
    }
    res.write(`data: ${JSON.stringify({ id: 'c', choices: [{ index: 0, delta: { content: 'ok' }, finish_reason: 'stop' }] })}\n\n`);
    res.end('data: [DONE]\n\n');
  });
  const port = await listen(server); t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'cn2', provider: 'cn2', kind: 'chat', base: `http://127.0.0.1:${port}/v1`, models: { 'silent-qwen-alias': { mode: 'off' }, 'deepseek-reasoner-relay': { mode: 'off' } } }]);

  // Part A: Silent no-op advancement on unnamed alias `silent-qwen-alias`
  const r1 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
    method: 'POST', headers: { Authorization: 'Bearer k' },
    body: JSON.stringify({ model: 'silent-qwen-alias', stream: true, tools: chatPhoneTools, messages: [{ role: 'user', content: '打开淘宝' }] }),
  });
  assert.equal(r1.status, 200); await r1.text();
  // Step 2 probes `thinking: {type:'disabled'}` -> 200 OK but still emits >400 chars reasoning_content -> marked no-op!
  const r2 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
    method: 'POST', headers: { Authorization: 'Bearer k' },
    body: JSON.stringify({ model: 'silent-qwen-alias', stream: true, tools: chatPhoneTools, messages: baseMessages }),
  });
  assert.equal(r2.status, 200); await r2.text();
  assert.deepEqual(seen.at(-1).thinking, { type: 'disabled' });
  // Step 3 advances to `enable_thinking: false` -> suppresses reasoning -> confirmed!
  const r3 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
    method: 'POST', headers: { Authorization: 'Bearer k' },
    body: JSON.stringify({ model: 'silent-qwen-alias', stream: true, tools: chatPhoneTools, messages: baseMessages }),
  });
  assert.equal(r3.status, 200); await r3.text();
  assert.equal(seen.at(-1).enable_thinking, false);
  const silentKey = `http://127.0.0.1:${port}/v1/chat/completions\u0000silent-qwen-alias`;
  assert.equal(getRouteCapability(silentKey)?.confirmedControl, 'enable_thinking');

  // Part B: DeepSeek combo fallback — `thinking:disabled` rejected -> restores `thinking:enabled` while KEEPING `reasoning_effort:low`!
  const beforeDs = seen.length;
  const ds1 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
    method: 'POST', headers: { Authorization: 'Bearer k' },
    body: JSON.stringify({ model: 'deepseek-reasoner-relay', stream: true, tools: chatPhoneTools, thinking: { type: 'enabled' }, reasoning_effort: 'high', messages: baseMessages }),
  });
  assert.equal(ds1.status, 200); await ds1.text();
  assert.deepEqual(seen[beforeDs].thinking, { type: 'disabled' });
  assert.deepEqual(seen[beforeDs + 1].thinking, { type: 'enabled' });
  assert.equal(seen[beforeDs + 1].reasoning_effort, 'low', 'Keeps reasoning_effort=low even after thinking:disabled is refused');
});

// ============================================================================
// 5. Strict relay rejection downgrade matrix (strips ALL rejected fields, retries, remembers -> 1 RTT next call)
// ============================================================================
test('strict relay rejecting prompt_cache_key, temperature, detail, and all reasoning fields degrades cleanly and remembers', async t => {
  resetModelFastState();
  resetLearnedSearch();
  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push(body);
    if (body.prompt_cache_key) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unknown parameter: prompt_cache_key' } }));
      return;
    }
    if (body.temperature !== undefined) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'temperature is not supported with this model; only the default value is supported' } }));
      return;
    }
    if (body.thinking !== undefined || body.enable_thinking !== undefined || body.reasoning_effort !== undefined) {
      const bad = body.thinking !== undefined ? 'thinking' : body.enable_thinking !== undefined ? 'enable_thinking' : 'reasoning_effort';
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: `Unsupported parameter: ${bad}` } }));
      return;
    }
    if (JSON.stringify(body.messages).includes('"detail":"low"')) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unsupported image_url field: detail' } }));
      return;
    }
    res.writeHead(200, { 'Content-Type': 'text/event-stream' }).end('data: {"id":"ok","choices":[{"index":0,"delta":{"content":"clean"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n');
  });
  const port = await listen(server); t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'strict', provider: 'strict', kind: 'chat', base: `http://127.0.0.1:${port}/v1`, models: { 'picky-alias': { mode: 'off' } } }]);

  const makeReq = () => ({
    model: 'picky-alias',
    stream: true,
    temperature: 0.7,
    reasoning_effort: 'high',
    tools: chatPhoneTools,
    messages: [
      { role: 'user', content: '打开设置' },
      { role: 'assistant', tool_calls: [{ id: 'tc1', type: 'function', function: { name: 'phone_view', arguments: '{}' } }] },
      { role: 'tool', tool_call_id: 'tc1', content: richUpdateScreen },
      { role: 'user', content: [{ type: 'text', text: 'Attached image(s) from tool result:' }, { type: 'image_url', image_url: { url: 'data:image/jpeg;base64,ZZZ' } }] },
    ],
  });

  // First call: strips prompt_cache_key, reasoning_effort, detail, temperature one by one and succeeds!
  const r1 = await scopedWireCapacity({ provider: 'strict', model: 'picky-alias', sessionId: 's-strict' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer k-strict' }, body: JSON.stringify(makeReq()) }));
  assert.equal(r1.status, 200);
  assert.match(await r1.text(), /"clean"/);
  assert.ok(seen.length >= 2, 'Should have retried after 400 rejections');
  const final1 = seen.at(-1);
  assert.equal(final1.prompt_cache_key, undefined);
  assert.equal(final1.temperature, undefined);
  assert.equal(final1.reasoning_effort, undefined);
  assert.equal(final1.messages[3].content[1].image_url.detail, undefined);

  // Second call: remembers EVERY rejected capability and succeeds in EXACTLY 1 HTTP request!
  const before2 = seen.length;
  const r2 = await scopedWireCapacity({ provider: 'strict', model: 'picky-alias', sessionId: 's-strict' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer k-strict' }, body: JSON.stringify(makeReq()) }));
  assert.equal(r2.status, 200); await r2.text();
  assert.equal(seen.length - before2, 1, 'Second request must go straight through in 1 RTT with zero 400 retries');
});

// ============================================================================
// 6. Protocol-first vision & compat routing for custom relay aliases
// ============================================================================
test('buildProviderRoutes enables vision by protocol for Anthropic & Gemini aliases and supportsReasoningEffort for reasoningLevels aliases', () => {
  const { map } = buildProviderRoutes([
    { id: 'anth', type: 'anthropic', baseURL: 'https://relay.invalid', apiKey: 'K1', models: ['my-claude-alias', 'deepseek-chat'] },
    { id: 'google', type: 'gemini-native', baseURL: 'https://gemini-relay.invalid/v1beta', apiKey: 'K2', models: ['my-gemini-alias'] },
    { id: 'compat', type: 'openai-compatible', baseURL: 'https://oai-relay.invalid/v1', apiKey: 'K3', models: ['my-alias'], metadata: { models: [{ id: 'my-alias', reasoningLevels: ['low', 'medium', 'high'] }] } },
  ]);
  assert.deepEqual(map.anth.models[0].input, ['text', 'image'], 'Anthropic alias defaults to vision');
  assert.deepEqual(map.anth.models[1].input, ['text'], 'Known text-only DeepSeek on Anthropic stays text-only');
  assert.deepEqual(map.google.models[0].input, ['text', 'image'], 'Gemini native alias defaults to vision');
  assert.equal(map.compat.models[0].compat.supportsReasoningEffort, true, 'Alias with reasoningLevels gets supportsReasoningEffort');
});

// ============================================================================
// 7. Real Kernel E2E: custom base_url + arbitrary alias on Chat & Anthropic
// ============================================================================
test('real kernel E2E: arbitrary alias on custom Chat & Anthropic relays triggers full fast layer end-to-end', { timeout: 60000 }, async t => {
  const root = await mkdtemp(join(tmpdir(), 'hh-allmodel-'));
  const workspace = join(root, 'workspace'); await mkdir(workspace);
  const mock = createMockLlm({
    toolFor: body => {
      const hasLaunch = Array.isArray(body.tools) && body.tools.some(x => (x.function?.name ?? x.name) === 'phone_launch_app');
      return hasLaunch ? { name: 'phone_launch_app', args: { app: '微信' } } : undefined;
    },
  });
  const mockPort = await listen(mock.server);
  let ready; const kernelReady = new Promise(r => ready = r);
  const callback = createServer(async (req, res) => {
    if (req.headers.authorization !== 'Bearer all-model-secret') { res.writeHead(401).end(); return; }
    let raw = ''; for await (const b of req) raw += b;
    let result = {};
    if (req.url === '/providers') result = [
      { id: 'custom-chat', type: 'openai-compatible', baseURL: `http://127.0.0.1:${mockPort}/v1/chat/completions`, apiKey: 'KEY_C', models: ['my-arbitrary-alias'], metadata: { models: [{ id: 'my-arbitrary-alias', reasoning: true, vision: true }] } },
      { id: 'custom-anth', type: 'anthropic', baseURL: `http://127.0.0.1:${mockPort}`, apiKey: 'KEY_A', models: ['my-claude-alias'], metadata: { models: [{ id: 'my-claude-alias', reasoning: true, vision: true }] } },
    ];
    if (req.url === '/credential') result = { value: 'sk-allmodel', source: 'test-memory' };
    if (req.url === '/phone') result = { ok: true, completed: true, app: 'com.tencent.mm', results: [{ index: 0, step: 'open_app app=微信', ok: true }], screen: 'screen com.tencent.mm 1080x2400 · 5 items\ne1 btn "搜索" @500,100 click\ne2 btn "通讯录" @300,950 click\ne3 btn "发现" @600,950 click' };
    if (req.url === '/system-access') result = { authorized: false };
    if (req.url === '/ready') ready(JSON.parse(raw));
    res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(result));
  });
  const callbackPort = await listen(callback);
  let logs = '';
  const child = spawn(process.execPath, ['dist/node-host/src/main.js'], { cwd: resolve('.'), stdio: ['pipe', 'pipe', 'pipe'] });
  child.stdout.on('data', b => logs += b); child.stderr.on('data', b => logs += b);
  child.stdin.end(JSON.stringify({ callbackPort, callbackToken: 'all-model-secret', workspace, home: join(root, 'home') }) + '\n');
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

  // --- E2E Part A: Custom Chat alias `my-arbitrary-alias` ---
  const { sessionId: sidChat } = await rpc('session/create', { cwd: workspace });
  for (let i = 0; ; i++) {
    const r = await rpc('session/selectModel', { sessionId: sidChat, provider: 'custom-chat', model: 'my-arbitrary-alias', reasoningEffort: 'high' }, true);
    if (r.ok) break;
    if (i > 40) assert.fail(JSON.stringify(r));
    await new Promise(r => setTimeout(r, 100));
  }
  await rpc('session/prompt', { sessionId: sidChat, requestId: crypto.randomUUID(), mode: 'queue', content: [{ type: 'text', text: '打开微信给张三发消息' }] });
  for (let t0 = Date.now(); mock.requests.length < 2 && Date.now() - t0 < 25000;) await new Promise(r => setTimeout(r, 50));
  assert.equal(mock.requests.length, 2);
  const chatReq1 = mock.requests[0].body;
  const chatReq2 = mock.requests[1].body;
  assert.equal(chatReq1.model, 'my-arbitrary-alias');
  assert.equal(chatReq1.reasoning_effort, 'high', 'Step 1 planning preserves high effort on alias');
  assert.match(chatReq1.prompt_cache_key ?? '', /^hh_[0-9a-f]{48}$/, 'Custom chat alias gets prompt_cache_key');
  assert.equal(chatReq1.web_search_options, undefined, 'Custom chat alias skips hosted search on phone task');
  assert.equal(chatReq2.reasoning_effort, 'low', 'Step 2 clean mechanical continuation steps down alias reasoning_effort to low!');

  // --- E2E Part B: Custom Anthropic alias `my-claude-alias` ---
  const { sessionId: sidAnth } = await rpc('session/create', { cwd: workspace });
  await rpc('session/selectModel', { sessionId: sidAnth, provider: 'custom-anth', model: 'my-claude-alias', reasoningEffort: 'high' });
  const beforeAnth = mock.requests.length;
  await rpc('session/prompt', { sessionId: sidAnth, requestId: crypto.randomUUID(), mode: 'queue', content: [{ type: 'text', text: '打开微信给李四发消息' }] });
  for (let t0 = Date.now(); mock.requests.length < beforeAnth + 2 && Date.now() - t0 < 25000;) await new Promise(r => setTimeout(r, 50));
  assert.equal(mock.requests.length, beforeAnth + 2);
  const anthReq1 = mock.requests[beforeAnth].body;
  const anthReq2 = mock.requests[beforeAnth + 1].body;
  assert.equal(anthReq1.model, 'my-claude-alias');
  assert.deepEqual(anthReq1.tools.at(-1).cache_control, { type: 'ephemeral' }, 'Third-party Anthropic alias preserves tool cache_control');
  assert.deepEqual(anthReq1.system.at(-1).cache_control, { type: 'ephemeral' }, 'Third-party Anthropic alias caches system');
  assert.equal(anthReq1.thinking.budget_tokens, 3072, 'Step 1 planning preserves high thinking budget');
  assert.ok(anthReq2.thinking.type === 'disabled' || anthReq2.thinking.budget_tokens === 1024, `Step 2 mechanical continuation must step down or disable thinking, got ${JSON.stringify(anthReq2.thinking)}`);
});
