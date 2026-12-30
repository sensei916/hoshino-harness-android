import test from 'node:test';
import assert from 'node:assert/strict';
import {DshStream} from '../dist/plugins/hoshino-quota-router/dsh-stream.js';
import {AccountPool} from '../dist/plugins/hoshino-quota-router/pool.js';
const providers=['a','b','c','d'].map((id,i)=>({id,type:i===2?'anthropic':'openai-compatible',models:['m'],baseURL:i===1?'https://other.invalid/':'http://localhost/v1'}));
const failed={type:'finish',reason:{kind:'error',failure:{code:'RATE_LIMITED',message:'5h usage limit',status:429}}};
test('DSH first-frame retry keeps provider scope and model, honors five hour reset, no duplicate body',async()=>{
  const pool=new AccountPool(()=>0),router=new DshStream(pool);
  const request={provider:'a',model:'m',messages:[{role:'user',content:'fixture'}]};
  let retry=0;
  const result=await Array.fromAsync(router.stream(request,providers,async function*(){yield failed;},async function*(o){
    retry++;assert.equal(o.provider,'d');assert.equal(o.messages,request.messages);
    assert.ok(router.retrying(o));
    yield {type:'finish',reason:{kind:'stop'}};
  }));
  assert.equal(retry,1);assert.equal(result[0].reason.kind,'stop');assert.equal(pool.entry('a').until,18000000);
  assert.equal(pool.entry('a').switches,1);
});
test('DSH exposes a failure after a tool delta, never issues it again',async()=>{
  const router=new DshStream(new AccountPool());
  const rows=await Array.fromAsync(router.stream({provider:'a',model:'m'},providers,async function*(){
    yield {type:'tool-call-delta'};yield failed;
  },()=>assert.fail('replayed a tool')));
  assert.equal(rows.length,2);assert.equal(rows[1],failed);
});
