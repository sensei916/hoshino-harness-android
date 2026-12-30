import test from 'node:test';
import assert from 'node:assert/strict';
import { setTimeout as wait } from 'node:timers/promises';
import { classifyEndpoint, CodexAppServer, compareSemver, DriverProtocolError, isSupportedVersion,
  MIN_SERVER_VERSION, parseServerVersion, secureServer } from '../dist/plugins/hoshino-unified/codex.js';

const spec = {
  name: 'phone_tap',
  description: 'tap',
  parameters: {
    type: 'object',
    additionalProperties: false,
    properties: { x: { type: 'number' } },
    required: ['x'],
  },
};

export function fixture(options = {}) {
  let receive, disconnect;
  const sent = [], executed = [], progress = [], deltas = [];
  const send = m => receive(JSON.stringify(m));
  const notify = (method, params) => send({ method, params });
  const app = new CodexAppServer(options.endpoint ?? '/local', '/w', 5000, () => ({
    onLine: f => receive = f,
    onClose: f => disconnect = f,
    close: () => disconnect('offline'),
    send: line => {
      const m = JSON.parse(line);
      sent.push(m);
      if (options.failDynamicTools && m.method === 'thread/start') {
        setTimeout(() => send({ id: m.id, error: { code: -32602, message: 'dynamicTools unsupported' } }), 0);
        return;
      }
      if (options.threadNotFound && m.method === 'thread/resume') {
        setTimeout(() => send({ id: m.id, error: { code: -32000, message: 'thread not found' } }), 0);
        return;
      }
      const result = {
        initialize: { userAgent: options.userAgent ?? 'hoshino/0.164.0-alpha.9' },
        'thread/start': {
          thread: { id: 'th', cliVersion: options.cliVersion ?? '0.164.0-alpha.9' },
          approvalPolicy: options.policy ?? 'never',
          model: 'gpt-5',
          modelProvider: 'openai',
          sandbox: { type: 'readOnly' },
        },
        'thread/resume': { thread: { id: 'th' }, approvalPolicy: options.policy ?? 'never' },
        'turn/start': { turn: { id: 'tu' } },
        'turn/steer': {},
        'turn/interrupt': {},
      }[m.method];
      if (options.probeApproval && m.method === 'thread/start') {
        setTimeout(() => {
          send({ id: 777, method: 'item/commandExecution/requestApproval', params: { threadId: 'th' } });
          send({ id: m.id, result });
        }, 0);
        return;
      }
      if (result) {
        setTimeout(
          () => send(options.unsupported && m.method === 'initialize'
            ? { id: m.id, error: { message: 'experimentalApi unavailable' } }
            : { id: m.id, result }),
          m.method === 'turn/start' ? options.delay ?? 0 : 0,
        );
      }
    },
  }));
  const controller = new AbortController();
  const start = (goal = 'goal') => app.drive(goal, {
    signal: controller.signal,
    tools: [spec],
    threadId: options.threadId,
    timeoutMs: options.timeout ?? 1000,
    onDelta: d => deltas.push(d),
    progress: s => progress.push(s),
    execute: options.execute ?? (async (name, args, id, signal) => {
      executed.push({ name, args, id, signal });
      await wait(5);
      return {
        success: true,
        contentItems: [
          { type: 'inputText', text: 'accepted' },
          { type: 'inputImage', imageUrl: 'data:image/png;base64,YQ==' },
        ],
      };
    }),
  });
  const ready = async () => {
    for (let i = 0; i < 100 && !app.turnId; i++) await wait(3);
    assert.equal(app.turnId, 'tu');
  };
  const call = (id, params = {}, method = 'item/tool/call') => send({
    id,
    method,
    params: { threadId: 'th', turnId: 'tu', tool: 'phone_tap', arguments: { x: 7 }, callId: 'call', ...params },
  });
  const finish = (id = 'tu', status = 'completed', error = undefined) =>
    notify('turn/completed', { threadId: 'th', turn: { id, status, ...(error ? { error } : {}) } });
  return { app, sent, executed, progress, deltas, start, ready, call, finish, notify, send, controller, disconnect: () => disconnect('offline') };
}

