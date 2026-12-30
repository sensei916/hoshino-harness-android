import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {fileURLToPath} from 'node:url';
import {meshTask} from './mesh-qa.js';
export async function blenderMesh(rt:StudioRuntime,root:string,path:string,out:string,frames=1,signal?:AbortSignal){
  const report=await meshTask(rt,root,{path},'qa',signal);
  if(!report.ok)throw Error('请先修复模型拓扑与比例');
  if(!Number.isInteger(frames)||frames<1||frames>720)throw Error('帧数必须在 1–720');
  const script=fileURLToPath(new URL('./blender.py',import.meta.url));
  const input=await rt.file(root,path),dir=await rt.file(root,out,'dir');
  const {elapsedMs}=await rt.run('blender',['--background','--factory-startup','--disable-autoexec','-t','4','--python-exit-code','1',
    '--python',script,'--',input,dir,String(frames)],{cwd:root,signal,timeoutMs:3600000,maxBytes:128*1024*1024});
  return {out,frames,elapsedMs,first:await rt.hash(await rt.file(root,out+'/0001.png'))};
}
