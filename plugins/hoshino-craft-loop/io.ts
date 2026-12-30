import {createHash,randomUUID} from 'node:crypto';
import {createRequire} from 'node:module';
import {writeFile,rename,rm,readFile,stat} from 'node:fs/promises';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import type {Evidence,View} from './types.js';
const sharp=createRequire(import.meta.url)('sharp');
export const hash=(data:Buffer|string)=>createHash('sha256').update(data).digest('hex');
export async function source(rt:StudioRuntime,root:string,path:string,cap=2*1024*1024){
  const src=await rt.file(root,path);
  if((await stat(src)).size>cap)throw Error('请先拆小需要渲染的文件');
  const buf=await readFile(src);
  if(buf.length>cap||buf.includes(0))throw Error('请提供 UTF-8 源文件');
  return new TextDecoder('utf8',{fatal:true}).decode(buf);
}
export async function store(rt:StudioRuntime,root:string,path:string,bytes:Buffer):Promise<Evidence>{
  if(!bytes.length||bytes.length>4*1024*1024)throw Error('质检输出超过 4 MiB 或为空');
  const target=await rt.file(root,path,'output'),temp=target+'.'+randomUUID();
  try{
    await writeFile(temp,bytes,{flag:'wx',mode:0o600});await rename(temp,target);
    const sha256=hash(bytes);
    if(await rt.hash(target)!==sha256)throw Error('检查文件在保存时被修改');
    return {path,sha256,bytes:bytes.length};
  }finally{await rm(temp,{force:true});}
}
export async function readEvidence(rt:StudioRuntime,root:string,e:Evidence){
  const path=await rt.file(root,e.path);
  if((await stat(path)).size!==e.bytes||e.bytes>4*1024*1024)throw Error('检查文件大小已变更');
  const buf=await readFile(path);
  if(hash(buf)!==e.sha256)throw Error('检查文件不匹配');
  return buf;
}
export async function sheet(rt:StudioRuntime,root:string,out:string,views:View[]){
  const rows=Math.max(...views.map(v=>v.frames.length+(v.after?1:0)));
  if(!rows||rows>4||views.length!==3)throw Error('预览帧数不足');
  const dims=rows===1?[330,456,470]:[220,466,570],height=rows===1?708:Math.floor(1264/rows);
  const bg='#101828',images=[];
  for(let j=0;j<views.length;j++){
    const v=views[j],left=6+dims.slice(0,j).reduce((sum,w)=>sum+w+6,0);
    const items:Evidence[]=[...v.frames,...(v.after?[v.after]:[])];
    for(const [row,e] of items.entries()){
      const input=await sharp(await readEvidence(rt,root,e)).resize(dims[j],height-6,{fit:'contain',background:bg}).png().toBuffer();
      images.push({input,left,top:6+row*height});
    }
  }
  const image=await sharp({create:{width:1280,height:height*rows+6,channels:3,background:bg}})
    .composite(images).jpeg({quality:72}).toBuffer();
  return store(rt,root,out+'/sheet.jpg',image);
}
export async function compact(rt:StudioRuntime,root:string,path:string,cap=48*1024*1024){
  const f=await rt.file(root,path);
  if((await stat(f)).size>cap)throw Error('预览图片过大');
  return sharp(f,{limitInputPixels:33_554_432}).rotate().resize(1280,1280,{fit:'inside',withoutEnlargement:true})
    .flatten({background:'#fff'}).jpeg({quality:72}).toBuffer() as Promise<Buffer>;
}
