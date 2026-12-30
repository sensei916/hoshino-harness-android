import {DshStream} from './dsh-stream.js';
import type {Context,Provider} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/index.js';
import {AccountPool} from './pool.js';
import {failover,type Attempt} from './failover.js';
import {OperationLedger} from './ledger.js';
import {costTier,higherTier} from './cost-router.js';
import {handoff5} from './handoff5.js';
export const name='hoshino-quota-router';
export const inject=['androidBridge','hoshinoUnified'];
export class QuotaRouter {
  readonly pool=new AccountPool();
  readonly dsh=new DshStream(this.pool);
  readonly ledger=new OperationLedger();
  private upgrades=new Map<string,number>();
  escalate(sid:string){
    this.upgrades.set(sid,Date.now()+600000);
    if(this.upgrades.size>256)this.upgrades.delete(this.upgrades.keys().next().value!);
  }
  resolveTier(sid:string,model:string,models:string[]){
    if((this.upgrades.get(sid)??0)<=Date.now())return model;
    this.upgrades.delete(sid);
    return higherTier(model,models);
  }
  tier=costTier;
  handoff=handoff5;
  dispatch(providers:Provider[],id:string,model:string,run:(p:Provider)=>Promise<Attempt>,signal:AbortSignal){
    return failover(this.pool,providers,id,model,run,signal);
  }
}
declare module '@deepseek-ai/cordis' {interface Context{hoshinoQuota:QuotaRouter}}
export function apply(ctx:Context) {
  const quota=new QuotaRouter();
  ctx.provide('hoshinoQuota',quota);
  ctx.effect(()=>ctx.hoshinoUnified.component('quota-router','quota','账户额度与幂等续接',
    ['plugins/hoshino-quota-router/index.ts'],{status:()=>({accounts:quota.pool.view()})}));
}
