import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-token-diet/index.js';
import {join} from 'node:path';
import {ContextPreferences} from './preferences.js';
import {CacheGuard} from './cache-guard.js';
import {notify} from './state.js';

type Slices={system:number;tools:number;user:number;assistant:number;tool:number;other:number};
const size=(value:unknown)=>Buffer.byteLength(JSON.stringify(value??''));
export function slices(options:any){
  const b:Slices={system:options.system?size(options.system):0,tools:options.tools?size(options.tools):0,user:0,assistant:0,tool:0,other:0};
  for(const m of options.messages??[]){
    const bucket=(['system','user','assistant','tool'].includes(m.role)?m.role:'other') as keyof Slices;
    b[bucket]+=size(m.content);
  }
  return b;
}
export class ContextLens{
  private guard=new CacheGuard();
  private sizes=new Map<string,Slices>();
  readonly preferences:ContextPreferences;
  private started=new WeakMap<object,number>();
  private traces=new Map<string,Array<{name:string;at:number;ms:number;ok:boolean}>>();
  constructor(private ctx:Context){
    const b=ctx.androidBridge.bootstrap;
    this.preferences=new ContextPreferences(join(b.selfHome??join(b.home,'hoshino'),'state','context-pins'),s=>{
      const filter=ctx.get('hoshinoDiet');if(!filter)throw Error('脱敏服务未就绪');return filter.redact(s);
    });
  }
  projectNative(id:string,input:any[]){return this.preferences.project(id,input,true);}
  start(exec:object){this.started.set(exec,performance.now());}
  trace(exec:any,result:any){
    const sid=String(exec.agent?.id??''),start=this.started.get(exec);
    if(!sid||start===undefined)return;
    this.started.delete(exec);
    const rows=this.traces.get(sid)??[];
    rows.push({name:String(exec.name).replace(/[^a-zA-Z0-9._-]/g,'').slice(0,48),at:Date.now(),
      ms:Math.round((performance.now()-start)*10)/10,ok:!result.isError});
    if(this.traces.size>=256)this.traces.delete(this.traces.keys().next().value!);
    this.traces.set(sid,rows.slice(-24));
  }
  async forget(sid:string){this.sizes.delete(sid);this.traces.delete(sid);await this.preferences.forget(sid);}
  observe(sid:string,model:string,system:unknown,tools:unknown){
    const pin=this.guard.observe(sid,model,system,tools);
    // Never substitute stale instructions or changed tool permissions for a cache hit.
    if(pin.reason==='system'||pin.reason==='tools')
      notify(this.ctx.androidBridge,sid.replace(/@codex$/,''),'cache-break',
        pin.reason==='system'?'系统提示已变更，已更新缓存前缀。':'工具定义已变更，已更新缓存前缀。',{reason:pin.reason});
    return pin.key;
  }
  record(options:any){
    if(!options.sessionId||options.purpose)return;
    const sid=String(options.sessionId);
    const sys=options.system??options.messages?.filter((m:any)=>m.role==='system').map((m:any)=>m.content);
    this.observe(sid,JSON.stringify([options.provider,options.model]),sys,options.tools);
    this.sizes.set(sid,slices(options));
    if(this.sizes.size>512)this.sizes.delete(this.sizes.keys().next().value!);
  }
  status(sid:string){
    return {preferences:sid?this.preferences.status(sid):undefined,steps:this.traces.get(sid)??[],bytes:this.sizes.get(sid),dsh:this.guard.status(sid),codex:this.guard.status(sid+'@codex'),
      terminal:this.ctx.get('hoshinoDiet')?.status(sid)};
  }
}
