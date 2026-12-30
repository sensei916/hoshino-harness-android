import type {StudioRuntime} from '../hoshino-unified/studio.js';
export type Stream={codec_name:string;codec_type:string;width:number;height:number;avg_frame_rate:string;
  r_frame_rate:string;duration?:string;nb_frames?:string;sample_rate?:string;profile?:string;pix_fmt?:string;
  color_primaries?:string;color_space?:string;color_transfer?:string;start_time?:string;level?:number};
export type Media={video?:Stream;audio?:Stream;duration:number;fps:number;frames:number;format:string;avDelta?:number};
const ratio=(s?:string)=>{const [n,d]=String(s).split('/').map(Number);return n&&d?n/d:0;};
export async function probe(rt:StudioRuntime,root:string,path:string,signal?:AbortSignal):Promise<Media>{
  const file=await rt.file(root,path);
  if(!/\.(mp4|mov|mkv|avi|webm|m4a|wav|ogg|flac|mp3|m4v|aac|opus|ts)$/i.test(file))throw Error('仅支持本地音视频文件');
  const r=await rt.run('ffprobe',['-v','error','-protocol_whitelist','file,pipe','-show_entries',
    'format=duration,format_name:stream=codec_type,codec_name,duration,avg_frame_rate,r_frame_rate,width,height,nb_frames,sample_rate,profile,pix_fmt,color_primaries,color_space,color_transfer,start_time,level',
    '-of','json',file],{cwd:root,signal,timeoutMs:30000});
  const data=JSON.parse(r.stdout.toString()),streams:Stream[]=data.streams??[];
  const video=streams.find(x=>x.codec_type==='video'),audio=streams.find(x=>x.codec_type==='audio');
  const duration=Number(data.format?.duration??video?.duration??audio?.duration);
  const fps=ratio(video?.avg_frame_rate)||ratio(video?.r_frame_rate);
  if(!(video||audio)||!Number.isFinite(duration)||duration<=0)throw Error('无法确认媒体时长');
  const avDelta=video?.duration&&audio?.duration?Math.max(Math.abs(Number(video.start_time??0)-Number(audio.start_time??0)),
    Math.abs(Number(video.duration)-Number(audio.duration))):undefined;
  return {video,audio,duration,fps,frames:Number(video?.nb_frames)||Math.round(fps*duration),format:data.format?.format_name,avDelta};
}
