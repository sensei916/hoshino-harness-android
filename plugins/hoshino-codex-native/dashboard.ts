import {projectView} from './project.js';
import {join,relative,resolve} from 'node:path';
import {readdir,stat} from 'node:fs/promises';
import type {Context} from '../../node-host/src/platform.js';
import type {CodexRuntime} from './runtime.js';
const skip=/^(?:node_modules|\.|build$|vendor$|hoshino-isolated$|credentials|secrets?|private)/i;
async function assets(base:string,root:string){
  const queue=[root],media=[];
  let scanned=0;
  while(queue.length>0&&scanned<2500){
    const dir=queue.shift()!;
    const entries=await readdir(dir,{withFileTypes:true}).catch(()=>[]);
    for(const f of entries){
      if(++scanned>2500||skip.test(f.name))continue;
      const full=join(dir,f.name);
      if(f.isDirectory()&&relative(root,full).split('/').length<5){queue.push(full);continue;}
      if(!f.isFile()||!/\.(glb|webp|png|jpeg|jpg|mp4|webm|m4v|mov|mkv)$/i.test(f.name))continue;
      const info=await stat(full).catch(()=>null);
      if(!info||info.nlink!==1)continue;
      media.push({path:relative(base,full),name:f.name,modified:info.mtimeMs,size:info.size});
    }
  }
  return {media:media.sort((a,b)=>b.modified-a.modified).slice(0,100),truncated:scanned>=2500||media.length>100};
}
export async function dashboard(ctx:Context,native:CodexRuntime,sid:string,q:Record<string,unknown>){
  const state=native.status(sid);
  if(!sid||sid.length>256)throw Error('请先打开会话');
  const lens=ctx.get('hoshinoContext')?.lens;
  if(q.op==='preferences'){
    if(!lens)throw Error('上下文服务未就绪');
    return lens.preferences.save(sid,{pin:typeof q.pin==='string'?q.pin:undefined,trim:typeof q.trim==='boolean'?q.trim:undefined});
  }
  if(q.op==='dashboard'){
    const gate=ctx.get('hoshinoDeliveryGate')?.latest(sid);
    const agent=ctx.agents.get(sid as any);
    return {...state,scope:!!agent,lens:lens?.status(sid),gate};
  }
  const agent=ctx.agents.get(sid as any);
  const rt=ctx.get('studioRuntime');
  if(!agent||!rt)throw Error('请先载入会话工作区');
  const root=await rt.root({agent,signal:AbortSignal.timeout(15000)});
  const base=ctx.androidBridge.bootstrap.workspace;
  if(q.op==='project-view'){
    const diet=ctx.get('hoshinoDiet');
    if(!diet)throw Error('请等待脱敏服务加载');
    return projectView(rt,root,q,diet.redact);
  }
  if(q.op==='media-timeline'){
    const media=ctx.get('hoshinoMediaTimeline');
    if(!media)throw Error('未载入视频工坊');
    const policy=ctx.get('mobilePolicy')?.options.get(sid);
    const writable=!!policy&&['workspace-write','full-access'].includes(policy.tier??'')&&!policy.planMode&&
      state.policy!=='read-only'&&!ctx.get('hoshinoSwarm')?.wt.forSession(sid)?.owned;
    return media.handle(sid,root,q,writable);
  }
  if(q.op==='assets'){
    const [index,inspections]=await Promise.all([assets(base,root),ctx.get('hoshinoCraft')?.gallery.list(sid,root,base)]);
    return {...index,inspections:inspections??[]};
  }
  if(q.op==='capsule'){
    const create=ctx.get('hoshinoCapsule');
    if(!create)throw Error('接手包服务未就绪');
    const result=await create(sid,root,{goal:String(q.goal||'继续当前项目'),next:String(q.next||'复查尚未通过的验证项目'),
      out:'handoffs/handoff-'+Date.now()+'.zip'},AbortSignal.timeout(90000));
    return {...result,file:relative(base,join(root,result.path))};
  }
  const timeline=ctx.get('hoshinoTimeline'),diet=ctx.get('hoshinoDiet');
  if(!timeline||!diet)throw Error('快照服务未就绪');
  const action=String(q.action),seq=Number(q.seq),path=String(q.path),expected=String(q.expected);
  if(['restore','undo'].includes(action)){
    if(state.active||state.policy==='read-only')throw Error('请等待本轮结束并在可写工作区回退');
    return timeline.restore(sid,seq,resolve(root),path,expected,action==='undo');
  }
  return timeline.changes(sid,seq,resolve(root),action==='preview'?{path,expected,scrub:diet.redact}:undefined);
}
