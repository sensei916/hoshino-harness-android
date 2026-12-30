import {mkdir,readFile,rename,rm,writeFile,lstat,unlink} from 'node:fs/promises';
import {join,dirname} from 'node:path';
import {randomUUID} from 'node:crypto';
import {Cas,pullFile,pushFile} from './cas-sync.js';
import {dial,peer,type Peer,type Identity,type Link} from './transport.js';
import {validateInput,topics,type Result,type Topic} from './jobs.js';
import type {StudioRuntime} from '../hoshino-unified/studio.js';

export type Request={task:'status'|Topic;path?:string;output?:string;frames?:number};
export type Choice='local'|'auto'|'worker';
export class Scheduler{
  private file:string;
  private pending=new Map<AbortController,string>();
  private cache?:{at:number;tasks:string[];versions:Record<string,string>;hardware4k:boolean};
  private offlineUntil=0;
  private last?:{task:string;sent:number;received:number;elapsedMs:number};
  constructor(private dir:string,private rt:StudioRuntime,private key:()=>Promise<Identity>){this.file=join(dir,'peer.json');}
  async current():Promise<Peer|undefined>{
    try{return peer(JSON.parse(await readFile(this.file,'utf8')));}
    catch(e:any){if(e.code==='ENOENT')return;throw Error('算力配置异常');}
  }
  async control(q:Record<string,unknown>){
    if(q.action==='forget'){
      this.stop();await unlink(this.file).catch(e=>{if(e.code!=='ENOENT')throw e;});
      await rm(join(this.dir,'cache'),{recursive:true,force:true});this.cache=undefined;
    }
    const identity=await this.key();
    if(q.action==='pair'||q.action==='probe'){
      const p=q.action==='pair'?peer(JSON.parse(String(q.contact))):await this.current();
      if(!p)throw Error('尚未绑定节点');
      const link=await dial(p,identity);
      try{
        const caps=await link.ask({op:'status'});
        if(q.action==='pair'){
          await mkdir(this.dir,{recursive:true,mode:0o700});
          const tmp=join(this.dir,randomUUID()+'.json');
          await writeFile(tmp,JSON.stringify(p),{mode:0o600,flag:'wx'});
          this.stop();await rename(tmp,this.file);
        }
        this.update(caps);
      }finally{link.close();}
    }
    const p=await this.current();
    return {publicKey:identity.publicKey.toString('hex'),host:p?.host,port:p?.port,paired:!!p,active:this.pending.size,
      last:this.last,capabilities:this.cache,online:!!p&&!!this.cache&&Date.now()-this.cache.at<30000};
  }
  private update(v:any){
    const tasks=topics.filter(t=>v?.tasks?.includes(t)),versions:Record<string,string>={};
    for(const k of tasks)if(/^[\w.]{1,32}$/.test(v?.versions?.[k]??''))versions[k]=v.versions[k];
    this.cache={at:Date.now(),tasks,versions,hardware4k:v?.hardware4k===true};this.offlineUntil=0;
  }
  stop(sid?:string){for(const [c,id] of this.pending)if(!sid||sid===id)c.abort();}
  async route<T>(sid:string,root:string,q:Request,signal:AbortSignal|undefined,local:()=>Promise<T>,choice:Choice='auto'){
    signal?.throwIfAborted();
    if(choice==='local')return local();
    if(choice==='auto'&&(!await this.current()||this.offlineUntil>Date.now()))return local();
    try{return await this.submit(sid,root,q,signal);}
    catch(e:any){
      if(signal?.aborted||choice==='worker'||e.name==='AbortError'||!['transcode','blender'].includes(q.task))throw e;
      // Only pure renders can be repeated. No automatic replay of tests, uploads or builds.
      return {...await local(),fallback:'local',mesh:'unavailable'};
    }
  }
  async submit(sid:string,root:string,q:Request,signal?:AbortSignal){
    const p=await this.current();
    if(!p)throw Error('请先在手机上配对自有电脑');
    const controller=new AbortController(),s=signal?AbortSignal.any([controller.signal,signal]):controller.signal;
    this.pending.set(controller,sid);
    let link:Link|undefined;
    try{
      s.throwIfAborted();
      try{link=await dial(p,await this.key(),s);}
      catch{this.offlineUntil=Date.now()+5000;this.cache=undefined;throw Error('节点未连接，请检查配对及网络');}
      this.update(await link.ask({op:'status'}));
      if(q.task==='status')return this.cache;
      if(!topics.includes(q.task)||!this.cache?.tasks.includes(q.task))throw Error('节点缺少所需执行器');
      const start=performance.now();
      let input:Awaited<ReturnType<typeof pushFile>>|undefined;
      if(['verify','blender','transcode'].includes(q.task)){
        if(!q.path||!/\.(mp4|glb)$/i.test(q.path))throw Error('仅同步选中的工作区 MP4 或自包含 GLB');
        const path=await this.rt.file(root,q.path);
        const kind=/\.glb$/i.test(path)?'blender':'transcode';
        if(q.task!=='verify'&&q.task!==kind)throw Error('文件类型与任务不匹配');
        await validateInput(path,kind);
        input=await pushFile(link,path);
      }
      let out:string|undefined;
      if(['blender','transcode','chromium','index'].includes(q.task)){
        if(!q.output)throw Error('需要新的输出目录');
        out=await this.rt.file(root,q.output,'output');
        try{await lstat(out);throw Error('输出已存在');}catch(e:any){if(e.code!=='ENOENT')throw e;}
      }
      const frames=q.task==='blender'?q.frames??1:1;
      link.timeout(3610000);
      const result:Result=await link.ask({op:'run',task:q.task,sha:input?.m.sha256,frames});
      link.timeout(60000);
      if(result.task!==q.task||result.inputSha256!==input?.m.sha256||result.outputs?.length!==(out?frames:0))throw Error('算力回执与任务不一致');
      let received=0;
      const files:Array<{name:string;sha256:string;size:number}>=[];
      if(out){
        const tmp=join(dirname(out),'.mesh-'+randomUUID());
        await mkdir(tmp,{mode:0o700});
        try{
          const cas=new Cas(join(this.dir,'cache',p.pin));
          for(const [n,{name,file}] of result.outputs.entries()){
            const expected=q.task==='blender'?String(n+1).padStart(4,'0')+'.png':q.task==='chromium'?'browser.png':q.task==='index'?'index.json':'render.mp4';
            if(name!==expected)throw Error('返回文件名无效');
            received+=await pullFile(link,cas,file,join(tmp,expected));
            files.push({name,sha256:file.sha256,size:file.size});
          }
          s.throwIfAborted();
          await rename(tmp,out);
        }finally{await rm(tmp,{recursive:true,force:true});}
      }
      this.last={task:q.task,sent:input?.sent??0,received,elapsedMs:Math.round(performance.now()-start)};
      return {...this.last,location:'worker',output:q.output,files,frames:files.length,out:q.output,
        first:files[0]?.sha256,inputSha256:input?.m.sha256,workerMs:result.elapsedMs};
    }finally{
      this.pending.delete(controller);link?.close();
      s.throwIfAborted();
    }
  }
}
