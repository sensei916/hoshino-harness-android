import {createHash,randomUUID} from 'node:crypto';
import {open,writeFile,readdir,lstat,realpath,rm,rename} from 'node:fs/promises';
import {join,relative} from 'node:path';
import {constants} from 'node:fs';
import {zipSync,unzipSync} from 'fflate';
import type {Context} from '../../node-host/src/platform.js';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import type {} from '../hoshino-delivery-gate/index.js';
import type {} from '../hoshino-token-diet/index.js';

const ignore=/^(?:\.git|\.gradle|\.idea|\.cache|\.ssh|\.config|\.npm|\.aws|\.venv|\.codex|\.hoshino|\.gnupg|\.netrc|\.npmrc|\.env(?:\..*)?|hoshino-isolated|node_modules|__pycache__|target|dist|build|handoffs|(?:service-account|credentials?|secrets?|auth|cookies?|tokens?|id_rsa)(?:\..*)?|local\.properties|.*\.(?:pem|p12|pfx|key|keystore|jks|sqlite.*|db|log|bak|zip|apk|tar|gzip|gz|tgz|xz|so|pyc|class))$/i;
const material=/-----BEGIN [A-Z ]*PRIVATE KEY|(?:sk-|gh[pousr]_|github_pat_|AIza|xox[baprs]-)[\w./+=-]{10,}|\beyJ[\w-]{5,}\.[\w-]+\.[\w-]+|(?:authorization|[a-z_-]*(?:api[_-]?key|client[_-]?secret|access[_-]?token|password|passwd|private[_-]?key))["']?\s*[:=]\s*["']?(?:Bearer\s+)?[A-Za-z0-9+_./=-]{6,}/i;
const sha=(s:Uint8Array|string)=>createHash('sha256').update(s).digest('hex');
const data=(s:string)=>Buffer.from(s,'utf8');
type Input={goal:string;next?:string;verification?:any;completed?:string[];out?:string};
export async function capsule(rt:StudioRuntime,root:string,a:Input,redact:(s:string)=>string,signal?:AbortSignal){
  const name=a.out??'handoffs/'+randomUUID()+'.zip';
  if(!/^handoffs\/[\w.\u4e00-\u9fff-]+\.zip$/u.test(name))throw Error('请在 handoffs 下另存 ZIP');
  const clean=(s:unknown)=>redact(String(s??'')).replaceAll(root,'<project>').replace(/[\x00-\x1f]/g,' ').slice(0,1200);
  if(!clean(a.goal).trim())throw Error('请说明接手目标');
  const out=await rt.file(root,name,'output');
  const files:Record<string,Uint8Array>=Object.create(null);
  let skipped=0,bytes=0,count=0;
  const walk=async(dir:string)=>{
    for(const entry of (await readdir(dir,{withFileTypes:true})).sort((a,b)=>a.name.localeCompare(b.name))){
      signal?.throwIfAborted();
      const path=join(dir,entry.name),rel=relative(root,path);
      if(ignore.test(entry.name)||/[\x00-\x1f\\:]/.test(entry.name)||entry.isSymbolicLink()||material.test(rel)){skipped++;continue;}
      if(entry.isDirectory()){
        if(await realpath(path)!==path)throw Error('目录发生变化');
        await walk(path);continue;
      }
      if(!entry.isFile()){skipped++;continue;}
      const meta=await lstat(path);
      if(meta.nlink!==1||meta.size>8*1024*1024){skipped++;continue;}
      if(bytes+meta.size>80*1024*1024||count>18000)throw Error('请缩小项目范围，避免在手机上耗尽内存');
      const stream=await open(path,constants.O_RDONLY|constants.O_NOFOLLOW);
      try{
        const raw=await stream.readFile(),after=await stream.stat();
        if(meta.ino!==after.ino||meta.mtimeMs!==after.mtimeMs||raw.length!==meta.size)throw Error('源文件在封装期间变化');
        const binary=raw.subarray(0,8192).includes(0);
        if(binary||material.test(raw.toString('utf8'))){skipped++;continue;}
        files[rel]=raw;bytes+=raw.length;count++;
      }finally{await stream.close();}
    }
  };
  await walk(root);
  const version=a.verification??{};
  const proofs=Object.fromEntries(Object.entries(version.proof??{}).map(([k,v]:[string,any])=>
    [k,{ok:v.ok===true,detail:clean(v.detail),at:v.at,sha256:v.sha256}]));
  const state=version.status?.state??'UNVERIFIED';
  const verification={
    format:'hoshino.capsule.v2',at:new Date().toISOString(),state,revision:version.revision,turn:version.turn,
    proof:proofs,issues:(version.status?.issues??[]).map(clean),source:{files:count,bytes,omitted:skipped},
  };
  const completed=(a.completed??[]).filter(v=>/^[a-f0-9]{64}$/.test(v)).slice(-30);
  const handoff=['# 接手说明','','## 当前目标',clean(a.goal),'','## 下一步',clean(a.next)||'先复核验证报告，再接续未完成的任务。',
    '','## 文件范围',`源码包有 ${count} 个文本文件。按隐私、构建与大小规则跳过 ${skipped} 项，二进制资产请单独传递。`,
    '','## 已执行的操作','以下为操作指纹，不要重复执行已完成的副作用。',...completed.map(h=>'- '+h)].join('\n');
  if(handoff.split('\n').length>60)throw Error('接手说明超出行数');
  const status=['# 当前状态','',`验收结果 ${state}`,'',...verification.issues.slice(0,48).map((s:string)=>'- '+s)].join('\n');
  const entries:Record<string,Uint8Array>={
    'HANDOFF.md':data(handoff+'\n'),'STATUS.md':data(status+'\n'),
    'VERIFICATION.json':data(JSON.stringify(verification,null,2)+'\n'),'source.zip':zipSync(files,{level:6}),
  };
  entries['SHA256SUMS.txt']=data(Object.entries(entries).map(([f,v])=>sha(v)+'  '+f).join('\n')+'\n');
  const bytesOut=zipSync(entries,{level:0}),restored=unzipSync(bytesOut);
  for(const [f,b] of Object.entries(entries))if(sha(restored[f])!==sha(b))throw Error('接手包内部校验失败');
  const tmp=out+'.'+randomUUID();
  try{
    await writeFile(tmp,bytesOut,{mode:0o600,flag:'wx'});signal?.throwIfAborted();await rename(tmp,out);
  }finally{await rm(tmp,{force:true});}
  return {path:name,files:count,skipped,bytes:bytesOut.length,sha256:sha(bytesOut),state};
}
export function installCapsule(ctx:Context){
  const rt=ctx.studioRuntime;
  const create=async(sid:string,root:string,args:{goal:string;next?:string;out?:string},signal?:AbortSignal)=>{
    const gate=ctx.get('hoshinoDeliveryGate');
    const verification=gate?.latest(sid);
    const diet=ctx.get('hoshinoDiet');
    if(!diet)throw Error('内容脱敏器未就绪');
    const completed=ctx.get('hoshinoUnified')?.ledger.fingerprints(sid);
    return capsule(rt,root,{...args,verification,completed},diet.redact,signal);
  };
  ctx.provide('hoshinoCapsule',create);
  rt.register(ctx,{name:'handoff_capsule',description:'Package project text sources and current host evidence. Excludes secrets, local-only files, binaries and builds. Read the returned omissions count.',
    parameters:{goal:{type:'string',required:true},next:{type:'string'},out:{type:'string'}},
    run:(a,e,root)=>create(e.agent.id,root,a,e.signal)});
}
declare module '@deepseek-ai/cordis'{
  interface Context{hoshinoCapsule:(sid:string,root:string,args:{goal:string;next?:string;out?:string},signal?:AbortSignal)=>ReturnType<typeof capsule>}
}
