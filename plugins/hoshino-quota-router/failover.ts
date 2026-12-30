import type {Provider} from '../../node-host/src/platform.js';
import {AccountPool} from './pool.js';
export type Attempt = {status:number;headers?:Headers;discard?:()=>Promise<void>;commit:()=>Promise<void>};
export async function failover(pool:AccountPool, providers:Provider[], id:string, model:string,
  run:(p:Provider)=>Promise<Attempt>, signal:AbortSignal) {
  const eligible=pool.candidates(providers,id,model);
  if(!eligible.length)throw Object.assign(Error('账户不可用，检查额度和模型配置'),{status:429});
  for(const [i,p] of eligible.entries()){
    signal.throwIfAborted();
    const a=await run(p);
    const retry=pool.report(p.id,a.status,a.headers);
    if(retry&&i+1<eligible.length){
      await a.discard?.();pool.entry(p.id).switches++;continue;
    }
    // Once a response or action has been observed, never retry that operation.
    await a.commit();
    return p.id;
  }
  throw Error('额度池没有可用账户');
}
