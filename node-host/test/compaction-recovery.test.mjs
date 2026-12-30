import {test} from 'node:test';
import assert from 'node:assert/strict';
import {recoveryOrder} from '../dist/plugins/hoshino-context/preferences.js';
const msg=(role,kind,summary)=>Object.freeze({role,source:Object.freeze({kind,summary})});
const checkpoint=msg('user','compact-checkpoint');
const call=msg('assistant','model'), a=msg('tool','tool'), b=msg('tool','tool');
const system=msg('user','runtime-context'),catalog=msg('user','skill-catalog');
const hint=msg('user','hoshino-turn-policy','任务进度');
test('compaction: keep parallel tool receipts adjacent and last, preserve prefix and immutable log',()=>{
  const log=Object.freeze([checkpoint,call,a,b,system,catalog,hint]);
  const projected=recoveryOrder(log);
  assert.deepEqual(projected,[checkpoint,system,catalog,hint,call,a,b]);
  assert.equal(log.at(-1),hint);
  assert.equal(projected,recoveryOrder(projected));
  const next=[...log,msg('assistant','model')];
  assert.deepEqual(recoveryOrder(next).slice(0,-1),projected);
});
test('never reorder human input, policy stops, unknown sources or orphan receipts',()=>{
  for(const row of [msg('user','user'),msg('user','hoshino-guard'),msg('user','plugin')]){
    const log=[checkpoint,call,a,b,system,row,hint];assert.equal(log,recoveryOrder(log));
  }
  for(const log of [[b,hint],[call,hint],[call,b,msg('user','hoshino-turn-policy','empty reply')]])
    assert.equal(log,recoveryOrder(log));
});