test('B validates scoped calls, merges changed RPC ids, ignores repeated items and wrong turn completion', async () => {
  const f = fixture(), job = f.start();
  await f.ready();
  assert.ok(f.sent[0].params.capabilities.experimentalApi);
  assert.deepEqual(f.sent.find(m => m.method === 'thread/start').params.dynamicTools[0].inputSchema, spec.parameters);
  f.call(30); f.call('retry');
  f.call(31, { arguments: { x: 'bad' } });
  f.call(32, { threadId: 'other' });
  f.call(33, { tool: 'external_executor' });
  f.call(34, {}, 'bogus');
  f.call(35, { turnId: 'prior' });
  f.call(36, { arguments: { x: 9 } });
  f.finish('old');
  const item = { threadId: 'th', turnId: 'tu', item: { type: 'agentMessage', id: 'it', text: 'answer' } };
  f.notify('item/completed', item); f.notify('item/completed', item);
  await f.app.steer('correction');
  await wait(20);
  assert.equal(f.sent.find(m => m.method === 'turn/steer').params.expectedTurnId, 'tu');
  assert.equal(f.executed.length, 1);
  for (const id of [30, 'retry']) assert.equal(f.sent.find(m => m.id === id).result.contentItems.length, 2);
  for (const id of [31, 32, 33, 34, 35, 36]) assert.ok(f.sent.find(m => m.id === id).error);
  f.finish(); assert.equal((await job).message, 'answer'); f.app.close();
});

test('B resumes first and revokes local tool work on disconnect', async () => {
  const f = fixture({ threadId: 'th' }), job = f.start(); await f.ready(); f.call(20);
  assert.ok(f.sent.find(x => x.method === 'thread/resume'));
  f.disconnect(); await assert.rejects(job, /offline/);
  assert.ok(f.executed[0].signal.aborted);
  assert.equal(f.app.turnId, undefined);
});

test('B queues Stop during turn startup then interrupts the assigned turn', async () => {
  const f = fixture({ delay: 80 }), job = f.start();
  while (!f.sent.find(x => x.method === 'turn/start')) await wait(2);
  f.controller.abort();
  await assert.rejects(job);
  assert.equal(f.sent.find(x => x.method === 'turn/interrupt').params.turnId, 'tu');
  f.app.close();
});

test('B rejects forced approval, missing experimental API, and timeouts', async () => {
  for (const options of [{ policy: 'on-request' }, { unsupported: true }, { timeout: 50 }]) {
    const f = fixture(options); await assert.rejects(f.start()); assert.equal(f.executed.length, 0);
    assert.equal(f.app.turnId, undefined); f.app.close();
  }
  for (const forbidden of [
    'item/fileChange/requestApproval',
    'item/commandExecution/requestApproval',
    'item/permissions/requestApproval',
    'item/tool/requestUserInput',
    'mcpServer/elicitation/request',
    'execCommandApproval',
    'applyPatchApproval',
  ]) {
    const f = fixture(), job = f.start(); await f.ready();
    f.call(40, {}, forbidden);
    await assert.rejects(job, err => err instanceof DriverProtocolError && err.code === 'APPROVAL_FORCED');
    assert.equal(f.sent.find(m => m.id === 40).error.code, -32601);
    f.app.close();
  }
});

test('B endpoint classification and transport/token gates allow local, loopback and authenticated wss only', () => {
  assert.deepEqual(classifyEndpoint('/usr/local/bin/codex'), { kind: 'local-stdio', eligibleForB: true, requiresToken: false });
  assert.deepEqual(classifyEndpoint('ws://127.0.0.1:4500'), { kind: 'local-ws', eligibleForB: true, requiresToken: false });
  assert.deepEqual(classifyEndpoint('ws://localhost:4500/rpc'), { kind: 'local-ws', eligibleForB: true, requiresToken: false });
  assert.deepEqual(classifyEndpoint('ws://[::1]:4500'), { kind: 'local-ws', eligibleForB: true, requiresToken: false });
  assert.deepEqual(classifyEndpoint('wss://pc.example.com:4500'), { kind: 'remote-wss', eligibleForB: true, requiresToken: true });

  const remotePlain = classifyEndpoint('ws://192.168.1.10:4500');
  assert.equal(remotePlain.kind, 'remote-ws');
  assert.equal(remotePlain.eligibleForB, false);

  for (const bad of ['', 'http://127.0.0.1:4500', 'wss://u:p@pc.local:4500', 'wss://pc.local:4500?token=abc', 'wss://pc.local#x', '/usr/../bin/codex', 'codex']) {
    assert.equal(classifyEndpoint(bad).eligibleForB, false, bad);
  }

  assert.throws(() => secureServer('wss://pc.example.com:4500', '/w', ''), /令牌/);
  assert.throws(() => secureServer('wss://pc.example.com:4500', '/w', 'bad token'), /令牌/);
  assert.throws(() => secureServer('ws://192.168.1.10:4500', '/w', 'tok'), /wss/);
  assert.ok(secureServer('wss://pc.example.com:4500', '/w', 'valid-token-123') instanceof CodexAppServer);
  assert.ok(secureServer('ws://127.0.0.1:4500', '/w', '') instanceof CodexAppServer);
  assert.ok(secureServer('ws://127.0.0.1:4500', '/w', 'optional-loopback-tok') instanceof CodexAppServer);
});

