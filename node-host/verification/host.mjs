// Production-path end-to-end verification: real DSH + real Codex App Server (ZERO lab monkey-patch).
// Exercises transport/auth fail-closed gates, live 6-gate probe, direct B-mode opening, default-B pure-Codex
// session (no DSH model configured), multi-turn B->B->291->A switching, and 9-mode freedom/tier matrix.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, rm, writeFile, readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import { fixture } from './app-server.mjs';
import { connectLocal, exerciseModes } from './mode-matrix.mjs';
import { createMockLlm } from '../../tools/mock-llm/server.mjs';
import { WebSocketServer } from 'ws';
import WebSocket from 'ws';

test('real DSH + real App Server through production B-mode gates (no monkey-patch)', { timeout: 240_000 }, async t => {
  const baseline = process.env.BASELINE_DIST;
  const dist = resolve(baseline || 'dist');
  const root = await mkdtemp(join(tmpdir(), 'hh-compare-'));
  const workspace = join(root, 'workspace');
  const home = join(root, 'home');
  await mkdir(workspace);
  const mock = await fixture(root);
  const local = createMockLlm({
    toolFor: body => body.tools?.some(t => t.function?.name === 'phone_do_steps')
      ? {
          name: 'phone_do_steps',
          args: {
            steps: [
              { action: 'open_app', app: 'demo.a' },
              { action: 'open_app', app: 'demo.b', expect: { app: 'demo.b' } },
            ],
          },
        }
      : undefined,
    replyFor: () => 'fixture verified',
  });
  local.server.listen(0, '127.0.0.1'); await once(local.server, 'listening');
  t.after(() => { local.server.closeAllConnections(); local.server.close(); });

  const actions = [], approvals = [], notices = [];
  const tokens = new Map();
  let authPause;
  const pauseAuth = checkOnly => {
    const gate = authPause = {checkOnly, entered:Promise.withResolvers(), release:Promise.withResolvers(), closed:Promise.withResolvers()};
    gate.wait = () => Promise.race([gate.entered.promise, wait(15000,undefined,{ref:false}).then(()=>{throw Error('executor-auth callback missing')})]);
    return gate;
  };
  let ready;
  const boot = new Promise(ok => ready = ok);
  const callback = createServer(async (req, res) => {
    let raw = '';
    for await (const chunk of req) raw += chunk;
    const body = JSON.parse(raw || '{}');
    let result = {};
    if (req.url === '/providers') result = [{
      id: 'local',
      type: 'openai-compatible',
      apiKey: 'LOCAL',
      models: ['mock'],
      baseURL: 'http://127.0.0.1:' + local.server.address().port + '/v1/chat/completions',
    }];
    if (req.url === '/credential') result = { value: 'fixture', source: 'memory' };
    if (req.url === '/executor-auth') {
      if (authPause && authPause.checkOnly === !!body.checkOnly) {
        const gate=authPause;authPause=undefined;
        res.once('close',()=>gate.closed.resolve());
        gate.entered.resolve();
        await gate.release.promise;
      }
      const tok = tokens.get(body.credentialVersion) || '';
      result = body.checkOnly ? { hasToken: tok.length > 0 } : { token: tok };
    }
    if (req.url === '/approve') approvals.push(body.tool);
    if (req.url === '/context-notice') notices.push(body.kind);
    if (req.url === '/phone') {
      actions.push({ action: body.action, apps: body.steps.map(s => s.app), noApproval: body.no_approval });
      result = {
        ok: true,
        completed: true,
        app: 'demo.b',
        screen: 'fixture_verified',
        observation_id: 'current',
        results: body.steps.map((s, i) => ({ index: i, ok: true, met: true })),
      };
    }
    if (req.url === '/ready') ready(body);
    res.writeHead(200, { 'content-type': 'application/json' }).end(JSON.stringify(result));
  });
  callback.listen(0, '127.0.0.1'); await once(callback, 'listening');

  // Instrumentation-only preload (observes pipeline counters without altering eligibility or production behavior).
  const preload = join(root, 'observe.mjs');
  await writeFile(preload, `
    import { kernel } from '${dist}/plugins/hoshino-unified/kernel.js';
    let pre = 0, post = 0, lazy = 0;
    const ensure = kernel.lazy.ensureTool.bind(kernel.lazy);
    kernel.lazy.ensureTool = name => { if (name === 'phone_do_steps') lazy++; return ensure(name); };
    for (const phase of ['PreToolUse', 'PostToolUse']) kernel.hooks.on(phase, u => {
      if (u.name === 'phone_do_steps') {
        if (phase === 'PreToolUse') pre++; else post++;
        console.log('LAB', JSON.stringify({
          pre, post, lazy,
          lease: kernel.leases.list().length,
          policy: kernel.taps.list('approval-policy').find(x => x.seam === 'tools/pre-execute')?.calls,
        }));
      }
    }, { name: 'probe', order: 99, layer: 'signals' });
  `);

  const child = spawn(process.execPath, ['--import', preload, join(dist, 'node-host/src/main.js')]);
  let logs = '';
  for (const stream of [child.stdout, child.stderr]) stream.on('data', b => logs += b);
  child.stdin.end(JSON.stringify({ workspace, home, callbackPort: callback.address().port, callbackToken: 'fixture' }) + '\n');
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) {
      const exited = once(child, 'exit');
      child.kill();
      await exited;
    }
    mock.close();
    callback.closeAllConnections(); callback.close();
    await rm(root, { recursive: true, force: true, maxRetries: 3 });
  });

  const info = await Promise.race([boot, once(child, 'exit').then(() => { throw new Error('DSH boot failed: ' + logs.slice(-2000)); })]);
  const session = await connectLocal(info);
  const {base, cookie, postRaw, post, rpc} = session;
  if (process.env.MATRIX) return exerciseModes(t, session, {baseline, mock, workspace, actions, local, approvals});

  const { sessionId } = await rpc('session/create', { cwd: workspace });
  const control = (action, args = {}) => post('/mobile/executor', { sessionId, action, ...args });
  const controlRaw = (action, args = {}) => postRaw('/mobile/executor', { sessionId, action, ...args });
  await post('/mobile/control', { action: 'session-options', request: { sessionId, mode: 'standard', tier: 'workspace-write' } });
  await rpc('session/selectModel', { sessionId, provider: 'local', model: 'mock' });

  let testWs, forcedPolicy;
  const persisted=async()=>JSON.parse(await readFile(join(home,'hoshino','config','executor.json'),'utf8'));
  if (!baseline) {
    // Gate check 1: plaintext remote ws:// is rejected for B mode.
    await control('configure', { endpoint: 'ws://192.168.1.99:4500' });
    const badPlain = await controlRaw('select', { driver: 'B' });
    assert.equal(badPlain.status, 400);
    assert.match(badPlain.body.error, /wss/);

    // Gate check 2: wss:// without Keystore token is rejected for B mode.
    await control('configure', { endpoint: 'wss://remote.example:4500' });
    const statusNoTok = await control('status');
    assert.equal(statusNoTok.requiresToken, true);
    assert.equal(statusNoTok.hasToken, false);
    assert.equal(statusNoTok.canAutoProbe, false);
    const badWss = await controlRaw('select', { driver: 'B' });
    assert.equal(badWss.status, 400);
    assert.match(badWss.body.error, /令牌/);

    // Immutable Keystore slots and the single on-disk commit. Failed staging cannot replace a good slot.
    const credentialVersion='A'.repeat(32), secret=crypto.randomUUID();
    tokens.set(credentialVersion,secret);
    const endpoint='wss://remote.example:4500';
    const saved=await control('configure',{endpoint,credentialVersion});
    assert.equal(saved.previousVersion,'');
    assert.equal(saved.credentialVersion,credentialVersion);
    assert.equal((await control('status')).hasToken,true);
    const snapshot=await persisted();
    assert.ok(!JSON.stringify(snapshot).includes(secret));
    assert.equal((await controlRaw('configure',{endpoint,credentialVersion:'B'.repeat(32)})).status,400);
    assert.deepEqual(await persisted(),snapshot);
    const stale=pauseAuth(true);
    const reading=controlRaw('status');
    await stale.wait();
    await control('configure',{endpoint:mock.endpoint});
    stale.release.resolve();
    assert.equal((await reading).status,400);
    await control('configure',{endpoint});
    assert.equal((await control('status')).hasToken,true);
    assert.equal((await control('configure',{endpoint,credentialVersion:'clear'})).previousVersion,credentialVersion);
    assert.equal((await control('status')).hasToken,false);
    assert.ok(Object.values((await persisted()).versions).includes('clear'));

    // A slow result for a previous credential must not restore even the same URL's old probe.
    const delayed = new WebSocketServer({host:'127.0.0.1',port:0});
    await once(delayed,'listening');
    t.after(()=>delayed.close());
    const target='ws://127.0.0.1:'+delayed.address().port;
    await control('configure',{endpoint:target});
    const incoming=once(delayed,'connection');
    const probing=controlRaw('probe');
    const [peer]=await incoming;
    await control('configure',{endpoint:target});
    peer.close();
    assert.equal((await probing).status,400);
    assert.equal((await control('status')).probe,null);
    // Gate check 3: real local Codex App Server endpoint -> auto-probe passes all 6 gates on select('B')!
    assert.equal((await control('status')).driver, 'A');
    testWs=target;
    delayed.on('connection',ws=>ws.on('message',data=>{
      const m=JSON.parse(data.toString());
      if(m.id==null)return;
      const result=m.method==='initialize'?{userAgent:'fixture/0.164.0'}:
        {thread:{id:'fixture',cliVersion:'0.164.0'},approvalPolicy:forcedPolicy??'never',model:'mock',sandbox:'read-only'};
      ws.send(JSON.stringify({id:m.id,result}));
    }));
    const slow=pauseAuth(false);
    const past=controlRaw('probe');
    await slow.wait();
    const current=await control('probe');
    assert.equal(current.available,true);
    slow.release.resolve();
    assert.equal((await past).status,400);
    assert.deepEqual((await persisted()).probe,current.probe);
    const staleProbe=pauseAuth(true);
    const returning=controlRaw('probe');
    await staleProbe.wait();
    await control('configure',{endpoint:mock.endpoint});
    staleProbe.release.resolve();
    assert.equal((await returning).status,400);
    const preStatus = await control('status');
    assert.equal(preStatus.canAutoProbe, true);
    assert.equal(preStatus.available, false);
    const selected = await control('select', { driver: 'B' });
    assert.equal(selected.driver, 'B');
    assert.equal(selected.available, true);
    assert.equal(selected.probe.ok, true);
    assert.equal(selected.probe.checks.length, 6);
    assert.ok(selected.probe.checks.every(c => c.ok));
  }

  const socket = new WebSocket(base.replace('http', 'ws') + '/api/remote.mux', { headers: { Cookie: cookie } });
  await once(socket, 'open'); t.after(() => socket.terminate());
  const events = [];
  socket.on('message', d => { const e = JSON.parse(d.toString()).value?.event; if (e) events.push(e); });
  socket.send(JSON.stringify({
    type: 'open', streamId: 's', endpoint: 'session/follow',
    payload: { args: { request: { address: { kind: 'session', sessionId }, assistantStream: false } } },
  }));

  const order = baseline ? ['291-apk'] : ['B', 'B', '291', 'A'];
  for (let n = 1; n <= order.length; n++) {
    const driver = order[n - 1];
    if (n >= 3) assert.equal((await control('select', { driver })).driver, driver);
    const before = local.requests.length;
    const started = performance.now();
    await rpc('session/prompt', {
      sessionId, requestId: crypto.randomUUID(), mode: 'queue',
      content: [{ type: 'text', text: 'Open phone app demo.a then demo.b, verify the result.' }],
    });
    const until = Date.now() + 50_000;
    while (events.filter(e => e.type === 'turn/end').length < n && Date.now() < until) await wait(100);
    const last = events.filter(e => e.type === 'turn/end').at(-1);
    const probes = [...logs.matchAll(/LAB (\{[^\n]+\})/g)].map(m => JSON.parse(m[1]));
    const models = local.requests.slice(before).filter(x => x.body.tools?.length).length;
    const surface = driver === 'B'
      ? mock.requests.at(-1).functions
      : local.requests.slice(before).find(x => x.body.tools?.length)?.body.tools.map(t => t.function.name);
    assert.ok(surface.includes('phone_do_steps'));
    const sample = {
      turn: n, driver, surface, elapsedMs: performance.now() - started,
      end: last?.data.reason.kind, actions, approvals, models, requests: mock.requests, probes,
    };
    console.log(JSON.stringify(sample));
    assert.equal(last?.data.reason.kind, 'completed');
    assert.equal(actions.length, n);
    assert.deepEqual(actions.at(-1), { action: 'steps', apps: ['demo.a', 'demo.b'], noApproval: true });
    assert.deepEqual(probes.at(-1), { pre: n, post: n, lazy: n, policy: n, lease: 1 });
    assert.equal(approvals.length, 0);
    if (driver === 'B') {
      assert.equal(mock.requests.length, n * 2);
      assert.equal(models, 0);
      assert.ok(mock.requests.at(-1).receipt);
    } else {
      assert.equal(models, 2);
    }
  }
  if (baseline) return;

  // Test defaultDriver = 'B' AND pure-B session WITHOUT selecting any DSH model!
  assert.equal((await post('/mobile/executor', { action: 'set_default', driver: 'B' })).defaultDriver, 'B');
  const { sessionId: pureB } = await rpc('session/create', { cwd: workspace });
  await post('/mobile/control', { action: 'session-options', request: { sessionId: pureB, mode: 'standard', tier: 'workspace-write' } });
  const pureStatus = await post('/mobile/executor', { sessionId: pureB, action: 'status' });
  assert.equal(pureStatus.driver, 'B');
  const pureEvents = [];
  socket.on('message', d => {
    const f = JSON.parse(d.toString());
    if (f.streamId === 'pureB' && f.value?.event) pureEvents.push(f.value.event);
  });
  socket.send(JSON.stringify({
    type: 'open', streamId: 'pureB', endpoint: 'session/follow',
    payload: { args: { request: { address: { kind: 'session', sessionId: pureB }, assistantStream: false } } },
  }));
  const beforePureLocal = local.requests.length;
  const beforePureActions = actions.length;
  await rpc('session/prompt', {
    sessionId: pureB, requestId: crypto.randomUUID(), mode: 'queue',
    content: [{ type: 'text', text: 'Open phone app demo.a then demo.b, verify the result.' }],
  });
  const pureUntil = Date.now() + 50_000;
  while (!pureEvents.some(e => e.type === 'turn/end') && Date.now() < pureUntil) await wait(100);
  const pureEnd = pureEvents.find(e => e.type === 'turn/end');
  assert.equal(pureEnd?.data.reason.kind, 'completed');
  assert.equal(local.requests.length, beforePureLocal, 'pure B turn must not require DSH provider');
  assert.equal(actions.length, beforePureActions + 1);
  assert.equal(approvals.length, 0);

  await control('configure',{endpoint:testWs});
  assert.equal((await control('probe')).available,true);
  const hung=pauseAuth(false), count=mock.requests.length;
  await rpc('session/prompt',{sessionId:pureB,requestId:crypto.randomUUID(),mode:'queue',
    content:[{type:'text',text:'Check phone status'}]});
  await hung.wait();
  await rpc('session/cancel',{sessionId:pureB});
  try {
    assert.equal(await Promise.race([hung.closed.promise.then(()=>true),wait(3000,false,{ref:false})]),true);
    assert.equal(mock.requests.length,count);
  } finally {hung.release.resolve();}
  // A runtime violation invalidates even a successful re-probe started earlier in this configuration.
  const pending=pauseAuth(false);
  const oldProbe=controlRaw('probe');
  await pending.wait();
  const marker=crypto.randomUUID();
  forcedPolicy=marker;
  try {
    assert.equal((await control('select',{driver:'B'})).driver,'B');
    await rpc('session/prompt',{sessionId,requestId:crypto.randomUUID(),mode:'queue',
      content:[{type:'text',text:'Check phone status'}]});
    const deadline=Date.now()+15000;
    while ((await persisted()).probe?.ok && Date.now()<deadline) await wait(100);
    assert.equal((await persisted()).probe.ok,false);
  } finally {forcedPolicy=undefined;pending.release.resolve();}
  assert.equal((await oldProbe).status,400);
  const blocked=await control('status');
  assert.equal(blocked.available,false);
  assert.equal(blocked.probe.checks.find(c=>c.id==='no_approval').ok,false);
  assert.ok(!JSON.stringify([blocked,await persisted(),events]).includes(marker));
  assert.equal((await control('probe')).available,true);
  console.log('PASS credential slot, stale status and probe, cancellation during executor-auth, runtime revocation and recovery');
  assert.equal((await post('/mobile/executor', { action: 'set_default', driver: 'A' })).defaultDriver, 'A');
  assert.equal((await control('select', { driver: '291' })).driver, '291');
  assert.equal((await control('select', { driver: 'A' })).driver, 'A');
});
