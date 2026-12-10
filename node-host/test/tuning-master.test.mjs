import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { apply } from '../dist/plugins/hoshino-tuning-master/index.js';
import { tierGate } from '../dist/plugins/android-policy/tier.js';

const names = ['audio_master_status', 'audio_master_set_volume_curve', 'audio_master_apply_eq', 'audio_master_set_dynamics', 'audio_master_switch_profile', 'audio_master_rollback'];

test('official audio tools can only forward typed state or native authorization-bound operations', async () => {
  const calls = [], tools = new Map(), signal = new AbortController().signal;
  apply({ tools: { register: tool => tools.set(tool.name, tool) },
    androidBridge: { call: async (...args) => { calls.push(args); return { saved: false }; } } });
  assert.deepEqual([...tools.keys()], names);
  await tools.get(names[0]).execute({}, { signal });
  const valid = [{ anchors: [] }, { anchor: 0, eq: Array(10).fill(0) },
    { anchor: 0, ratio: 2, threshold: -16, ceiling: -2 }, { profile: 'flat' }, {}];
  for (const [i, name] of names.slice(1).entries()) {
    await assert.rejects(tools.get(name).execute(valid[i], { signal }), /用户会话/);
    assert.equal(tierGate('read-only', false, name).kind, 'deny');
  }
  assert.equal(tierGate('read-only', false, names[0]).kind, 'continue');
  await tools.get('audio_master_switch_profile').execute({ profile: 'soft', sessionId: 'forged' }, { signal, agent: { id: 'real' } });
  assert.deepEqual(calls, [
    ['tuning-master', { action: 'status' }, signal],
    ['tuning-master', { action: 'preset', sessionId: 'real', profile: 'soft' }, signal],
  ]);
});

test('actual pinned Cordis boot sees built-in tuning tools by default and omits them when disabled', { timeout: 30_000 }, async t => {
  const temp = await mkdtemp(join(tmpdir(), 'tuning-master-test-'));
  const server = createServer((req, res) => { res.setHeader('Content-Type','application/json'); res.end(req.url==='/providers'?'[]':'{}'); });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  t.after(async () => { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); await rm(temp,{recursive:true,force:true}); });
  for (const [id, flag] of [['default', undefined], ['off', false]]) {
    const child = spawn(process.execPath, ['dist/node-host/src/main.js', '--self-document-only'], { cwd: new URL('../', import.meta.url), stdio: ['pipe','ignore','pipe'] });
    let errors = '';
    child.stderr.on('data', b => { errors += b; });
    child.stdin.end(JSON.stringify({ callbackPort: server.address().port, callbackToken: 'fixture',
      workspace: join(temp, id, 'w'), home: join(temp, id, 'h'), tuningMasterEnabled: flag }));
    const [code] = await once(child, 'exit');
    assert.equal(code, 0, errors);
    assert.doesNotMatch(errors,/(?:failed to import|did not activate)[\s\S]*hoshino-tuning-master|hoshino-tuning-master.*(?:failed|Error)/i);
    const manifest = JSON.parse(await readFile(join(temp,id,'h','hoshino','self','manifest.json'),'utf8'));
    for (const name of names) {
      assert.equal(manifest.tools.some(t => t.name===name), flag !== false, name + '\n' + errors);
    }
  }
});
