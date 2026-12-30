import {createHash} from 'node:crypto';
import {readFile,stat} from 'node:fs/promises';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/studio.js';
import {BrowserPool} from './pool.js';
import {publicReceipt,verify} from './verify.js';
export const name='hoshino-browser-cdp';
export const inject=['studioRuntime','tools','hoshinoUnified','androidBridge'];
const source={path:{type:'string'},url:{type:'string'}};
const view={tab:{type:'string'},width:{type:'number'},height:{type:'number'}};
const capture={out:{type:'string'},delta:{type:'boolean'}};
const actions={type:'array',items:{type:'object',additionalProperties:false,properties:{
  kind:{type:'string',enum:['tap','fill','focus','swipe','wait','press','scroll']},selector:{type:'string'},
  x:{type:'number'},y:{type:'number'},x2:{type:'number'},y2:{type:'number'},ms:{type:'number'},value:{type:'string'}}}};
declare module '@deepseek-ai/cordis'{interface Context{hoshinoBrowser:Pick<BrowserPool,'dispatch'>;browserPreview:(a:any,e:any)=>Promise<unknown>}}
export function apply(ctx:Context){
  const rt=ctx.studioRuntime;
  const pool=new BrowserPool(rt,(body,signal)=>ctx.androidBridge.call('browser-cdp',body,signal));
  ctx.provide('hoshinoBrowser',{dispatch:r=>pool.dispatch(r)});
  ctx.on('agent/disposed',({agent})=>{void pool.dispose(agent.id);});
  ctx.effect(()=>rt.onStop(sid=>{void pool.dispose(sid);}));
  ctx.effect(()=>()=>{void pool.dispose();});
  ctx.effect(()=>ctx.hoshinoUnified.component('browser-cdp','executors','本地多视口交互与动画检验',['plugins/hoshino-browser-cdp/index.ts']));
  async function page(root:string,a:any){
    if(!a.path)return {url:a.url};
    if(a.url||!/\.html?$/i.test(a.path))throw Error('请选择一个独立 HTML 或本地地址');
    const path=await rt.file(root,a.path);
    if((await stat(path)).size>2*1024*1024)throw Error('请用本地服务提供较大的网页');
    return {html:await readFile(path,'utf8')};
  }
  ctx.provide('browserPreview',async(a:any,e:any)=>{
    const root=await rt.root(e);
    if(!['open','snapshot','close'].includes(a.operation))throw Error('请使用 browser_act 提交本地操作');
    const action=a.operation==='snapshot'?'step':a.operation;
    const r=await pool.dispatch({action,sessionId:e.agent.id,tab:a.tab??'main',width:a.width??390,height:a.height??844,
      ...(action==='open'?await page(root,a):{}),signal:e.signal,picture:!!a.out});
    return publicReceipt(rt,root,r,a.out);
  });
  for(const [tool,description,parameters] of [
    ['snapshot','Read the accessibility tree or a delta. Request a JPEG by setting out.',{...view,...capture}],
    ['act','Batch touch, focus, text and scrolling gestures in one trip, then read the updated tree.',{...view,...capture,actions}],
  ] as const){
    rt.register(ctx,{name:'browser_'+tool,description,parameters,
      run:async(a,e,root)=>{
        const action='step';
        const r=await pool.dispatch({action,sessionId:e.agent.id,tab:a.tab??'main',width:a.width??390,height:a.height??844,
          actions:a.actions,signal:e.signal,delta:a.delta,picture:!!a.out});
        return publicReceipt(rt,root,r,a.out);
      }});
  }
  rt.register(ctx,{name:'browser_verify',description:'Three touch viewports, error and occlusion checks and 0/400/900ms frame differences. Supply actions and expected visible text for live interaction.',
    parameters:{...source,actions,expect:{type:'string'},animate:{type:'boolean'},out:{type:'string',required:true}},
    run:async(a,e,root)=>{
      const input=await page(root,a);
      const result=await verify(pool,rt,root,e.agent.id,{...a,...input},e.signal);
      return {...result,entrySha256:input.html?createHash('sha256').update(input.html).digest('hex'):undefined};
    }});
}