test('B version gate enforces semver floor >= 0.92.0, accepts Termux/newer/dev 0.0.0 builds, and rejects older/invalid', () => {
  assert.equal(MIN_SERVER_VERSION, '0.92.0');
  for (const invalid of ['junk0.0.0oops','00.0.0','0.99.0-pre..1','0.99.0-01','0.99.0+bad..id']) {
    assert.equal(isSupportedVersion('codex/0.91.0', invalid).ok, false);
    assert.equal(parseServerVersion('codex/'+invalid), null);
  }
  assert.equal(compareSemver('0.92.0', MIN_SERVER_VERSION), 0);
  assert.ok(compareSemver('0.163.0-termux.3', '0.92.0') > 0);
  assert.ok(compareSemver('0.164.0-alpha.10', '0.164.0-alpha.9') > 0);
  assert.ok(compareSemver('0.164.0', '0.164.0-alpha.9') > 0);
  assert.equal(compareSemver('0.164.0+termux.1', '0.164.0'), 0);
  assert.ok(compareSemver('0.180.0', '0.164.0') > 0);
  assert.ok(compareSemver('1.0.0', '0.164.0-alpha.9') > 0);
  assert.ok(compareSemver('0.91.9', MIN_SERVER_VERSION) < 0);

  assert.equal(parseServerVersion('hoshino/0.163.0-termux.3(Android)'), '0.163.0-termux.3');
  assert.equal(parseServerVersion('codex-app-server 0.121.0'), '0.121.0');
  assert.equal(parseServerVersion('', undefined, { version: '0.160.0-termux.1' }), '0.160.0-termux.1');

  for (const ua of [
    'hoshino/0.92.0 (Android)',
    'hoshino/0.121.0 (Linux)',
    'hoshino/0.163.0-termux.3 (Android 15; aarch64)',
    'hoshino/0.164.0-alpha.9 (Linux)',
    'hoshino/0.164.0-alpha.12',
    'hoshino/0.164.0',
    'hoshino/0.180.0 (macOS)',
    'codex/1.2.0',
    'hoshino/0.0.0 (Android)',
    'hoshino/0.0.0-termux',
  ]) {
    assert.equal(isSupportedVersion(ua).ok, true, ua);
  }
  assert.equal(isSupportedVersion('hoshino/0.0.0 (Android)').devBuild, true);
  for (const ua of ['', 'codex/test', 'hoshino/0.91.9', 'hoshino/0.80.0']) {
    assert.equal(isSupportedVersion(ua).ok, false, ua);
  }
});

test('B 6-gate probe passes compliant server and fails closed on forced approval, old version or missing dynamicTools', async () => {
  const pass = fixture();
  const rPass = await pass.app.probe();
  assert.equal(rPass.ok, true);
  assert.equal(rPass.checks.length, 6);
  assert.ok(rPass.checks.every(c => c.ok));
  assert.equal(rPass.serverVersion, '0.164.0-alpha.9');
  assert.equal(rPass.model, 'gpt-5');
  assert.equal(rPass.approvalPolicy, 'never');
  assert.equal(pass.sent.find(m => m.method === 'thread/start').params.ephemeral, true);
  assert.equal(pass.app.connected, false);

  const forced = await fixture({ policy: 'on-request' }).app.probe();
  assert.equal(forced.ok, false);
  assert.equal(forced.checks.find(c => c.id === 'no_approval').ok, false);

  const probeApproval = await fixture({ probeApproval: true }).app.probe();
  assert.equal(probeApproval.ok, false);
  assert.equal(probeApproval.checks.find(c => c.id === 'no_approval').ok, false);

  const oldVer = await fixture({ userAgent: 'hoshino/0.91.0' }).app.probe();
  assert.equal(oldVer.ok, false);
  assert.equal(oldVer.checks.find(c => c.id === 'protocol').ok, false);

  const devBuild = await fixture({ userAgent: 'hoshino/0.0.0 (Android)', cliVersion: '0.0.0' }).app.probe();
  assert.equal(devBuild.ok, true);
  assert.equal(devBuild.serverVersion, '0.0.0');

  const noExp = await fixture({ unsupported: true }).app.probe();
  assert.equal(noExp.ok, false);
  assert.equal(noExp.checks.find(c => c.id === 'protocol').ok, false);

  const noDyn = await fixture({ failDynamicTools: true }).app.probe();
  assert.equal(noDyn.ok, false);
  assert.equal(noDyn.checks.find(c => c.id === 'dynamic_tools').ok, false);
});
