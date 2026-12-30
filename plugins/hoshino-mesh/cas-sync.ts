import {createHash,randomUUID} from 'node:crypto';
import {mkdir,lstat,open,readFile,rename,unlink,writeFile,link} from 'node:fs/promises';
import {join} from 'node:path';
import type {Link} from './transport.js';
export type Manifest={sha256:string;blocks:string[];size:number};
export const blockSize=1024*1024;
const digest=(b:Buffer)=>createHash('sha256').update(b).digest('hex');
const valid=(s:unknown):s is string=>typeof s==='string'&&/^[a-f0-9]{64}$/.test(s);
export function check(m:Manifest){
  if(!m||!Number.isSafeInteger(m.size)||m.size<1||m.size>2048*blockSize||!valid(m.sha256)||
    !Array.isArray(m.blocks)||m.blocks.length!==Math.ceil(m.size/blockSize)||!m.blocks.every(valid))throw Error('文件清单无效');
  return m;
}
async function range(path:string,offset:number,n:number){
  const file=await open(path,'r');
  try{
    const buf=Buffer.alloc(n);
    let i=0;
    while(i<n){
      const {bytesRead}=await file.read(buf,i,n-i,offset+i);
      if(!bytesRead)throw Error('文件在同步期间发生变化');
      i+=bytesRead;
    }
    return buf;
  }finally{await file.close();}
}
export async function indexFile(path:string,store?:Cas){
  const info=await lstat(path);
  if(!info.isFile()||info.nlink!==1||info.size<1||info.size>2048*blockSize)throw Error('单文件需为 1 字节至 2 GiB 的普通文件');
  const blocks:string[]=[],total=createHash('sha256');
  for(let i=0;i<info.size;i+=blockSize){
    const b=await range(path,i,Math.min(blockSize,info.size-i)),id=digest(b);
    total.update(b);blocks.push(id);
    if(store)await store.put(id,b);
  }
  return {blocks,sha256:total.digest('hex'),size:info.size};
}
export class Cas{
  constructor(readonly dir:string){}
  private path(id:string){if(!valid(id))throw Error('块标识无效');return join(this.dir,id);}
  async put(id:string,b:Buffer){
    if(b.length<1||b.length>blockSize||digest(b)!==id)throw Error('分块校验失败');
    await mkdir(this.dir,{recursive:true,mode:0o700});
    const path=this.path(id),tmp=path+'.'+randomUUID();
    try{await writeFile(tmp,b,{mode:0o600,flag:'wx'});await rename(tmp,path);}
    finally{await unlink(tmp).catch(()=>{});}
  }
  async get(id:string){
    const b=await readFile(this.path(id));
    if(digest(b)!==id)throw Error('缓存校验失败');
    return b;
  }
  async missing(m:Manifest){
    const need:string[]=[];
    for(const id of new Set(check(m).blocks)){
      try{await this.get(id);}catch{need.push(id);}
    }
    return need;
  }
  async materialize(m:Manifest,path:string,excl=false){
    check(m);
    const part=path+'.'+randomUUID()+'.part',h=createHash('sha256');
    const f=await open(part,'wx',0o600);
    try{
      let size=0;
      for(const id of m.blocks){
        const b=await this.get(id);
        if((size+=b.length)>m.size)throw Error('文件长度不符');
        h.update(b);await f.writeFile(b);
      }
      if(size!==m.size||h.digest('hex')!==m.sha256)throw Error('合并文件校验失败');
      await f.sync();await f.close();
      if(excl)await link(part,path);else await rename(part,path);
    }finally{await f.close();await unlink(part).catch(()=>{});}
  }
}
export async function pushFile(link:Link,path:string){
  const m=await indexFile(path);
  const need:string[]=await link.ask({op:'need',m});let sent=0;
  if(!Array.isArray(need)||new Set(need).size!==need.length||need.length>m.blocks.length)throw Error('增量清单无效');
  for(const id of need){
    const j=m.blocks.indexOf(id);if(j<0)throw Error('拒绝读取清单外的内容');
    const offset=j*blockSize,b=await range(path,offset,Math.min(blockSize,m.size-offset));
    if(digest(b)!==id)throw Error('工作区文件已变更，请重试');
    await link.ask({op:'put',id,data:b.toString('base64')});sent+=b.length;
  }
  return {m,sent};
}
export async function pullFile(link:Link,cas:Cas,m:Manifest,path:string){
  let received=0;
  for(const id of await cas.missing(check(m))){
    const b=Buffer.from(await link.ask({op:'get',id}),'base64');
    await cas.put(id,b);received+=b.length;
  }
  await cas.materialize(m,path,true);
  return received;
}
