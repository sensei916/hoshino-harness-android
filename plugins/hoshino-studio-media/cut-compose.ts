import {mkdtemp,rename,rm} from 'node:fs/promises';
import {dirname,join,relative} from 'node:path';
import {fileURLToPath} from 'node:url';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {probe} from './probe.js';
import {colorArgs,encoder,loudness,mobile,norm,normalize} from './bt709.js';
type Cut={start:number;end:number};
type Edit={path:string;out:string;segments?:Cut[];audio?:string;srt?:string;mute?:boolean;fps?:number};
const input=(file:string)=>['-threads','2','-protocol_whitelist','file,pipe','-i',file];
const head=['-hide_banner','-nostdin','-nostats','-loglevel','info','-filter_complex_threads','2'];
export async function compose(rt:StudioRuntime,root:string,a:Edit,signal?:AbortSignal,sid?:string,
    clock?:Cut&{sourceFrames:number;from:number;to:number;fps:number}){
  const file=await rt.file(root,a.path),out=await rt.file(root,a.out,'output');
  if(!/\.mp4$/i.test(out)||file===out)throw Error('请另存为本地 MP4');
  const m=await probe(rt,root,a.path,signal);
  const v=m.video;
  if(!v||m.fps<=0||m.fps>240||v.width*v.height>3840*2160)throw Error('输入需要 4K 内的可读视频');
  if(['smpte2084','arib-std-b67'].includes(v.color_transfer??''))throw Error('HDR 输入需要先在桌面完成色调映射');
  const fps=a.fps??m.fps;
  if(!Number.isFinite(fps)||fps<1||fps>120)throw Error('需要 1 到 120 的输出帧率');
  if(clock&&(!a.segments||a.segments.length!==1||a.segments[0].start!==clock.start||a.segments[0].end!==clock.end||
      clock.from<0||clock.to<=clock.from||!Number.isSafeInteger(clock.sourceFrames)||clock.fps!==fps))throw Error('时间轴与剪点不匹配');
  const ranges=a.segments??[{start:0,end:m.frames}];
  if(!Array.isArray(ranges)||!ranges.length||ranges.length>24||ranges.some(r=>!r||
    !Number.isSafeInteger(r.start)||!Number.isSafeInteger(r.end)||r.start<0||r.start>=r.end||r.end>(clock?.sourceFrames??m.frames)))
    throw Error('切片需要有效的起始帧与不含尾帧的结束位置');
  const duration=clock?clock.to-clock.from:ranges.reduce((s,r)=>s+(r.end-r.start),0)/m.fps;
  const frames=Math.max(1,Math.round(duration*fps)),length=frames/fps;
  const width=2*Math.floor(v.width/2),height=2*Math.floor(v.height/2);
  const audio=!!(a.audio||m.audio)&&!a.mute;
  const replace=audio&&a.audio?await rt.file(root,a.audio):null;
  if(replace&&(!a.audio||!(await probe(rt,root,a.audio,signal)).audio||out===replace))throw Error('配音轨无效');
  const cwd=await mkdtemp(join(dirname(out),'.m4-edit-'));
  try{
    const job={cwd,signal,sid,timeoutMs:900000};
    const args:string[]=[],filters:string[]=[],af:string[]=[],order:string[]=[];
    for(const [i,{start,end}] of ranges.entries()){
      args.push(...input(file));
      const rate=clock?.fps??m.fps,from=clock?.from??start/m.fps,to=clock?.to??end/m.fps;
      const delta=clock?Number(m.audio?.start_time??0)-Number(m.video?.start_time??0):0;
      const pad=delta>from?'adelay='+Math.round((delta-from)*48000)+'S:all=1,':'';
      filters.push(`[${i}:v:0]trim=start_frame=${start}:end_frame=${end},settb=expr=1/${rate},setpts=N[v${i}]`);
      order.push('[v'+i+']');
      if(audio&&!replace)af.push(`[${i}:a:0]atrim=start=${Math.max(0,from-delta)}:end=${Math.max(0,to-delta)},asetpts=PTS-STARTPTS,aresample=48000,${pad}apad,atrim=duration=${to-from}[a${i}]`);
    }
    let next=ranges.length;
    if(audio){
      if(replace){
        args.push(...input(replace));
        af.push(`[${next++}:a:0]aresample=48000,apad,atrim=duration=${length},asetpts=PTS-STARTPTS[mix]`);
      }else af.push(ranges.map((_,i)=>'[a'+i+']').join('')+`concat=n=${ranges.length}:v=0:a=1,apad,atrim=duration=${length}[mix]`);
      const measure=await rt.run('ffmpeg',[...head,...args,'-filter_complex',af.join(';')+';[mix]'+norm+':print_format=json[measure]',
        '-map','[measure]','-f','null','-'],job);
      const loud=loudness(measure.stderr.toString());
      af.push(`[mix]${normalize(loud)},aresample=48000,apad,atrim=duration=${length}[sound]`);
    }
    const sourceMatrix=['bt470bg','smpte170m'].includes(v.color_space??'')?'bt601':'bt709';
    filters.push(order.join('')+`concat=n=${ranges.length}:v=1:a=0,tpad=stop_mode=clone:stop_duration=0.15,fps=${fps},trim=end_frame=${frames},scale=${width}:${height}:in_color_matrix=${sourceMatrix}:out_color_matrix=bt709:out_range=tv,setsar=1,format=yuv420p[cut]`);
    let cues=0;
    if(a.srt){
      if(!/\.srt$/i.test(a.srt))throw Error('请使用 UTF-8 SRT');
      const path=await rt.file(root,a.srt);
      const result=await rt.run('python3',[fileURLToPath(new URL('./subtitle.py',import.meta.url))],
        {...job,stdin:JSON.stringify({path,width,height,duration:length,fps})});
      const info=JSON.parse(result.stdout.toString());
      if(!Number.isInteger(info.y))throw Error('字幕位置无效');
      cues=info.cues;
      args.push('-f','concat','-safe','0','-protocol_whitelist','file,pipe','-i','cues.ffconcat');
      filters.push(`[cut][${next}:v:0]overlay=x=0:y=${info.y}:eof_action=repeat[captioned]`);
    }
    filters.push((a.srt?'[captioned]':'[cut]')+`trim=end_frame=${frames},settb=expr=1/${fps},setpts=N,setparams=range=tv:color_primaries=bt709:color_trc=bt709:colorspace=bt709[final]`);
    const codec=await encoder(rt,cwd,signal);
    const result=await rt.run('ffmpeg',[...head,...args,'-filter_complex',[...filters,...af].join(';'),
      '-map','[final]',...(audio?['-map','[sound]','-c:a','aac','-b:a','192k','-ar','48000']:['-an']),
      ...codec,'-threads','2','-r',String(fps),'-fps_mode','cfr',...colorArgs,'-bsf:v','h264_metadata=colour_primaries=1:transfer_characteristics=1:matrix_coefficients=1:video_full_range_flag=0','-movflags','+faststart','render.mp4'],job);
    const made=join(cwd,'render.mp4'),info=await probe(rt,root,relative(root,made),signal);
    if(info.frames!==frames||!mobile(info).codec||!mobile(info).bt709||mobile(info).sync===false)
      throw Error('成片的帧数、色彩或音画同步未通过复检 '+JSON.stringify({frames,info,checks:mobile(info)}));
    signal?.throwIfAborted();
    await rename(made,out);
    return {out:a.out,sha256:await rt.hash(out),media:info,checks:mobile(info),cues,elapsedMs:result.elapsedMs,encoder:codec[1]};
  }finally{await rm(cwd,{recursive:true,force:true});}
}
