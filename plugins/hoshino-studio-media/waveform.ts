import {probe,type Media} from './probe.js';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
const numberOrZero=(s:string)=>{const n=Number(s);return Number.isFinite(n)?Math.round(Math.min(1,10**(n/20))*1000):0;};
type Envelope={peak:number[];rms:number[]};
export function unpackEnvelope(raw:string,bins:number,rate:number,group:number,seconds:number,offset=0):Envelope{
  const peak=Array(bins).fill(0),rms=Array(bins).fill(0);
  const matches=[...raw.matchAll(/lavfi\.astats\.Overall\.(Peak_level|RMS_level)=([^\r\n]+)/g)];
  if(matches.length<2||matches.length%2!==0)throw Error('没有获取到完整的音量数据');
  let n=0;
  for(let i=0;i<matches.length;i+=2){
    const pair=matches.slice(i,i+2);
    const p=pair.find(m=>m[1]==='Peak_level'),r=pair.find(m=>m[1]==='RMS_level');
    if(!p||!r)throw Error('音量数据不完整');
    const at=(offset+n++*group/rate)/seconds*bins;
    const index=Math.floor(at);
    if(index<0||index>=bins)continue;
    peak[index]=Math.max(peak[index],numberOrZero(p[2]));
    rms[index]=Math.max(rms[index],numberOrZero(r[2]));
  }
  return {peak,rms};
}
export async function waveform(rt:StudioRuntime,root:string,path:string,media:Media,signal:AbortSignal,sid:string){
  const file=await rt.file(root,path),duration=Number(media.video?.duration??media.duration),rate=16000;
  if(!media.video||!(duration>0)||duration>86400)throw Error('需要有效的视频时间轴');
  if(!media.audio)return {peak:[],rms:[],sampleRate:0};
  const bins=Math.max(128,Math.min(4096,Math.ceil(duration*64)));
  const group=Math.max(1,Math.floor(rate*duration/bins));
  const offset=Number(media.audio.start_time??0)-Number(media.video.start_time??0);
  const filter='aresample='+rate+',aformat=channel_layouts=mono,asetnsamples=n='+group+':p=0,'+
    'astats=metadata=1:reset=1:measure_perchannel=none:measure_overall=Peak_level+RMS_level,ametadata=mode=print:file=-';
  const result=await rt.run('ffmpeg',['-hide_banner','-nostdin','-loglevel','error','-threads','2',
    '-protocol_whitelist','file,pipe','-i',file,'-t',String(Math.max(.1,duration-offset)),'-map','0:a:0','-vn','-af',filter,
    '-f','null','-'],{sid,cwd:root,signal,timeoutMs:240000,maxBytes:3*1024*1024});
  return {...unpackEnvelope(result.stdout.toString(),bins,rate,group,duration,offset),sampleRate:rate};
}
export async function decodeTimeline(rt:StudioRuntime,root:string,path:string,signal:AbortSignal,sid:string){
  const file=await rt.file(root,path),m=await probe(rt,root,path,signal),video=m.video;
  if(!video||!Number.isFinite(m.fps)||m.fps<=0||m.fps>240||m.frames<1)throw Error('需要 1–240 fps 视频');
  const base=Number(video.start_time??0),duration=Number(video.duration??m.duration);
  const fixed=Number(video.nb_frames)>0&&m.fps>0&&video.r_frame_rate===video.avg_frame_rate&&
     Math.abs(Number(video.nb_frames)-duration*m.fps)<.06;
  if(fixed)return {m,duration,frames:m.frames,pts:undefined};
  // Decode the timestamps when the container has no exact count or appears variable-rate.
  const r=await rt.run('ffprobe',['-v','error','-protocol_whitelist','file,pipe','-select_streams','v:0',
    '-show_entries','frame=best_effort_timestamp_time','-of','compact=p=0:nk=0',file],
    {sid,cwd:root,signal,timeoutMs:300000,maxBytes:40*1024*1024});
  const ts=Array.from(r.stdout.toString().matchAll(/best_effort_timestamp_time=(-?\d+(?:\.\d+)?)/g),x=>Number(x[1]));
  if(!ts.length||ts.some((x,i)=>i>0&&x<=ts[i-1]))throw Error('无法建立精确帧序，请先在工坊转换时间轴');
  const zero=ts[0]??base,pts=ts.map(x=>x-zero);
  pts.push(Math.max(duration,pts.at(-1)!+1/m.fps));
  return {m,duration:pts.at(-1)!,frames:ts.length,pts};
}
