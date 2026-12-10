import {test} from 'node:test';
import assert from 'node:assert/strict';
import {modelPhase,routeFrom,transientModelFailure,TurnRoutes} from '../dist/plugins/hoshino-m2/model-routing.js';
import {localModelEndpoint,modelProfile} from '../dist/plugins/android-api/model-profile.js';

const route=(providerId,modelId)=>({providerId,modelId});
test('phase detection uses only local rules and explicit chat mode never picks an agent phase',()=>{
 assert.equal(modelPhase('做一个完整代码项目','chat'),'chat');
 assert.equal(modelPhase('做一个完整代码项目','standard'),'artifact');
 assert.equal(modelPhase('Please format this','standard'),'action');
 assert.equal(modelPhase('你好','standard'),'chat');
 assert.equal(routeFrom({providerId:'p',modelId:null}),undefined);
 assert.equal(routeFrom({providerId:'p\n',modelId:'m'}),undefined);
});
test('fallback permits at most three exact models with stable ordering and no repeat',()=>{
 const r=new TurnRoutes(1,'chat',route('a','m1'),[
  route('a','m1'), route('a','m2'), route('a','m2'), route('b','m1'), route('c','m1'), route('d','m1'),
 ]);
 assert.deepEqual(r.failover({status:503},()=>true),route('a','m2'));
 assert.deepEqual(r.failover({status:429},()=>true),route('b','m1'));
 assert.deepEqual(r.failover({code:'TRANSPORT'},()=>true),route('c','m1'));
 assert.equal(r.failover({status:503},()=>true),undefined);
});
test('a failed eligibility check and nontransient errors do not consume a configured route',()=>{
 const r=new TurnRoutes(1,'action',route('a','m'),[route('b','m')]);
 for(const failure of [{status:401},{status:402,code:'SERVER'},{status:404},{status:429,message:'insufficient_quota'},{code:'EMPTY_RESPONSE'},{status:400,message:'network word'}]){
  assert.equal(transientModelFailure(failure),false);
  assert.equal(r.failover(failure,()=>true),undefined);
 }
 assert.equal(r.failover({status:503},()=>false),undefined);
 assert.deepEqual(r.failover({status:503},()=>true),route('b','m'));
});
test('local endpoint classification does not equate a vendor model name or misleading host with LAN',()=>{
 for (const base of ['http://localhost:11434','http://127.0.0.1:11434','http://192.168.0.2','http://172.31.1.2','http://[::1]:11434','http://[fd12::1]']) assert.equal(localModelEndpoint(base),true,base);
 for (const base of ['https://api.example.com','https://10.example.com','https://192.168.1.2.example.com','https://172.32.0.1','not a url']) assert.equal(localModelEndpoint(base),false,base);
 const p=modelProfile({baseURL:'http://127.0.0.1:11434'},'qwen3','chat');
 assert.equal(p.family,'qwen');
 assert.equal(p.localEndpoint,true);
});
