// Run from node-host with the pinned "codex" CLI in PATH. Disposable CLI profile, local Responses fixture.
// Verifies BOTH stdio AND Bearer-authenticated WebSocket (--ws-auth capability-token) against real codex app-server.
import { createServer } from 'node:http';
import { createServer as createTcpServer } from 'node:net';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, mkdir, writeFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import assert from 'node:assert/strict';
import { CodexAppServer, secureServer, SERVER_VERSION } from '../dist/plugins/hoshino-unified/codex.js';

export async function fixture(root) {
  const home = join(root, 'cli');
  await mkdir(home);
  const requests = [];
  const model = createServer(async (req, res) => {
    if (!req.url.endsWith('/responses')) return res.writeHead(404).end();
    let raw = '';
    for await (const chunk of req) raw += chunk;
    const body = JSON.parse(raw);
    const declared = body.tools.some(x => x.name === 'phone_do_steps');
    const receipt = body.input.some(x => x.type === 'function_call_output' && JSON.stringify(x.output).includes('fixture_verified'));
    const hasImageInput = JSON.stringify(body.input).includes('data:image/png;base64,');
    const n = requests.length;
    requests.push({
      declared,
      receipt,
      hasImageInput,
      functions: body.tools.filter(t => t.type === 'function').map(t => t.name),
    });
    const shouldCallTool = process.env.MATRIX
      ? declared && !body.input.some(x => x.type === 'function_call_output')
      : declared && !body.input.some(x => x.type === 'function_call_output' && x.call_id === 'call_' + (n - 1)) && n % 2 === 0;
    const item = shouldCallTool
      ? {
          type: 'function_call',
          id: 'fc_' + n,
          call_id: 'call_' + n,
          name: 'phone_do_steps',
          arguments: JSON.stringify({
            steps: [
              { action: 'open_app', app: 'demo.a' },
              { action: 'open_app', app: 'demo.b', expect: { app: 'demo.b' } },
            ],
          }),
        }
      : {
          type: 'message',
          role: 'assistant',
          id: 'msg_' + n,
          content: [{ type: 'output_text', text: 'fixture verified' }],
        };
    res.writeHead(200, { 'content-type': 'text/event-stream' });
    function send(type, payload) { res.write('event: ' + type + '\ndata: ' + JSON.stringify({ type, ...payload }) + '\n\n'); }
    send('response.created', { response: { id: 'resp_' + n } });
    send('response.output_item.added', { output_index: 0, item });
    if (item.type === 'message') {
      send('response.output_text.delta', { item_id: item.id, output_index: 0, content_index: 0, delta: 'fixture ' });
      send('response.output_text.delta', { item_id: item.id, output_index: 0, content_index: 0, delta: 'verified' });
    }
    send('response.output_item.done', { output_index: 0, item });
    send('response.completed', { response: { id: 'resp_' + n, status: 'completed', output: [item] } });
    res.end();
  });
  model.listen(0, '127.0.0.1'); await once(model, 'listening');
  await writeFile(join(home, 'config.toml'), [
    'model = "gpt-5"',
    'model_provider = "fixture"',
    'check_for_update_on_startup = false',
    '[analytics]',
    'enabled = false',
    '[model_providers.fixture]',
    'name = "fixture"',
    'base_url = "http://127.0.0.1:' + model.address().port + '/v1"',
    'wire_api = "responses"',
    'request_max_retries = 0',
    'stream_max_retries = 0',
  ].join('\n'));
  const endpoint = join(root, 'app-server');
  await writeFile(
    endpoint,
    '#!/bin/sh\nexport HOME="$(dirname "$0")/cli"\nexec env -i HOME="$HOME" CODEX_HOME="$HOME" PATH="$PATH" codex app-server\n',
    { mode: 0o700 },
  );
  return { endpoint, home, requests, close() { model.closeAllConnections(); model.close(); } };
}

async function freePort() {
  const s = createTcpServer();
  s.listen(0, '127.0.0.1');
  await once(s, 'listening');
  const { port } = s.address();
  s.close();
  return port;
}

