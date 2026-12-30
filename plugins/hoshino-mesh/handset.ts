import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/timeline.js';
import type {} from '../android-policy/index.js';
import type {ToolCallId} from '@deepseek-ai/dsh-llm';
import {createHash,randomUUID} from 'node:crypto';
import type {Features} from './worker.js';
/** Called only after paired transport admission. Return a fingerprint, never the screen. */
export function handsetBridge(ctx:Context):NonNullable<Features['handset']>{
  return async (q,signal)=>{
    const start=performance.now();
    const h=await ctx.agents.create({signal,meta:{cwd:ctx.androidBridge.bootstrap.workspace}});
    try{
      ctx.mobilePolicy.options.set(h.agent.id,{tier:'workspace-write',mode:'phone'});
      const batch=await ctx.tools.execute({agent:h.agent,signal,calls:[{type:'tool-call',id:randomUUID() as ToolCallId,
        name:'phone_intent_route',arguments:JSON.stringify({intent:q.intent,lane:q.slot})}]});
      const result=batch.results[0]?.result;
      const text=typeof result?.value==='string'?result.value:'';
      const v=JSON.parse(text.split('\n')[0]||'{}');
      const ok=!!result&&!result.isError&&!v.needs_user&&!v.error&&v.ok!==false&&
        (v.ok===true||v.results?.length>0&&v.results.every((x:any)=>x.ok===true&&x.met!==false));
      const receipt=createHash('sha256').update(JSON.stringify([q.operation,q.slot,ok,text])).digest('hex');
      return {ok,slot:q.slot,ms:Math.round(performance.now()-start),receipt};
    }finally{ctx.mobilePolicy.options.delete(h.agent.id);await h.dispose();}
  };
}
