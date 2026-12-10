import type { Context } from '../../node-host/src/platform.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import {performance} from 'node:perf_hooks';
import {snapshot} from './paths.js';
import {listenSnapshot, type Mount} from './dav.js';

type Json=string|number|boolean|null|Json[]|{[key:string]:Json};
type Status={state:'off'}|{state:'active',mode:'read'|'copy',expiresAt:number};
type Claim={directory:string;write:boolean;password:string;id:string};
export interface WorkspaceDavControl { invoke(op:string,request:Record<string,unknown>):Promise<Json>;status():Status }
declare module '@deepseek-ai/cordis' { interface Context { workspaceDav:WorkspaceDavControl } }
export const name='hoshino-workspace-dav',inject=['tools','androidBridge'];
const TTL=10*60*1000;
const token=(s:unknown):s is string=>typeof s==='string'&&/^[A-Za-z0-9_-]{40,64}$/.test(s);
function onlyKey(r:Record<string,unknown>,k:string):string {
  if(Object.keys(r).length!==1||!token(r[k]))throw Error('Native consent required');
  return r[k] as string;
}
export function apply(ctx:Context){
  const bridge=ctx.androidBridge;let gen=0,closed=false,busy=false,mount:Mount|undefined,expires=0,until=0,mode:'read'|'copy'='read',id='';
  let timer:ReturnType<typeof setTimeout>|undefined;
  function stop(){gen++;clearTimeout(timer);mount?.close();mount=undefined;expires=0;until=0;id='';}
  const alive=()=>!closed&&performance.now()<until;
  const status=():Status=>mount&&alive()?{state:'active',mode,expiresAt:expires}:{state:'off'};
  const nativeActive=async(s:string)=>{try{return (await bridge.call<{ok:boolean}>('workspace-dav-active',{id:s},AbortSignal.timeout(1800))).ok===true;}catch{return false;}};
  async function invoke(op:string,r:Record<string,unknown>):Promise<Json>{
    if(closed||bridge.bootstrap.safeMode)throw Error('Workspace sharing disabled');
    if(op==='workspace-dav-start'){
      const proof=onlyKey(r,'proof');
      if(busy||mount&&alive())throw Error('Another share is active');
      busy=true;stop();const generation=gen;let opened:Mount|undefined;
      try{
        const c=await bridge.call<Claim>('workspace-dav-claim',{proof,op:'start'},AbortSignal.timeout(2200));
        if(!c||!token(c.id)||!token(c.password)||typeof c.write!=='boolean'||typeof c.directory!=='string')throw Error();
        const data=await snapshot(bridge.bootstrap.workspace,c.directory);
        if(closed||gen!==generation||!await nativeActive(c.id))throw Error();
        until=performance.now()+TTL;expires=Date.now()+TTL;id=c.id;mode=c.write?'copy':'read';
        opened=await listenSnapshot(data,c.password,c.write,()=>generation===gen&&alive(),()=>nativeActive(c.id));
        if(closed||gen!==generation||!await nativeActive(c.id))throw Error();
        mount=opened;opened=undefined;timer=setTimeout(stop,TTL).unref();
        return {port:mount.port,count:mount.count()};
      }catch{opened?.close();if(gen===generation)stop();throw Error('未开启挂载：授权无效，或所选目录含链接、不受支持的文件或超出限额');}
      finally{busy=false;}
    }
    if(op==='workspace-dav-stop'){
      const wanted=onlyKey(r,'id'); if(wanted===id)stop();return {};
    }
    if(op==='workspace-dav-export'){
      const proof=onlyKey(r,'proof');
      const c=await bridge.call<{id:string}>('workspace-dav-claim',{proof,op:'export'},AbortSignal.timeout(2200));
      if(!mount||!alive()||!token(c.id)||c.id!==id||mode!=='copy'||!await nativeActive(c.id)||!mount||c.id!==id||!alive())throw Error('挂载已失效');
      return {changes:mount.changes()};
    }
    throw Error('Unsupported workspace sharing operation');
  }
  ctx.provide('workspaceDav',{invoke,status});
  ctx.tools.register(defineTool({
    name:'phone_workspace_share_status',description:'只读：查询机主手动开启的本地工作区挂载，不返回地址、路径或凭据。',parameters:{},
    output:{schema:{type:'object',additionalProperties:false,properties:{state:{type:'string',required:true},mode:{type:'string'},expiresAt:{type:'number'}}},render:(_a,v)=>[{type:'text',text:JSON.stringify(v)}]},
    execute:async(args)=>{
      if(Object.keys(args).length)throw Error('No arguments allowed');
      const current=gen;
      // A dropped native stop notification should not leave a stale “active” report.
      if(mount && (!alive() || !await nativeActive(id)) && current===gen)stop();
      return status();
    },
  }));
  ctx.effect(()=>()=>{closed=true;stop();});
}