if (import.meta.main) {
  const root = await mkdtemp(join(tmpdir(), 'hh-cli-'));
  const mock = await fixture(root);
  let wsChild;
  let wsOpenChild;
  try {
    // 1. Live 6-gate capability probe against real codex app-server over stdio (ephemeral, 0 model requests).
    const probeServer = new CodexAppServer(mock.endpoint, root);
    const probe = await probeServer.probe();
    assert.equal(probe.ok, true, probe.reason);
    assert.equal(probe.checks.length, 6);
    assert.ok(probe.checks.every(c => c.ok));
    assert.equal(probe.approvalPolicy, 'never');
    assert.equal(mock.requests.length, 0, 'probe must not invoke model API');

    // 2. Two chained turns over stdio with real dynamicTools, live delta streaming, and thread/resume.
    const toolSpec = { name: 'phone_do_steps', description: 'Steps', parameters: { type: 'object', properties: { steps: { type: 'array', items: { type: 'object' } } } } };
    let threadId;
    const events = [];
    const deltaChunks = [];
    for (let i = 0; i < 2; i++) {
      const server = new CodexAppServer(mock.endpoint, root);
      const deltas = [];
      const result = await server.drive('Open A then B', {
        tools: [toolSpec],
        threadId,
        timeoutMs: 30_000,
        signal: new AbortController().signal,
        onDelta: d => deltas.push(d),
        progress: () => {},
        execute: async name => {
          events.push(name);
          return { success: true, contentItems: [{ type: 'inputText', text: 'fixture_verified' }] };
        },
      });
      assert.equal(result.message, 'fixture verified');
      assert.equal(result.calls, 1);
      assert.ok(deltas.join('').includes('fixture verified'), 'expected live streamed deltas');
      deltaChunks.push(deltas);
      threadId = result.threadId;
    }
    assert.equal(mock.requests.length, 4);
    assert.ok(mock.requests.every(x => x.declared));
    assert.ok(mock.requests[1].receipt && mock.requests[3].receipt);

    // 3. Real codex app-server over tokenless loopback WebSocket (exact Termux ws://127.0.0.1:<port> scenario)!
    const openPort = await freePort();
    const openWsUrl = `ws://127.0.0.1:${openPort}`;
    wsOpenChild = spawn('codex', ['app-server', '--listen', openWsUrl], {
      env: { HOME: mock.home, CODEX_HOME: mock.home, PATH: process.env.PATH },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    for (let i = 0; i < 40; i++) {
      try { const r = await fetch(`http://127.0.0.1:${openPort}/readyz`); if (r.ok) break; } catch { /* wait */ }
      await wait(100);
    }
    const wsOpenProbe = await secureServer(openWsUrl, root, '').probe({ timeoutMs: 10_000 });
    assert.equal(wsOpenProbe.ok, true, wsOpenProbe.reason);
    assert.equal(wsOpenProbe.checks.length, 6);
    assert.equal(typeof wsOpenProbe.openLatencyMs, 'number');
    const wsOpenDeltas = [];
    const wsOpenResult = await secureServer(openWsUrl, root, '').drive('Open A then B over loopback WS', {
      tools: [toolSpec],
      timeoutMs: 30_000,
      signal: new AbortController().signal,
      onDelta: d => wsOpenDeltas.push(d),
      progress: () => {},
      execute: async name => {
        events.push('ws-open:' + name);
        return { success: true, contentItems: [{ type: 'inputText', text: 'fixture_verified' }] };
      },
    });
    assert.equal(wsOpenResult.message, 'fixture verified');
    assert.equal(wsOpenResult.calls, 1);
    assert.ok(wsOpenDeltas.join('').includes('fixture verified'));

    // 4. Real codex app-server over WebSocket with capability-token Bearer auth: reject bad/missing token at transport (HTTP 401), pass valid token + tool call!
    const port = await freePort();
    const wsUrl = `ws://127.0.0.1:${port}`;
    const tokFile = join(root, 'ws-token');
    const token = 'hoshino-ws-verify-' + crypto.randomUUID();
    await writeFile(tokFile, token + '\n', { mode: 0o600 });
    wsChild = spawn('codex', ['app-server', '--listen', wsUrl, '--ws-auth', 'capability-token', '--ws-token-file', tokFile], {
      env: { HOME: mock.home, CODEX_HOME: mock.home, PATH: process.env.PATH },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    for (let i = 0; i < 40; i++) {
      try { const r = await fetch(`http://127.0.0.1:${port}/readyz`); if (r.ok) break; } catch { /* wait */ }
      await wait(100);
    }
    const wsNoTok = await secureServer(wsUrl, root, '').probe({ timeoutMs: 4000 });
    assert.equal(wsNoTok.ok, false, 'missing token must fail capability-token WS auth');
    assert.equal(wsNoTok.checks.find(c => c.id === 'transport')?.ok, false, 'missing token must fail transport gate');
    const wsBadTok = await secureServer(wsUrl, root, 'wrong-token').probe({ timeoutMs: 4000 });
    assert.equal(wsBadTok.ok, false, 'wrong token must fail capability-token WS auth');
    assert.equal(wsBadTok.checks.find(c => c.id === 'transport')?.ok, false, 'wrong token must fail transport gate');
    const wsProbe = await secureServer(wsUrl, root, token).probe({ timeoutMs: 10_000 });
    assert.equal(wsProbe.ok, true, wsProbe.reason);
    assert.equal(wsProbe.checks.length, 6);
    const wsDeltas = [];
    const wsResult = await secureServer(wsUrl, root, token).drive('Open A then B over WS', {
      tools: [toolSpec],
      timeoutMs: 30_000,
      signal: new AbortController().signal,
      onDelta: d => wsDeltas.push(d),
      progress: () => {},
      execute: async name => {
        events.push('ws:' + name);
        return { success: true, contentItems: [{ type: 'inputText', text: 'fixture_verified' }] };
      },
    });
    assert.equal(wsResult.message, 'fixture verified');
    assert.equal(wsResult.calls, 1);
    assert.ok(wsDeltas.join('').includes('fixture verified'));

    console.log(JSON.stringify({
      version: SERVER_VERSION,
      probe,
      wsLoopbackNoToken: { probeOk: wsOpenProbe.ok, openLatencyMs: wsOpenProbe.openLatencyMs, calls: wsOpenResult.calls, deltas: wsOpenDeltas },
      wsAuth: { missingRejected: !wsNoTok.ok, wrongRejected: !wsBadTok.ok, validProbeOk: wsProbe.ok, wsTurnCalls: wsResult.calls, wsDeltas },
      events,
      deltaChunks,
      requests: mock.requests,
      resume: true,
    }));
  } finally {
    for (const c of [wsChild, wsOpenChild]) {
      if (c && c.exitCode === null) {
        const exited = once(c, 'exit');
        c.kill();
        await Promise.race([exited, wait(3000)]);
      }
    }
    mock.close();
    await rm(root, { recursive: true, force: true });
  }
}
