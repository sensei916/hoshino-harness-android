import test from 'node:test';
import assert from 'node:assert/strict';
import { createServer as createHttpServer } from 'node:http';
import { createServer as createTcpServer } from 'node:net';
import { once } from 'node:events';
import { setTimeout as wait } from 'node:timers/promises';
import WebSocket, { WebSocketServer } from 'ws';
import { DriverProtocolError, redactError, secureServer } from '../dist/plugins/hoshino-unified/codex.js';
import { fixture } from './executor-protocol.mjs';

test('B real loopback ws:// handshake compatibility: JSON-RPC 2.0, binary/string-id/newline-bridge, legacy dynamicTools, and transport vs protocol diagnostics', async t => {
  // 1. Strict JSON-RPC 2.0 + binary frames + string id echo + newline-delimited WS-to-stdio bridge + Termux 0.163.0-termux.3
  const wssStrict = new WebSocketServer({ host: '127.0.0.1', port: 0 });
  await once(wssStrict, 'listening');
  t.after(() => wssStrict.close());
  let sawNewline = false;
  let sawJsonRpc = false;
  wssStrict.on('connection', ws => {
    let buf = '';
    ws.on('message', raw => {
      const text = Buffer.isBuffer(raw) ? raw.toString('utf8') : String(raw);
      if (text.includes('\n')) sawNewline = true;
      buf += text;
      for (let i = buf.indexOf('\n'); i >= 0; i = buf.indexOf('\n')) {
        const line = buf.slice(0, i);
        buf = buf.slice(i + 1);
        if (!line.trim()) continue;
        const m = JSON.parse(line);
        if (m.jsonrpc === '2.0') sawJsonRpc = true;
        if (m.jsonrpc !== '2.0') return; // strict JSON-RPC 2.0 server drops non-2.0 frames
        if (m.method === 'initialize') {
          // Send as BINARY frame and echo string id!
          ws.send(Buffer.from(JSON.stringify({ jsonrpc: '2.0', id: String(m.id), result: { userAgent: 'hoshino/0.163.0-termux.3 (Android)' } })), { binary: true });
        } else if (m.method === 'thread/start') {
          ws.send(JSON.stringify({
            jsonrpc: '2.0',
            id: String(m.id),
            result: { thread: { id: 'th_termux', cliVersion: '0.163.0-termux.3' }, approvalPolicy: 'never', sandbox: 'read-only', model: 'gpt-5' },
          }));
        }
      }
    });
  });
  const strictPort = wssStrict.address().port;
  const rStrict = await secureServer(`ws://127.0.0.1:${strictPort}`, '/w', '').probe({ timeoutMs: 5000 });
  assert.equal(rStrict.ok, true, rStrict.reason);
  assert.equal(rStrict.serverVersion, '0.163.0-termux.3');
  assert.equal(sawNewline, true);
  assert.equal(sawJsonRpc, true);
  assert.equal(typeof rStrict.openLatencyMs, 'number');

  // 2. Legacy 0.118.0 server: rejects unknown field `jsonrpc`, `type` in dynamicTools, and `ephemeral`
  const wssLegacy = new WebSocketServer({ host: '127.0.0.1', port: 0 });
  await once(wssLegacy, 'listening');
  t.after(() => wssLegacy.close());
  let archivedProbe = false;
  wssLegacy.on('connection', ws => {
    ws.on('message', raw => {
      const m = JSON.parse(raw.toString('utf8'));
      if (m.jsonrpc !== undefined) {
        ws.send(JSON.stringify({ id: m.id, error: { code: -32600, message: 'Invalid request: unknown field `jsonrpc`' } }));
        return;
      }
      if (m.method === 'initialize') {
        ws.send(JSON.stringify({ id: m.id, result: { userAgent: 'codex_cli_rs/0.118.0 (Android)' } }));
      } else if (m.method === 'thread/start') {
        if (m.params?.ephemeral !== undefined) {
          ws.send(JSON.stringify({ id: m.id, error: { code: -32600, message: 'Invalid request: unknown field `ephemeral`' } }));
          return;
        }
        if (m.params?.dynamicTools?.some(x => 'type' in x)) {
          ws.send(JSON.stringify({ id: m.id, error: { code: -32600, message: 'Invalid request: unknown field `type`' } }));
          return;
        }
        ws.send(JSON.stringify({ id: m.id, result: { thread: { id: 'th_legacy', cliVersion: '0.118.0' }, approvalPolicy: 'never', sandbox: 'read-only' } }));
      } else if (m.method === 'thread/archive') {
        archivedProbe = true;
        ws.send(JSON.stringify({ id: m.id, result: {} }));
      }
    });
  });
  const rLegacy = await secureServer(`ws://127.0.0.1:${wssLegacy.address().port}`, '/w', '').probe({ timeoutMs: 5000 });
  assert.equal(rLegacy.ok, true, rLegacy.reason);
  assert.equal(rLegacy.serverVersion, '0.118.0');
  assert.equal(rLegacy.dynamicToolStyle, 'flat');
  assert.equal(archivedProbe, true);

  // 3. Error response with null/omitted id fails immediately instead of timing out!
  const wssNullId = new WebSocketServer({ host: '127.0.0.1', port: 0 });
  await once(wssNullId, 'listening');
  t.after(() => wssNullId.close());
  wssNullId.on('connection', ws => {
    ws.on('message', () => {
      ws.send(JSON.stringify({ id: null, error: { code: -32600, message: 'custom parse failure' } }));
    });
  });
  const startedNull = Date.now();
  const rNull = await secureServer(`ws://127.0.0.1:${wssNullId.address().port}`, '/w', '').probe({ timeoutMs: 8000 });
  assert.equal(rNull.ok, false);
  assert.ok(Date.now() - startedNull < 2500, 'null-id error must reject immediately');
  assert.match(rNull.reason, /custom parse failure/);

  // 4. Closed port fails TRANSPORT gate (not protocol!) with ECONNREFUSED
  const tmpPortSrv = createTcpServer();
  tmpPortSrv.listen(0, '127.0.0.1');
  await once(tmpPortSrv, 'listening');
  const closedPort = tmpPortSrv.address().port;
  tmpPortSrv.close();
  const rClosed = await secureServer(`ws://127.0.0.1:${closedPort}`, '/w', '').probe({ timeoutMs: 3000 });
  assert.equal(rClosed.ok, false);
  assert.equal(rClosed.checks.find(c => c.id === 'transport').ok, false);
  assert.match(rClosed.reason, /ECONNREFUSED/);

  // 5. Non-WS HTTP 401 server fails TRANSPORT gate with exact HTTP 401 hint
  const echo = 'fixture-' + crypto.randomUUID();
  const http401 = createHttpServer((_req, res) => { res.writeHead(401).end(JSON.stringify({token: echo})); });
  http401.listen(0, '127.0.0.1');
  await once(http401, 'listening');
  t.after(() => http401.close());
  const r401 = await secureServer(`ws://127.0.0.1:${http401.address().port}`, '/w', echo).probe({ timeoutMs: 3000 });
  assert.equal(r401.ok, false);
  assert.equal(r401.checks.find(c => c.id === 'transport').ok, false);
  assert.match(r401.reason, /401/);
  assert.ok(!JSON.stringify(r401).includes(echo));

  // 6. Blackhole TCP server (never finishes WS HTTP Upgrade) fails TRANSPORT gate, NOT initialize timed out!
  const blackhole = createTcpServer(sock => { sock.resume(); });
  blackhole.listen(0, '127.0.0.1');
  await once(blackhole, 'listening');
  t.after(() => blackhole.close());
  const rBlackhole = await secureServer(`ws://127.0.0.1:${blackhole.address().port}`, '/w', '').probe({ timeoutMs: 1200 });
  assert.equal(rBlackhole.ok, false);
  assert.equal(rBlackhole.checks.find(c => c.id === 'transport').ok, false);
  assert.match(rBlackhole.reason, /WebSocket 握手超时/);
  assert.doesNotMatch(rBlackhole.reason, /initialize timed out/);

  // 7. Silent WS server (101 succeeds, /readyz=200, never answers initialize): transport PASSES, protocol fails with /readyz diagnosis!
  const httpSilent = createHttpServer((req, res) => {
    if (req.url === '/readyz') {
      res.writeHead(200).write('ready');
      const drip = setInterval(() => res.write('.'), 100);
      res.on('close', () => clearInterval(drip));
    }
    else res.writeHead(404).end();
  });
  const wssSilent = new WebSocketServer({ server: httpSilent });
  wssSilent.on('connection', () => { /* intentionally silent */ });
  httpSilent.listen(0, '127.0.0.1');
  await once(httpSilent, 'listening');
  t.after(() => { wssSilent.close(); httpSilent.close(); });
  const rSilent = await secureServer(`ws://127.0.0.1:${httpSilent.address().port}`, '/w', '').probe({ timeoutMs: 1200 });
  assert.equal(rSilent.ok, false);
  assert.equal(rSilent.checks.find(c => c.id === 'transport').ok, true);
  assert.equal(rSilent.checks.find(c => c.id === 'protocol').ok, false);
  assert.match(rSilent.reason, /initialize timed out/);
  assert.match(rSilent.reason, /\/readyz=HTTP 200/);
});

