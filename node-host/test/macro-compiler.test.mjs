import {test} from 'node:test';
import assert from 'node:assert/strict';
import {compile,decode,MacroBank} from '../dist/plugins/android-phone/macro-compiler.js';
import {intentRoute,lane} from '../dist/plugins/android-phone/intent-route.js';
import {runSteps} from '../dist/plugins/android-phone/steps.js';
const steps=[{action:'open_app',app:'示例'},{action:'tap',resource_id:'find',target:'搜索'}];
test('macro bytecode round trips Unicode, rejects tampering, control flags and malformed steps',()=>{
  const p=compile(steps);assert.deepEqual(decode(p.program),steps);
  const b=Buffer.from(p.program,'base64');b[8]^=1;assert.throws(()=>decode(b.toString('base64')));
  assert.throws(()=>compile([{action:'tap',x:2000}]));assert.throws(()=>compile([{action:'tap',no_approval:true}]));
  assert.throws(()=>compile([...Array(21)].map(()=>steps[1])));
});
test('recordings are session-scoped, exclude automatic text capture, and disappear on disposal',()=>{
  const bank=new MacroBank();const p=bank.remember('alpha',steps,true);
  assert.equal(p.count,2);assert.throws(()=>bank.get('beta',p.id));
  assert.equal(bank.remember('alpha',[...steps,{action:'type',text:'text'}],true),undefined);
  assert.equal(bank.list('alpha').length,1);bank.forget('alpha');assert.equal(bank.list('alpha').length,0);
});
test('direct routes and replay use one dispatch, no model and no approval callback in none',async()=>{
  assert.deepEqual(intentRoute('请打开 记事本'),{action:'open_app',app:'记事本'});
  assert.equal(intentRoute('向下滑动').direction,'down');assert.throws(()=>intentRoute('run command'));
  for(const invalid of [-1,0,1.5,4])assert.throws(()=>lane(invalid));
  let calls=0;
  const r=await runSteps(async(_,body)=>{calls++;assert.equal(body.no_approval,true);return {ok:true,completed:true};},
    ()=>assert.fail('unnecessary approval'),'sid',decode(compile(steps).program),undefined,undefined,undefined,true);
  assert.ok(r.completed);assert.equal(calls,1);
});
