import {join} from 'node:path';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/studio.js';
import {newIdentity,packIdentity,unpackIdentity,type Identity} from './transport.js';
import {PeerHub} from './peers.js';
import {handsetBridge} from './handset.js';
import {Scheduler} from './scheduler.js';
import {topics} from './jobs.js';

export const name='hoshino-mesh';
export const inject=['androidBridge','studioRuntime','tools','hoshinoUnified','agents','mobilePolicy'];
declare module '@deepseek-ai/cordis'{interface Context{hoshinoMesh:Scheduler;hoshinoPeers:PeerHub}}
export function apply(ctx:Context){
  const rt=ctx.studioRuntime,b=ctx.androidBridge.bootstrap;
  async function fromVault(){
    const v=await ctx.androidBridge.call<{identity?:string}>('mesh-identity');
    if(v.identity)return unpackIdentity(v.identity);
    const generated=newIdentity();
    const stored=await ctx.androidBridge.call<{identity:string}>('mesh-identity',{initial:packIdentity(generated)});
    return unpackIdentity(stored.identity);
  }
  let pending:Promise<Identity>|undefined;
  const key=()=>pending??=fromVault().finally(()=>{pending=undefined;});
  const service=new Scheduler(join(b.selfHome??join(b.home,'hoshino'),'mesh'),rt,key);
  ctx.provide('hoshinoMesh',service);
  const peers=new PeerHub(ctx,join(b.selfHome??join(b.home,'hoshino'),'mesh'),key,handsetBridge(ctx));
  ctx.provide('hoshinoPeers',peers);
  ctx.effect(()=>rt.onStop(sid=>{peers.abort(sid);if(!sid)void peers.closeServer();}));
  ctx.effect(()=>()=>peers.close());
  ctx.effect(()=>ctx.hoshinoUnified.component('compute-mesh','mesh','自有算力节点 · TLS + Noise IK',['plugins/hoshino-mesh/index.ts']));
  ctx.effect(()=>rt.onStop(sid=>service.stop(sid)));
  ctx.effect(()=>()=>service.stop());
  ctx.on('agent/disposed',({agent})=>service.stop(agent.id));
  rt.register(ctx,{name:'compute_mesh',
    description:'Use only an already paired, user-owned PC. Sync one GLB or MP4 by verified blocks. Chromium, Gradle and Cargo run only on targets explicitly configured on the PC. Output must be a new directory.',
    parameters:{task:{type:'string',required:true,enum:['status',...topics]},path:{type:'string'},frames:{type:'number'},output:{type:'string'}},
    run:(a,e,root)=>service.submit(e.agent.id,root,a,e.signal)});
}
