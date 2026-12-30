import {randomUUID} from 'node:crypto';
import {basename,resolve,relative,join} from 'node:path';
import {mkdtemp,rename,rm,stat} from 'node:fs/promises';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {decodeTimeline,waveform} from './waveform.js';
import {compose} from './cut-compose.js';

type Meta=Awaited<ReturnType<typeof decodeTimeline>>;
type Source=Meta&{sha256:string;session:string;name:string;stamp:string;sample?:Awaited<ReturnType<typeof waveform>>};
const validIndex=(x:unknown,n:number)=>Number.isSafeInteger(x)&&(x as number)>=0&&(x as number)<n;
async function stamp(path:string){
  const s=await stat(path,{bigint:true});
  return [s.dev,s.ino,s.size,s.mtimeNs,s.ctimeNs].join(':');
}
const at=(row:Source,n:number)=>row.pts?.[n]??n/row.m.fps;
export function interval(row:Meta,start:number,end:number){
  if(!validIndex(start,row.frames)||!validIndex(end,row.frames+1)||end<=start)throw Error('需要有效的半开帧区间 [起点, 终点)');
  const from=row.pts?.[start]??start/row.m.fps,to=row.pts?.[end]??end/row.m.fps;
  const fps=(end-start)/(to-from);
  if(!Number.isFinite(fps)||fps<1||fps>120.000001)throw Error('选段需要 1–120 fps。请先转帧率');
  return {start,end,from,to,sourceFrames:row.frames,fps:Math.min(120,fps)};
}
export class MediaTimeline{
  private cache=new Map<string,Source>();
  private jobs=new Map<string,{sid:string;op:AbortController}>();
  private releases:()=>void;
  constructor(private rt:StudioRuntime,private base:string){this.releases=rt.onStop(sid=>this.stop(sid));}
  stop(sid?:string){
    for(const [,row] of this.jobs)if(!sid||row.sid===sid)row.op.abort();
    for(const [key,row] of this.cache)if(!sid||sid===row.session)this.cache.delete(key);
  }
  close(){this.stop();this.releases();}
  async handle(sid:string,root:string,q:Record<string,any>,writable:boolean){
    const action=q.action,job=String(q.job??'');
    if(!sid||!/^[a-zA-Z0-9_-]{1,70}$/.test(job))throw Error('缺少会话或操作标识');
    const id=JSON.stringify([sid,job]);
    if(action==='cancel'){const task=this.jobs.get(id);task?.op.abort();return {cancelled:!!task};}
    if(!['wave','frame','cut'].includes(action)||typeof q.path!=='string')throw Error('需要本地工作区视频');
    if(action==='cut'&&!writable)throw Error('请在可写工作区执行此操作');
    if(this.jobs.has(id)||this.jobs.size>=6)throw Error('正在处理其他视频操作');
    const op=new AbortController(),signal=AbortSignal.any([op.signal,AbortSignal.timeout(action==='cut'?900000:300000)]);
    this.jobs.set(id,{sid,op});
    try{
      const name=relative(root,resolve(this.base,q.path));
      if(!/\.(mp4|mov|m4v|mkv|webm)$/i.test(name))throw Error('不支持的视频文件');
      const {rt}=this,file=await rt.file(root,name),key=JSON.stringify([sid,root,name]);
      const rev=await stamp(file);
      let row=this.cache.get(key);
      if(!row||row.stamp!==rev){
        if(action!=='wave')throw Error('视频已变化，请刷新时间轴');
        const meta=await decodeTimeline(rt,root,name,signal,sid);
        const sha256=await rt.hash(file);
        row={...meta,name,stamp:rev,session:sid,sha256};
      }
      if(action==='wave'){
        row.sample??=await waveform(rt,root,name,row.m,signal,sid);
        signal.throwIfAborted();
        if(await stamp(file)!==rev)throw Error('视频在分析期间变化');
        this.cache.delete(key);this.cache.set(key,row);
        while(this.cache.size>6)this.cache.delete(this.cache.keys().next().value!);
        const marks=row.pts?.length&&row.pts.length<=16384?row.pts.map(x=>Math.round(x*1e6)):undefined;
        return {sha256:row.sha256,frames:row.frames,durationUs:Math.round(row.duration*1e6),fps:row.m.fps,ptsUs:marks,
          indexed:!!row.pts,hasAudio:!!row.m.audio,...row.sample};
      }
      if(q.sha256!==row.sha256)throw Error('请先重新读取文件');
      if(action==='frame'){
        if(!validIndex(q.frame,row.frames))throw Error('帧号越界');
        const n=Number(q.frame);
        const pic=await rt.run('ffmpeg',['-hide_banner','-loglevel','error','-nostdin','-threads','2','-filter_threads','1',
          '-protocol_whitelist','file,pipe','-i',file,'-map','0:v:0','-an','-vf',
          'select=eq(n\\,'+n+'),scale=768:768:force_original_aspect_ratio=decrease:force_divisible_by=2',
          '-frames:v','1','-threads','1','-c:v','mjpeg','-q:v','4','-f','image2pipe','pipe:1'],
          {sid,cwd:root,signal,timeoutMs:240000,maxBytes:2*1024*1024});
        if(pic.stdout.length<16||pic.stdout.readUInt16BE(0)!==0xffd8||await stamp(file)!==rev)throw Error('无法核对指定帧');
        return {frame:n,ptsUs:Math.round(at(row,n)*1e6),jpeg:pic.stdout.toString('base64')};
      }
      const clock=interval(row,q.start_frame,q.end_frame);
      if(await rt.hash(file)!==row.sha256)throw Error('源文件在剪辑前发生变化');
      const folder=await rt.file(root,'clips','dir');
      const temp=await mkdtemp(join(folder,'.timeline-'));
      const out=relative(root,join(temp,'selection.mp4'));
      try{
        const made=await compose(rt,root,{path:name,out,segments:[{start:clock.start,end:clock.end}],fps:clock.fps},signal,sid,clock);
        signal.throwIfAborted();
        if(await stamp(file)!==rev||made.media.frames!==clock.end-clock.start)throw Error('源文件或导出帧数发生变化');
        const title=basename(name).replace(/\.[^.]+$/,'').slice(0,26);
        const target='clips/'+title+'-'+clock.start+'-'+clock.end+'-'+randomUUID().slice(0,10)+'.mp4';
        const path=await rt.file(root,target,'output');
        await rename(join(temp,'selection.mp4'),path);
        return {path:relative(this.base,path),sha256:made.sha256,start_frame:clock.start,end_frame:clock.end,
          frames:made.media.frames,checks:made.checks,fps:made.media.fps,seconds:made.media.duration};
      }finally{await rm(temp,{recursive:true,force:true});}
    }finally{this.jobs.delete(id);}
  }
}
