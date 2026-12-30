import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {fileURLToPath} from 'node:url';
export async function pythonMesh(rt:StudioRuntime,root:string,q:Record<string,unknown>,signal?:AbortSignal,sid?:string){
  const script=fileURLToPath(new URL('./mesh.py',import.meta.url));
  const {stdout,elapsedMs}=await rt.run('python3',['-B','-P',script],{cwd:root,signal,sid,stdin:JSON.stringify(q),timeoutMs:180000});
  return {...JSON.parse(stdout.toString()),elapsedMs:Math.round(elapsedMs)};
}
