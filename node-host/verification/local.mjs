// Host cost only. No Android rendering, input, transport, model, or network.
import {mkdtempSync,rmSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import assert from 'node:assert/strict';
import {Sessions} from '../dist/plugins/hoshino-unified/sessions.js';
import {repeatMoving,render} from '../dist/plugins/android-phone/steps.js';
const root=mkdtempSync(join(tmpdir(),'local-batch-'));
const signal=new AbortController().signal;
const sessions=new Sessions(root);
const request={target:'移动',count:210,app:'demo'};
const script='repeat_tap '+JSON.stringify(request);
const clock=()=>process.hrtime.bigint();
const ns=t=>Number(clock()-t);
const rounds=[];
try{
  for(let turn=1;turn<=12;turn++){
    const owner=sessions.begin('synthetic',turn,signal);
    const start=clock();
    const sample={warm:turn<=2,batches:[],checkpoint_ns:[]};
    const result=await sessions.execute(owner,{name:'phone_do_steps',callId:'call',arguments:{script},signal},async()=>{
      sample.beforeBody_ns=ns(start);
      const rows=await repeatMoving(async(_,batch)=>{
        sample.batches.push(batch.steps.length);
        return {completed:true,moving_last:String(sample.batches.length),results:batch.steps.map((_,index)=>({ok:true,index}))};
      },()=>assert.fail(),'synthetic',request,'连续点击移动210次',signal,true,n=>{
        const at=clock();
        sessions.checkpoint(owner,n);
        sample.checkpoint_ns.push(ns(at));
      });
      const value=render(rows);
      sample.beforeReceipt_ns=ns(start);
      return {value,isError:false};
    });
    sample.total_ns=ns(start);
    assert.equal(JSON.parse(result.value).local_prefix,210);
    assert.deepEqual(sample.batches,[...Array(10).fill(20),10]);
    assert.equal(sample.checkpoint_ns.length,10);
    rounds.push(sample);
  }
  console.log(JSON.stringify({source:'synthetic_node_only',node:process.version,rounds},null,1));
}finally{rmSync(root,{recursive:true,force:true});}
