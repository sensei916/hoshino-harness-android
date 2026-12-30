import {spawn} from 'node:child_process';
import {lstat,mkdtemp,readFile,realpath,writeFile,rename,rm,mkdir,unlink,chmod} from 'node:fs/promises';
import {isAbsolute,dirname,join,resolve} from 'node:path';
import {createHash,randomUUID} from 'node:crypto';
import {Cas,check,indexFile,pullFile,type Manifest} from './cas-sync.js';
import type {Link} from './transport.js';
import {execute} from './jobs.js';

export type Core='dsh'|'codex';
export type Policy={project:string;paths:string[];models?:string[];drivers:Partial<Record<Core,readonly string[]>>};
export type WriterRequest={base:string;owned:string[];contracts:string[];goal:string;core:Core;model?:string;operation:string};
export type Change={path:string;remove?:boolean;empty?:boolean;file?:Manifest;executable?:boolean};
export type Patch={base:string;changes:Change[];fingerprint:string;elapsedMs:number;core:Core;model?:string};
const hash=(text:string)=>createHash('sha256').update(text).digest('hex');
const known=(s:unknown):s is string=>typeof s==='string'&&/^[a-f0-9]{40}(?:[a-f0-9]{24})?$/.test(s);
function pathOf(p:string){
  if(!p||typeof p!=='string'||p.length>480||/[\x00-\x1f\\:*?[\]]/.test(p)||p.startsWith('-')||p.split('/').some(x=>
    !x||x==='.'||x==='..'||/^(?:\.git|\.env(?:\..*)?|\.aws|\.ssh|\.gnupg|\.netrc|\.npmrc|private|secrets?|credentials(?:\.json)?|node_modules|hoshino-isolated|local\.properties|.*\.(?:pem|key|p12|jks|keystore|pfx))$/i.test(x)))throw Error('PATH');
  return p;
}
export function covered(p:string,paths:readonly string[]){
  pathOf(p);return paths.some(d=>p===pathOf(d)||p.startsWith(d+'/'));
}
const matches=(q:WriterRequest,p:string)=>covered(p,q.owned)&&!covered(p,q.contracts);
const secrets=/(?:\b(?:bearer\s+[a-z0-9._~\/-]{5,}|(?:sk|ghp)[-_][\w-]{12,})|-----BEGIN [\w ]*PRIVATE KEY|:\/\/[^/\s@]+:[^/\s@]+@|(?:token|api[_-]?key|secret|password|cookie|authorization)\s*[=:]\s*['"]?[a-z0-9\/+._~-]{10,})/i;
export function request(q:WriterRequest){
  if(!q||!known(q.base)||!['codex','dsh'].includes(q.core)||!Array.isArray(q.owned)||!q.owned.length||q.owned.length>32||
    !Array.isArray(q.contracts)||q.contracts.length>32||typeof q.goal!=='string'||!q.goal.trim()||q.goal.length>12000||
    secrets.test(q.goal)||!/^[a-zA-Z0-9._-]{12,100}$/.test(q.operation)||q.model!==undefined&&
      (typeof q.model!=='string'||!/^[a-zA-Z0-9_][a-zA-Z0-9_./:@-]{0,99}$/.test(q.model)))throw Error('TASK');
  for(const p of [...q.owned,...q.contracts])pathOf(p);
  return q;
}
async function drive(cmd:readonly string[],cwd:string,q:WriterRequest,signal:AbortSignal){
  if(!cmd.length||cmd.some(k=>typeof k!=='string'||!k||k.length>1000))throw Error('DRIVER');
  const args=cmd.slice(1).map(x=>x.replaceAll('{model}',q.model??''));
  const text='Only work in the current isolated copy. Do not send or publish files or access credentials. Writable paths '+
    JSON.stringify(q.owned)+'. Read-only interfaces '+JSON.stringify(q.contracts)+'.\n'+q.goal+'\n';
  signal.throwIfAborted();
  await new Promise<void>((ok,fail)=>{
    const env:NodeJS.ProcessEnv={};
    for(const k of ['HOME','USERPROFILE','PATH','LANG','LC_ALL','TMPDIR','SYSTEMROOT','CODEX_HOME','DSH_HOME','JAVA_HOME'])
      if(process.env[k])env[k]=process.env[k];
    const child=spawn(cmd[0],args,{cwd,env,stdio:['pipe','ignore','ignore'],detached:true,windowsHide:true,shell:false});
    let cancelled=false;
    const stop=()=>{cancelled=true;if(child.pid)try{process.kill(-child.pid,'SIGKILL');}catch{child.kill('SIGKILL');}};
    signal.addEventListener('abort',stop,{once:true});
    const timer=setTimeout(stop,1800000);
    child.stdin?.on('error',()=>{});child.stdin?.end(text);
    child.on('error',()=>fail(Error('DRIVER')));
    child.once('close',code=>{
      clearTimeout(timer);signal.removeEventListener('abort',stop);
      if(!cancelled&&!signal.aborted&&code===0)ok();else fail(Error('DRIVER_FAILED'));
    });
  });
}
async function safe(root:string,p:string,create:boolean){
  const file=join(root,pathOf(p));let part=root;
  for(const name of p.split('/').slice(0,-1)){
    part=join(part,name);
    if(create)await mkdir(part,{mode:0o700}).catch(e=>{if(e.code!=='EEXIST')throw e;});
    if(!(await lstat(part)).isDirectory()||await realpath(part)!==part)throw Error('LINK');
  }
  const st=await lstat(file).catch(e=>{if(e.code!=='ENOENT')throw e;});
  if(st&&(!st.isFile()||st.nlink!==1||await realpath(file)!==file))throw Error('LINK');
  return {file,st};
}
export async function runWriter(policy:Policy,q:WriterRequest,cas:Cas,tmp:string,signal:AbortSignal):Promise<Patch>{
  request(q);
  const cmd=policy.drivers[q.core],base=policy.project,start=performance.now();
  if(!cmd||!isAbsolute(base)||await realpath(base)!==resolve(base)||
     !q.owned.every(d=>covered(d,policy.paths))||q.model&&(!policy.models?.includes(q.model)||!cmd.some(x=>x.includes('{model}'))))
     throw Error('DENIED');
  const git=async(cwd:string,...args:string[])=>(await execute('git',['-c','core.hooksPath=/dev/null',...args],cwd,signal,60000,262144)).trimEnd();
  if(await git(base,'rev-parse','HEAD')!==q.base)throw Error('BASE_MISMATCH');
  const dir=join(tmp,'writer');
  await git(base,'worktree','add','--detach',dir,q.base);
  try{
    await drive(cmd,dir,q,signal);
    await git(dir,'merge-base','--is-ancestor',q.base,'HEAD');
    const paths=(await git(dir,'diff','--no-ext-diff','--no-renames','--name-only','-z',q.base,'--')).split('\0');
    paths.push(...(await git(dir,'ls-files','--others','--exclude-standard','-z')).split('\0'));
    const names=[...new Set(paths.filter(Boolean))].sort();
    if(!names.length||names.length>128)throw Error('NO_PATCH');
    const changes:Change[]=[];let bytes=0;
    for(const path of names){
      if(!matches(q,path))throw Error('SCOPE');
      const {file,st}=await safe(dir,path,false);
      if(!st){changes.push({path,remove:true});continue;}
      if(st.size>16*1024*1024||(bytes+=st.size)>64*1024*1024)throw Error('SIZE');
      if(secrets.test((await readFile(file)).toString('utf8')))throw Error('PRIVATE_CONTENT');
      changes.push({path,executable:!!(st.mode&0o111),...(st.size?{file:await indexFile(file,cas)}:{empty:true})});
    }
    return {base:q.base,changes,fingerprint:hash(JSON.stringify(changes)),elapsedMs:Math.round(performance.now()-start),
      core:q.core,model:q.model};
  }finally{
    await execute('git',['worktree','remove','--force',dir],base,AbortSignal.timeout(20000)).catch(()=>{});
  }
}
/** Receive only into the new, unpublished worktree owned by this lane. */
export async function acceptPatch(root:string,q:WriterRequest,patch:Patch,link:Link,cas:Cas,signal:AbortSignal){
  request(q);
  if(!patch||patch.base!==q.base||patch.core!==q.core||patch.model!==q.model||
    !Array.isArray(patch.changes)||!patch.changes.length||patch.changes.length>128||
    patch.fingerprint!==hash(JSON.stringify(patch.changes))||await realpath(root)!==root)throw Error('PATCH');
  const files=new Set<string>();let total=0,received=0;
  for(const item of patch.changes){
    if(files.has(item.path)||!matches(q,item.path)||[item.remove,item.empty,item.file].filter(Boolean).length!==1)throw Error('SCOPE');
    files.add(item.path);
    if(item.file&&(check(item.file).size>16*1024*1024||(total+=item.file.size)>64*1024*1024))throw Error('SIZE');
  }
  const pending=await mkdtemp(join(dirname(root),'.hive-'));
  try{
    for(const [i,item] of patch.changes.entries()){
      signal.throwIfAborted();
      const tmp=join(pending,String(i));
      if(item.file)received+=await pullFile(link,cas,item.file,tmp);
      if(item.empty)await writeFile(tmp,Buffer.alloc(0),{flag:'wx'});
      if(!item.remove){
        if(secrets.test((await readFile(tmp)).toString('utf8')))throw Error('PRIVATE_CONTENT');
        await chmod(tmp,item.executable?0o755:0o644);
      }
    }
    signal.throwIfAborted();
    for(const [i,item] of patch.changes.entries()){
      const {file}=await safe(root,item.path,true);
      if(item.remove)await unlink(file);else await rename(join(pending,String(i)),file);
    }
    return {paths:[...files],bytes:total,received,fingerprint:patch.fingerprint,ms:patch.elapsedMs};
  }finally{await rm(pending,{recursive:true,force:true});}
}
export async function onceOnly<T>(home:string,key:string,task:unknown,fn:()=>Promise<T>):Promise<T>{
  if(!/^[a-zA-Z0-9._-]{12,100}$/.test(key))throw Error('OP_KEY');
  const dir=join(home,'receipts');await mkdir(dir,{recursive:true,mode:0o700});
  const path=join(dir,hash(key)+'.json'),signature=hash(JSON.stringify(task));
  try{await writeFile(path,JSON.stringify({signature}),{flag:'wx',mode:0o600});}
  catch(e:any){
    if(e.code!=='EEXIST')throw e;
    const old=JSON.parse(await readFile(path,'utf8'));
    if(old.signature!==signature||!Object.hasOwn(old,'value'))throw Error('UNCONFIRMED');
    return old.value;
  }
  const value=await fn(),temp=path+'.'+randomUUID();
  await writeFile(temp,JSON.stringify({signature,value}),{flag:'wx',mode:0o600});
  await rename(temp,path);return value;
}
