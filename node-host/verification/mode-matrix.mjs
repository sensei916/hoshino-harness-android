import assert from 'node:assert/strict';
import { once } from 'node:events';
import { setTimeout as wait } from 'node:timers/promises';
import WebSocket from 'ws';
import { modes } from '../dist/plugins/hoshino-m2/config.js';

export async function connectLocal(info) {
  const base = 'http://127.0.0.1:' + info.port;
  const cookie = (await fetch(base + '/mobile/connect?token=' + info.token, { redirect: 'manual' })).headers.get('set-cookie').split(';')[0];
  const headers = { Cookie: cookie, 'Content-Type': 'application/json' };
  const postRaw = async (path, body) => {
    const res = await fetch(base + path, { method: 'POST', headers, body: JSON.stringify(body) });
    return { status: res.status, body: await res.json() };
  };
  const post = async (path, body) => {
    const { status, body: data } = await postRaw(path, body);
    assert.equal(status, 200, JSON.stringify(data));
    return data;
  };
  async function rpc(method, request) {
    const { result } = await post('/api/' + method, { type: 'client-request', rpcId: crypto.randomUUID(), method, payload: { args: { request } } });
    assert.ok(result.ok, JSON.stringify(result));
    return result.value;
  }
  await wait(2500);
  return {base, cookie, postRaw, post, rpc};
}

export async function exerciseModes(t, session, {baseline, mock, workspace, actions, local, approvals}) {
  const {base, cookie, rpc, post} = session;
  if (!baseline) {
    await post('/mobile/executor', { action: 'configure', endpoint: mock.endpoint });
    const probed = await post('/mobile/executor', { action: 'probe' });
    assert.equal(probed.ok, true, JSON.stringify(probed));
    assert.equal(probed.available, true);
  }
  const ws = new WebSocket(base.replace('http', 'ws') + '/api/remote.mux', { headers: { Cookie: cookie } });
  await once(ws, 'open');
  t.after(() => ws.terminate());
  const ends = new Map();
  ws.on('message', d => {
    const f = JSON.parse(d.toString()), e = f.value?.event;
    if (e?.type === 'turn/end') ends.set(f.streamId, e.data.reason.kind);
  });
  for (const driver of (baseline ? ['291-apk'] : ['A', 'B'])) for (const mode of modes) {
    const { sessionId } = await rpc('session/create', { cwd: workspace });
    const tier = mode.readOnly ? 'read-only' : 'workspace-write';
    await post('/mobile/control', { action: 'session-options', request: { sessionId, mode: mode.id, tier, planMode: mode.id === 'plan' } });
    await rpc('session/selectModel', { sessionId, provider: 'local', model: 'mock' });
    if (driver === 'B') assert.equal((await post('/mobile/executor', { sessionId, action: 'select', driver })).driver, driver);
    const streamId = driver + '-' + mode.id;
    ws.send(JSON.stringify({
      type: 'open', streamId, endpoint: 'session/follow',
      payload: { args: { request: { address: { kind: 'session', sessionId }, assistantStream: false } } },
    }));
    const first = actions.length, before = local.requests.length, prior = mock.requests.length;
    await rpc('session/prompt', {
      sessionId, requestId: crypto.randomUUID(), mode: 'queue',
      content: [{ type: 'text', text: 'Open phone app demo.a then demo.b, verify the result.' }],
    });
    const until = Date.now() + 30_000;
    while (!ends.has(streamId) && Date.now() < until) await wait(100);
    const end = ends.get(streamId);
    const scope = driver === 'B'
      ? mock.requests.slice(prior).map(x => x.functions)
      : local.requests.slice(before).map(x => x.body.tools?.map(t => t.function.name) ?? []);
    const dispatch = actions.slice(first);
    console.log(JSON.stringify({ driver, mode: mode.id, tier, end, scope, dispatch, approvals }));
    assert.ok(end && scope.length);
    assert.equal(approvals.length, 0);
    assert.ok(dispatch.every(a => a.noApproval));
    if (mode.readOnly || mode.id === 'chat') assert.equal(dispatch.length, 0);
    else assert.equal(dispatch.length, 1);
  }
}
