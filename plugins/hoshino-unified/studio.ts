import type {} from '../hoshino-delivery-gate/index.js';
import {spawn} from 'node:child_process';
import {createHash} from 'node:crypto';
import {lstat,mkdir,realpath,rename,rm} from 'node:fs/promises';
import {createReadStream} from 'node:fs';
import {isAbsolute,relative,resolve,dirname,basename} from 'node:path';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '@deepseek-ai/dsh-working-directory';
import {defineTool} from '@deepseek-ai/dsh-tools';

export type Options={cwd:string;signal?:AbortSignal;timeoutMs?:number;stdin?:string|Buffer;maxBytes?:number;sid?:string};
export type StudioTask={name:string;description:string;parameters:Record<string,unknown>;readOnly?:boolean;
  run:(a:any,e:any,root:string)=>Promise<unknown>};
const inside=(root:string,p:string)=>{const r=relative(root,p);return !isAbsolute(r)&&r!=='..'&&!r.startsWith('../');};
export async function safeFile(root:string,name:string,mode:'read'|'output'|'dir'='read'){
  if(!name||isAbsolute(name)||name.length>512||/[\0-\x1f\\]/.test(name)||name.split('/').some(s=>
    !s||s==='..'||s==='.'||/^(?:\.git|\.env(?:\.|$)|\.ssh|\.gnupg|\.aws|credentials|secrets?|.*\.(?:jks|keystore|p12|pem|key))$/i.test(s)))
    throw Error('需要普通工作区相对路径');
  const base=await realpath(root),file=resolve(base,name);
  if(!inside(base,file))throw Error('文件不在工作区');
  let path=base;
  for(const part of name.split('/').slice(0,mode==='dir'?undefined:-1)){
    path=resolve(path,part);
    if(mode!=='read')await mkdir(path,{mode:0o700}).catch((e:any)=>{if(e.code!=='EEXIST')throw e;});
    if(!(await lstat(path)).isDirectory()||await realpath(path)!==path)throw Error('目录链接不可用');
  }
  if(mode!=='dir'){
    const existing=await lstat(file).catch((e:any)=>{if(e.code==='ENOENT'&&mode==='output')return;throw Error('没有找到输入文件');});
    if(existing&&(!existing.isFile()||existing.nlink!==1||await realpath(file)!==file))throw Error('需要普通文件');
  }
  return file;
}
export async function shaFile(path:string){
  const sha=createHash('sha256');for await(const b of createReadStream(path))sha.update(b);
  return sha.digest('hex');
}
export function cleanEnvironment(){
  const allowed=['PATH','HOME','TMPDIR','LANG','LC_ALL','TZ','PYTHONPATH','LD_LIBRARY_PATH','FONTCONFIG_PATH',
    'SSL_CERT_FILE','ANDROID_HOME','JAVA_HOME','PROOT_TMP_DIR','PROOT_LOADER','PROOT_LOADER_32'];
  const env:NodeJS.ProcessEnv={};
  for(const k of allowed)if(process.env[k])env[k]=process.env[k];
  return {...env,PYTHONDONTWRITEBYTECODE:'1',PYTHONNOUSERSITE:'1',OMP_NUM_THREADS:'2',OPENBLAS_NUM_THREADS:'2'};
}
export type Exec=(binary:string,args:string[],options:Options)=>Promise<{stdout:Buffer;stderr:Buffer;elapsedMs:number}>;
export function processGroup(pid:number|undefined,sig:NodeJS.Signals){
  if(!pid||pid<2)return;
  try{process.kill(-pid,sig);}catch{try{process.kill(pid,sig);}catch{}}
}
export class StudioRuntime{
  private jobs=new Map<number,{sid?:string;stop:()=>void}>();
  readonly file=safeFile;readonly hash=shaFile;readonly env=cleanEnvironment;readonly kill=processGroup;
  constructor(private ctx?:Context){}
  private stops=new Set<(sid?:string)=>void>();
  onStop(handler:(sid?:string)=>void){this.stops.add(handler);return ()=>{this.stops.delete(handler);};}
  stop(sid?:string){
    for(const handler of this.stops)handler(sid);
    for(const job of this.jobs.values())if(!sid||job.sid===sid)job.stop();
  }
  async root(e:any){
    if(!this.ctx||!e.agent)throw Error('需要活动工作区');
    const root=await realpath(this.ctx.androidBridge.bootstrap.workspace);
    const dirs=this.ctx.get('workingDirectory');
    if(!dirs)throw Error('工作区服务未就绪');
    const cwd=await realpath(await dirs.ensure(e.agent,e.signal));
    if(!inside(root,cwd))throw Error('工作区不在当前项目内');
    return cwd;
  }
  readonly run:Exec=async(binary,args,o)=>{
    o.signal?.throwIfAborted();
    const start=performance.now();
    return new Promise((resolve,reject)=>{
      const child=spawn(binary,args,{cwd:o.cwd,env:cleanEnvironment(),stdio:['pipe','pipe','pipe'],detached:true,windowsHide:true});
      const out:Buffer[]=[],err:Buffer[]=[];
      let size=0,failure:Error|undefined;
      let killTimer:NodeJS.Timeout|undefined;
      const fail=(message:string)=>{
        if(failure)return;
        failure=Error(message);processGroup(child.pid,'SIGTERM');
        killTimer=setTimeout(()=>processGroup(child.pid,'SIGKILL'),800).unref();
      };
      const stop=()=>fail('工坊任务已取消');
      if(child.pid)this.jobs.set(child.pid,{sid:o.sid,stop});
      const timer=setTimeout(()=>fail('工坊任务超时'),o.timeoutMs??120000);
      o.signal?.addEventListener('abort',stop,{once:true});
      const sink=(data:Buffer[],b:Buffer)=>{
        size+=b.length;
        if(size>(o.maxBytes??16*1024*1024)){fail('工坊回执超过内存预算');return;}
        data.push(b);
      };
      child.stdout.on('data',b=>sink(out,b));child.stderr.on('data',b=>sink(err,b));
      child.stdin.on('error',()=>{});child.stdin.end(o.stdin);
      child.once('error',()=>fail('本地执行器不可用 '+basename(binary)));
      child.once('close',code=>{
        if(child.pid)this.jobs.delete(child.pid);
        clearTimeout(timer);clearTimeout(killTimer);o.signal?.removeEventListener('abort',stop);
        const stdout=Buffer.concat(out),stderr=Buffer.concat(err);
        if(failure)reject(failure);
        else if(code!==0){
          const msg=this.ctx?.get('hoshinoDiet')?.redact(stderr.toString().slice(-1250))??'';
          reject(Error(basename(binary)+' 返回 '+code+' '+msg));
        }else resolve({stdout,stderr,elapsedMs:performance.now()-start});
      });
    });
  };
  register(ctx:Context,spec:StudioTask){
    ctx.tools.register(defineTool({name:spec.name,description:spec.description,parameters:spec.parameters,
      ...(spec.readOnly?{isConcurrencySafe:()=>true}:{}),
      output:{schema:{type:'string'},render:(_:unknown,v:string)=>[{type:'text',text:v}]},
      execute:async(a:any,e:any)=>{
        const cwd=await this.root(e);e.signal?.throwIfAborted();
        const gate=ctx.get('hoshinoDeliveryGate');
        const finish=gate?.observeStudio(e.agent,cwd,spec.name,a);
        const value=await spec.run(a,e,cwd);
        if(finish)await finish(value);
        return JSON.stringify(value);
      }} as any));
  }
}
declare module '@deepseek-ai/cordis'{interface Context{studioRuntime:StudioRuntime}}
export function installStudio(ctx:Context){
  const runtime=new StudioRuntime(ctx);
  ctx.provide('studioRuntime',runtime);
  ctx.effect(()=>()=>runtime.stop());
  return runtime;
}
