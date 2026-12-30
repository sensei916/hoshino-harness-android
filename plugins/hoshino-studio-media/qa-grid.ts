import {createRequire} from 'node:module';
import {writeFile,rename,rm} from 'node:fs/promises';
import {randomUUID} from 'node:crypto';
import {probe} from './probe.js';
import {loudness,mobile,norm} from './bt709.js';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
const require=createRequire(import.meta.url);
export async function qaGrid(rt:StudioRuntime,root:string,path:string,out:string,signal?:AbortSignal,sid?:string){
  if(!/\.jpe?g$/i.test(out))throw Error('请用 JPEG 输出九宫格');
  const file=await rt.file(root,path),target=await rt.file(root,out,'output');
  const m=await probe(rt,root,path,signal),v=m.video;
  if(!v||!(m.fps>0)||m.frames<9)throw Error('需要至少 9 帧可解码画面');
  const w=Math.max(2,Math.round(422*v.width/Math.max(v.width,v.height)/2)*2);
  const h=Math.max(2,Math.round(422*v.height/Math.max(v.width,v.height)/2)*2);
  const options={cwd:root,signal,sid,timeoutMs:900000};
  const args=['-nostdin','-hide_banner','-nostats','-loglevel','info','-threads','2','-filter_threads','2',
    '-protocol_whitelist','file,pipe','-i',file];
  const duration=Number(v.duration??m.duration);
  const grid=await rt.run('ffmpeg',[...args,'-an','-vf',
    `fps=9/${duration},scale=${w}:${h},tile=3x3:padding=2:margin=2:color=0x172334`,'-frames:v','1','-c:v','png','-threads','1','-f','image2pipe','pipe:1'],options);
  const sharp=require('sharp');
  const source=sharp(grid.stdout);
  const {width,height}=await source.metadata();
  if(width!==w*3+8||height!==h*3+8)throw Error('抽帧失败');
  let jpg:Buffer=Buffer.alloc(0),quality=72,resizeWidth=width;
  while(true){
    jpg=await source.clone().resize({width:resizeWidth}).jpeg({quality,mozjpeg:true}).toBuffer();
    if(jpg.length<=120000)break;
    if(quality>56)quality-=4;
    else if(resizeWidth>240)resizeWidth=Math.floor(resizeWidth*.88);
    else throw Error('无法生成合规审片图');
  }
  const tmp=target+'.'+randomUUID();
  try{await writeFile(tmp,jpg,{mode:0o600,flag:'wx'});await rename(tmp,target);}finally{await rm(tmp,{force:true});}
  const analysis=await rt.run('ffmpeg',[...args,'-vf','blackdetect=d=0.01:pix_th=0.035:pic_th=0.985,freezedetect=n=-55dB:d=1',
    ...(m.audio?['-af','silencedetect=n=-50dB:d=1,'+norm+':print_format=json']:['-an']),'-f','null','-'],options);
  const log=analysis.stderr.toString();
  const times=(field:string)=>Array.from(log.matchAll(new RegExp(field+'[: ]+([.0-9-]+)','g')),m=>Number(m[1]));
  const black=times('black_start'),freeze=times('freeze_start'),silence=times('silence_start');
  const audio=loudness(log);
  const checks=mobile(m);
  const sound=m.audio?!!audio&&Math.abs(audio.lufs+14)<=.6&&audio.truePeak<=-1:null;
  const ok=checks.codec&&checks.bt709&&checks.sync!==false&&!black.length&&!freeze.length&&!silence.length&&sound!==false;
  return {ok,path,sha256:await rt.hash(file),out,jpegBytes:jpg.length,quality,frames:9,gridSha:await rt.hash(target),
    media:m,black,freeze,silence,audio,checks:{...checks,sound}};
}
