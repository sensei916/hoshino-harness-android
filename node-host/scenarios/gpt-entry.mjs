import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { spawn } from 'node:child_process';
import { mkdtemp, mkdir, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { isPhoneOnlyToolbox } from '../dist/plugins/android-api/gpt-fast.js';
import { taskMode } from '../dist/plugins/hoshino-stability/unified.js';
import { render } from '../dist/plugins/android-phone/steps.js';
import { createMockLlm } from '../../tools/mock-llm/server.mjs';
import { phoneTools, listen } from './gpt-reasoning.mjs';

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
