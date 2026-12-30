import type {Media} from './probe.js';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
export const colorArgs=['-color_primaries','bt709','-color_trc','bt709','-colorspace','bt709','-color_range','tv','-pix_fmt','yuv420p'];
export function mobile(m:Media){
  const v=m.video,a=m.audio;
  return {codec:v?.codec_name==='h264'&&v.pix_fmt==='yuv420p'&&(!a||a.codec_name==='aac'&&Number(a.sample_rate)===48000),
    bt709:v?.color_space==='bt709'&&v.color_transfer==='bt709'&&v.color_primaries==='bt709',
    sync:a?m.avDelta!==undefined&&m.fps>0&&m.avDelta<=1/m.fps+.0001:null};
}
export async function encoder(rt:StudioRuntime,cwd:string,signal?:AbortSignal) {
  const out=await rt.run('ffmpeg',['-hide_banner','-encoders'],{cwd,signal});
  const all=out.stdout.toString();
  if(all.includes('libx264 '))return ['-c:v','libx264','-preset','veryfast','-crf','19','-profile:v','high'];
  if(all.includes('libopenh264 '))return ['-c:v','libopenh264','-profile:v','high','-b:v','8000k'];
  throw Error('离线 H.264 编码器不可用');
}
export function loudness(log:string){
  const found=log.match(/\{\s*"input_i"\s*:[^{}]*\}/g)?.at(-1);
  if(!found)return null;
  const v=JSON.parse(found);
  const values=[v.input_i,v.input_tp,v.input_lra,v.input_thresh,v.target_offset].map(Number);
  if(!values.every(Number.isFinite))return null;
  const [lufs,truePeak,lra,threshold,offset]=values;
  return {lufs,truePeak,lra,threshold,offset};
}
export const norm='loudnorm=I=-14:TP=-1.5:LRA=9';
export function normalize(measured:ReturnType<typeof loudness>){
  if(!measured)return norm;
  const v=measured;
  return norm+`:measured_I=${v.lufs}:measured_TP=${v.truePeak}:measured_LRA=${v.lra}:measured_thresh=${v.threshold}:offset=${v.offset}:linear=true`;
}
