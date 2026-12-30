import {createRequire} from 'node:module';
import {createHash} from 'node:crypto';
import {constants} from 'node:fs';
import {opendir,open} from 'node:fs/promises';
import {join} from 'node:path';
import type {StudioRuntime} from '../hoshino-unified/studio.js';

const sharp=createRequire(import.meta.url)('sharp');
const ext=/\.(?:tsx?|jsx?|mjs|cjs|py|kt|kts|java|rs|go|cpp|[ch]|hpp|swift|dart|vue|svelte|sh|css|html|md|json|toml|ya?ml|xml|svg|sql|gradle)$/i;
const reserved=/^(?:\.|node_modules$|build$|dist$|target$|vendor$|hoshino-isolated$)|(?:secret|private|auth\.json|login|credential|password|env\.|keyring|keystore|\.min\.|service[-_]account|package-lock)/i;
const safe=(path:string)=>path.length<=420&&ext.test(path)&&path.split('/').every(x=>x&&x.length<=180&&!reserved.test(x)&&
  !/[\u0000-\u001f\u007f\\\u202a-\u202e\u2066-\u2069]/.test(x));
const budget=384*1024;

async function catalog(rt:StudioRuntime,root:string){
  const rows:{path:string;bytes:number;modified:number}[]=[];
  const queue=[''];
  let seen=0;
  while(queue.length>0&&seen<3000) {
    const parent=queue.shift()!;
    const dir=await opendir(join(root,parent)).catch(()=>null);
    if(!dir)continue;
    for await(const file of dir){
      if(++seen>3000)break;
      if(reserved.test(file.name))continue;
      const path=parent?parent+'/'+file.name:file.name;
      if(file.isDirectory()&&path.split('/').length<=5){queue.push(path);continue;}
      if(!file.isFile()||!safe(path))continue;
      try {
        const src=await rt.file(root,path);
        const handle=await open(src,constants.O_RDONLY|constants.O_NOFOLLOW|constants.O_NONBLOCK);
        try{
          const s=await handle.stat();
          if(s.isFile()&&s.nlink===1&&s.size<=budget)rows.push({path,bytes:s.size,modified:s.mtimeMs});
        }finally{await handle.close();}
      }catch{/* Raced with an editor or disappeared; next refresh will re-index. */}
    }
  }
  rows.sort((a,b)=>b.modified-a.modified||a.path.localeCompare(b.path));
  return {files:rows.slice(0,100),truncated:seen>=3000||rows.length>100};
}

async function staticSvg(text:string){
  // The preview never runs script, resolves a remote reference, or follows a local file URI.
  if(!/<svg(?:\s|>)/i.test(text)||/<!(?:DOCTYPE|ENTITY)|<\?xml-stylesheet|@import|<\s*(?:script|foreignObject|iframe|image|style|audio|video)\b|\bon[a-z]+\s*=|\b(?:src|href)\s*=\s*['"]?(?![#"'])|url\s*\(\s*['"]?(?![#"'])/i.test(text))
    return {previewNote:'仅预览静态、本地、无脚本的 SVG。交互图请在工坊运行检查。'};
  try {
    const encoded=await sharp(Buffer.from(text),{limitInputPixels:16*1024*1024,failOn:'warning'})
      .resize(1080,1080,{fit:'inside'}).webp({quality:88}).timeout({seconds:6}).toBuffer();
    if(encoded.length>800000)throw Error();
    return {webp:encoded.toString('base64')};
  } catch {return {previewNote:'SVG 超出预览限制或无法解析。'};}
}

export async function projectView(rt:StudioRuntime,root:string,q:Record<string,unknown>,redact:(s:string)=>string){
  if(q.action==='list')return catalog(rt,root);
  const path=String(q.path??'');
  if(q.action!=='read'||!safe(path))throw Error('请选择一个工作区源文件');
  const src=await rt.file(root,path);
  const handle=await open(src,constants.O_RDONLY|constants.O_NOFOLLOW|constants.O_NONBLOCK);
  const raw=Buffer.alloc(budget+1);
  let value:Buffer;
  try{
    const s=await handle.stat({bigint:true});
    if(!s.isFile()||s.nlink!==1n||s.size>BigInt(budget))throw Error('不能预览此文件');
    let n=0;
    while(n<raw.length){
      const {bytesRead}=await handle.read(raw,n,raw.length-n,n);
      if(!bytesRead)break;
      n+=bytesRead;
    }
    const end=await handle.stat({bigint:true});
    if(n!==Number(s.size)||s.ctimeNs!==end.ctimeNs||s.mtimeNs!==end.mtimeNs)throw Error('文件正在变化，请重新刷新');
    value=raw.subarray(0,n);
  }finally{await handle.close();}
  if(value.includes(0))throw Error('只支持 UTF-8 文本');
  const sha256=createHash('sha256').update(value).digest('hex');
  const line=typeof q.line==='number'&&Number.isSafeInteger(q.line)&&q.line>0?q.line:1;
  if(q.sha256===sha256)return {path,sha256,unchanged:true,line};
  const original=new TextDecoder('utf8',{fatal:true}).decode(value);
  const cleaned=redact(original.replace(/-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?(?:-----END [A-Z ]*PRIVATE KEY-----|$)/g,'[private]'))
    .replace(/[\u202a-\u202e\u2066-\u2069]/g,'�');
  const lines=cleaned.split(/\r?\n/);
  const start=Math.max(0,Math.min(line-1,lines.length-1));
  const body=lines.slice(start,start+160).map(v=>v.length<=540?v:v.slice(0,538)+' …');
  const preview=/\.svg$/i.test(path)&&start===0?await staticSvg(cleaned):{};
  return {path,sha256,line:start+1,lines:body,total:lines.length,masked:original!==cleaned,
    clipped:body.some((v,i)=>v!==lines[start+i]),...preview};
}
