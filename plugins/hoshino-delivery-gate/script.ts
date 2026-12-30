import {createHash} from 'node:crypto';
import {mkdtemp,copyFile,readdir,rm,lstat} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import type {StudioRuntime} from '../hoshino-unified/studio.js';

const hash=(s:Buffer)=>createHash('sha256').update(s).digest('hex');
export async function scriptCheck(rt:StudioRuntime,root:string,entry:string,signal:AbortSignal,sid:string,inputs:string[]=[]){
  if(!/\.(?:m?js|cjs|py|sh)$/i.test(entry))throw Error('仅支持独立 Node、Python 或 POSIX 脚本');
  if(!Array.isArray(inputs)||inputs.length>32)throw Error('最多 32 个输入文件');
  const cwd=await mkdtemp(join(tmpdir(),'hoshino-script-'));
  try{
    const files=[entry,...inputs];
    let bytes=0;
    for(const file of new Set(files)){
      const source=await rt.file(root,file);
      bytes+=(await lstat(source)).size;
      if(bytes>48*1024*1024)throw Error('独立脚本输入过大');
      await copyFile(source,await rt.file(cwd,file,'output'));
    }
    const path=await rt.file(cwd,entry);
    const sha256=await rt.hash(path);
    const python=entry.endsWith('.py'),shell=entry.endsWith('.sh');
    const job={cwd,sid,signal,timeoutMs:30000,maxBytes:1024*1024};
    const exe=python?'python3':shell?'sh':process.execPath;
    const parse=python?['-I','-B','-c','import ast,sys; ast.parse(open(sys.argv[1],encoding="utf8").read())',path]:shell?['-n',path]:['--check',path];
    await rt.run(exe,parse,job);
    const run=async()=>{
      const out=await rt.run(exe,python?['-I','-B',path]:[path],job);
      const records=[];
      const items=await readdir(cwd,{recursive:true});
      if(items.length>1000)throw Error('独立脚本输出过多');
      for(const name of items.sort()){
        const st=await lstat(join(cwd,name));
        if(st.isDirectory())continue;
        if(!st.isFile()||st.size>64*1024*1024)throw Error('输出不是普通文件或超过 64 MiB');
        records.push([name,await rt.hash(await rt.file(cwd,name))]);
      }
      return {stdout:hash(out.stdout),stderr:hash(out.stderr),files:hash(Buffer.from(JSON.stringify(records)))};
    };
    const first=await run(),second=await run();
    const idempotent=JSON.stringify(first)===JSON.stringify(second)&&sha256===await rt.hash(path);
    return {sha256,first,second,idempotent,inputs:files.length};
  }finally{await rm(cwd,{recursive:true,force:true});}
}
