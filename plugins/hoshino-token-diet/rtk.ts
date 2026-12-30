import {createHash,randomUUID} from 'node:crypto';
import {createReadStream} from 'node:fs';
import {mkdir,open,rename,rm,stat} from 'node:fs/promises';
import {join} from 'node:path';
import {createInterface} from 'node:readline';
import {Readable} from 'node:stream';
import {stripVTControlCharacters} from 'node:util';

export const digest=(s:string|Buffer)=>createHash('sha256').update(s).digest('hex');
export const redact=(s:string)=>stripVTControlCharacters(s)
  .replace(/(?:authorization|proxy-authorization|cookie|set-cookie)\s*[:=]\s*[^\r\n]+/ig,'[private header]')
  .replace(/(https?:\/\/)[^/\s@]+@/ig,'$1[private]@')
  .replace(/((?:["']?[\w.-]*(?:token|password|passwd|secret|api[_-]?key|access[_-]?key|session[_-]?id|credential|private[_-]?key)["']?)\s*(?:[:=]|\s)\s*)(?:"[^"]*"|'[^']*'|[^\s,;&}]+)/ig,'$1[private]')
  .replace(/(?:Bearer\s+|sk-|gh[pousr]_|github_pat_|AIza|xox[baprs]-)[\w./+=-]{6,}/ig,'[private]')
  .replace(/\beyJ[\w-]{5,}\.[\w-]+\.[\w-]+/g,'[private]');
const failed=/\b(?:error|fail(?:ed|ure)?|fatal|panic|exception|assertionerror|traceback|unexpected|caused by|timeout|unresolved reference)\b|^e: |错误|失败|异常/iu;
const ok=/\b(?:BUILD SUCCESSFUL|tests? passed|PASS|ok|completed|done|finished|success|passed|tests?:|duration_ms|frame=)\b|成功|通过/iu;
const cap=(s:string)=>s.length>520?s.slice(0,396)+'…'+s.slice(-112):s;
export type Brief={text:string;uri:string;lines:number;bytes:number;exitCode:number};
export async function compress(dir:string,source:Readable,exitCode=0,signal?:AbortSignal):Promise<Brief>{
  await mkdir(dir,{recursive:true,mode:0o700});
  const tmp=join(dir,'.'+randomUUID()),file=await open(tmp,'wx',0o600);
  const stream=createInterface({input:source,crlfDelay:Infinity});
  let pending='',bytes=0,lines=0,tail='',pem=false,trace=0;
  const first:string[]=[],errors:string[]=[],last:string[]=[],success:string[]=[];
  const sha=createHash('sha256');
  try{
    for await(const raw of stream){
      signal?.throwIfAborted();
      if(/-----BEGIN [A-Z ]*PRIVATE KEY-----/.test(raw))pem=true;
      const line=pem?'[private]':redact(raw);
      if(/-----END [A-Z ]*PRIVATE KEY-----/.test(raw))pem=false;
      const s=line+'\n';
      const start=bytes;
      bytes+=Buffer.byteLength(s);lines++;
      if(bytes>256*1024*1024)throw Error('单次输出超过 256 MiB');
      sha.update(s);pending+=s;
      if(pending.length>=32768){await file.writeFile(pending);pending='';}
      if(!line.trim())continue;
      tail=cap(line.trim());
      const hint=`${lines}@${start} ${tail}`;
      if(first.length<3)first.push(hint);
      if(failed.test(line)&&!/\b(?:0 (?:errors?|failures?)|(?:error|fail)(?:s)?:?\s+0)\b/i.test(line))trace=3;
      if(trace>0&&errors.length<24){errors.push(hint);trace--;}
      if(ok.test(line)){success.push(tail);if(success.length>2)success.shift();}
      last.push(hint);if(last.length>21)last.shift();
    }
    if(pending)await file.writeFile(pending);
    await file.sync();await file.close();
    const hash=sha.digest('hex'),uri='artifact://log/'+hash;
    await rename(tmp,join(dir,hash));
    const detail=exitCode===0?[...new Set([...success,tail].filter(Boolean))].slice(-2):
      [...new Set([...errors,...first,...last])].slice(0,24);
    return {text:[`exit=${exitCode} · ${lines} lines · ${uri}`,...detail].join('\n'),uri,lines,bytes,exitCode};
  }finally{stream.close();await file.close();await rm(tmp,{force:true});}
}
export const brief=(dir:string,text:string,code=0,signal?:AbortSignal)=>compress(dir,Readable.from([text]),code,signal);
export async function recall(dir:string,uri:string,offset=0,size=8192){
  const hash=/^artifact:\/\/log\/([0-9a-f]{64})$/.exec(uri)?.[1];
  if(!hash||!Number.isSafeInteger(offset)||offset<0||!Number.isSafeInteger(size)||size<1)throw Error('无效的日志标识或偏移');
  const path=join(dir,hash),total=(await stat(path)).size;
  const check=createHash('sha256');
  for await(const block of createReadStream(path))check.update(block);
  if(check.digest('hex')!==hash)throw Error('日志摘要校验未通过');
  const file=await open(path,'r');
  try{
    const b=Buffer.alloc(Math.min(size,65536));
    const {bytesRead}=await file.read(b,0,b.length,offset);
    const decoder=new TextDecoder();
    let text=decoder.decode(b.subarray(0,bytesRead),{stream:offset+bytesRead<total});
    const next=offset+Buffer.byteLength(text);
    if(!text&&bytesRead)text=b.subarray(0,bytesRead).toString();
    return {text,offset,next:next>offset&&next<total?next:null,total};
  }finally{await file.close();}
}