test('B streams real-time deltas, forwards multimodal input, redacts tool errors, and classifies thread-not-found / failed turns', async () => {
  const f = fixture({
    execute: async () => { throw new Error('failed with Bearer secretToken123456 and sk-abcdef1234567890'); },
  });
  const job = f.start([{ type: 'text', text: 'check screen' }, { type: 'image', url: 'data:image/png;base64,YQ==' }]);
  await f.ready();
  assert.equal(f.sent.find(m => m.method === 'turn/start').params.input.length, 2);
  f.call(50);
  await wait(15);
  const errReply = f.sent.find(m => m.id === 50).result;
  assert.equal(errReply.success, false);
  const errPayload = JSON.parse(errReply.contentItems[0].text);
  assert.equal(errPayload.error, 'host_execution_failed');
  assert.doesNotMatch(errPayload.message, /secretToken123456|sk-abcdef1234567890/);
  assert.match(errPayload.message, /Bearer \*\*\*/);
  assert.equal(redactError('token?api_key=mysecret123'), 'token?api_key=***');

  f.notify('item/started', { threadId: 'th', turnId: 'tu', item: { id: 'dt1', type: 'dynamicToolCall', tool: 'phone_tap' } });
  f.notify('item/agentMessage/delta', { threadId: 'th', turnId: 'tu', delta: 'Real-time ' });
  f.notify('item/agentMessage/delta', { threadId: 'th', turnId: 'tu', delta: 'stream!' });
  f.finish();
  const res = await job;
  assert.deepEqual(f.deltas, ['Real-time ', 'stream!']);
  assert.equal(res.message, 'Real-time stream!');
  assert.ok(f.progress.some(p => p.includes('phone_tap')));
  assert.ok(!f.progress.some(p => p.includes('Real-time')));

  const fMissing = fixture({ threadId: 'gone', threadNotFound: true });
  await assert.rejects(fMissing.start(), err => err instanceof DriverProtocolError && err.code === 'THREAD_NOT_FOUND');

  const fFailed = fixture(), failedJob = fFailed.start();
  await fFailed.ready();
  fFailed.finish('tu', 'failed', { message: 'Upstream 429 rate limited' });
  await assert.rejects(failedJob, err => err instanceof DriverProtocolError && err.code === 'TURN_FAILED' && /429 rate limited/.test(err.message));
});
