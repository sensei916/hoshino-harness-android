import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {writeFile,rm,rename} from 'node:fs/promises';
import {randomUUID} from 'node:crypto';
import {join,dirname} from 'node:path';
import {sculta} from './sculta-runner.js';
import {pythonMesh} from './python-mesh.js';

export type MeshInput={path:string;shape?:'box'|'sphere'|'gyroscope'|'cylinder';code?:string;dimensions?:number[];bevel?:number;budget?:number;plate?:string};
export async function meshTask(rt:StudioRuntime,root:string,a:MeshInput,action:'build'|'qa'|'turntable',signal?:AbortSignal,sid?:string){
  if(!/\.glb$/i.test(a.path)||a.plate&&!/\.jpe?g$/i.test(a.plate))throw Error('需要 GLB 模型路径和 JPEG 预览路径');
  const budget=Number(a.budget??120000);
  if(!Number.isInteger(budget)||budget<=0||budget>1500000)throw Error('三角面预算无效');
  const target=await rt.file(root,a.path,action==='build'?'output':'read');
  const plateName=a.plate??(action==='turntable'?a.path.replace(/\.glb$/i,'-4view.jpg'):undefined);
  const plate=plateName?await rt.file(root,plateName,'output'):undefined;
  const path=action==='build'?join(dirname(target),randomUUID()+'.glb'):target;
  const image=plate?join(dirname(plate),randomUUID()+'.jpg'):undefined;
  try{
    if(action==='build'&&a.code)await writeFile(path,await sculta(a.code,signal),{flag:'wx',mode:0o600});
    const result=await pythonMesh(rt,root,{action:action==='build'&&!a.code?'build':'qa',path,budget,
      shape:a.shape,dimensions:a.dimensions,bevel:a.bevel,plate:image},signal,sid);
    signal?.throwIfAborted();
    const sha256=await rt.hash(path),plateSha=image?await rt.hash(image):undefined;
    if(action==='build')await rename(path,target);
    if(image)await rename(image,plate!);
    return {...result,path:a.path,sha256,preview:plateName,plateSha};
  }finally{
    if(path!==target)await rm(path,{force:true});
    if(image)await rm(image,{force:true});
  }
}
