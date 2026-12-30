import {writeFile} from 'node:fs/promises';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
// Original procedural rhythm. No samples, song transcriptions or external audio.
export function foley(seconds:number,seed=17){
  if(!Number.isFinite(seconds)||seconds<.25||seconds>240)throw Error('时长需在 0.25–240 秒');
  const sr=48000,n=Math.round(seconds*sr),b=Buffer.alloc(44+n*2);
  b.write('RIFF',0);b.writeUInt32LE(36+n*2,4);b.write('WAVEfmt ',8);
  b.writeUInt32LE(16,16);b.writeUInt16LE(1,20);b.writeUInt16LE(1,22);b.writeUInt32LE(sr,24);
  b.writeUInt32LE(sr*2,28);b.writeUInt16LE(2,32);b.writeUInt16LE(16,34);b.write('data',36);b.writeUInt32LE(n*2,40);
  const phase=Math.PI*2;let rng=seed|0,last=0;
  for(let i=0;i<n;i++){
    const t=i/sr,k=t%.5,hat=t%.25,low=t%2;
    rng=(Math.imul(rng,1664525)+1013904223)|0;
    const noise=rng/2147483648;
    const value=.43*Math.sin(phase*(48*k+1.3*(1-Math.exp(-36*k))))*Math.exp(-10*k)+
      .08*(noise-last)*Math.exp(-82*hat)+.13*Math.sin(phase*96*low)*Math.exp(-1.9*low)+
      .036*Math.sin(phase*288*t)*(.5+.5*Math.sin(phase*1.5*t));
    last=noise;
    b.writeInt16LE(Math.round(30000*value*Math.min(1,t*75,(seconds-t)*10)),44+2*i);
  }
  return b;
}
export async function synth(rt:StudioRuntime,cwd:string,out:string,duration:number,seed?:number){
  if(!/\.wav$/i.test(out))throw Error('请指定 WAV 文件');
  const p=await rt.file(cwd,out,'output');
  await writeFile(p,foley(duration,seed),{flag:'wx',mode:0o600});
  return {out,sha256:await rt.hash(p),sampleRate:48000,duration};
}
