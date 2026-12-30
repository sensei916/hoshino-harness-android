import {spawn,type ChildProcess} from 'node:child_process';
import type {Writable,Readable} from 'node:stream';
import {mkdtemp,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join,basename} from 'node:path';
import {once} from 'node:events';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
type Waiter={resolve:(a:any)=>void;reject:(a:any)=>void;timer:NodeJS.Timeout};
type Handler=(method:string,params:any)=>void;
export class Pipe{
  private seq=0;
  private waits=new Map<number,Waiter>();
  private connection?:Promise<string>;
  private proc?:ChildProcess;
  private userData?:string;
  readonly events=new Map<string,Handler>();
  constructor(private runtime:StudioRuntime,private executable=process.env.HOSHINO_CHROME||'chromium'){}
  get managedFrames(){
    return process.platform==='linux'&&process.env.HOSHINO_CDP_FRAMES!=='auto'&&
      ['chrome-headless-shell','headless_shell'].includes(basename(this.executable));
  }
  async ready(){
    return this.connection??=this.start().catch(async e=>{await this.stop();throw e;});
  }
  private async start(){
    const dir=await mkdtemp(join(tmpdir(),'hoshino-chromium-'));
    this.userData=dir;
    const child=this.proc=spawn(this.executable,['--headless','--remote-debugging-pipe','--no-first-run',
      '--disable-background-networking','--disable-sync','--disable-extensions','--disable-default-apps',
      '--disable-dev-shm-usage','--disable-component-update','--disable-breakpad','--disable-background-timer-throttling',
      '--disable-backgrounding-occluded-windows','--disable-renderer-backgrounding','--mute-audio','--force-color-profile=srgb',
      ...(this.managedFrames?['--run-all-compositor-stages-before-draw','--num-raster-threads=2']:[]),
      '--user-data-dir='+dir,'about:blank'],{
        cwd:dir,env:{...this.runtime.env(),HOME:dir},detached:true,stdio:['ignore','ignore','ignore','pipe','pipe']});
    child.on('error',()=>this.closed(child));
    child.on('exit',()=>this.closed(child));
    const source=child.stdio[4] as Readable;
    const sink=child.stdio[3] as Writable;
    for(const pipe of [source,sink])pipe.on('error',()=>this.closed(child));
    let fragments:Buffer[]=[],bytes=0;
    source.on('data',(chunk:Buffer)=>{
      if(this.proc!==child)return;
      for(let at=0;at<chunk.length;){
        const end=chunk.indexOf(0,at),piece=chunk.subarray(at,end<0?undefined:end);
        bytes+=piece.length;
        if(bytes>24*1024*1024){this.runtime.kill(child.pid,'SIGKILL');return;}
        fragments.push(piece);
        if(end<0)return;
        const text=Buffer.concat(fragments,bytes).toString('utf8');
        fragments=[];bytes=0;at=end+1;
        if(!text.length)continue;
        try{this.handle(JSON.parse(text));}catch{this.runtime.kill(child.pid,'SIGKILL');return;}
      }
    });
    return String((await this.command('Browser.getVersion')).product);
  }
  private closed(child:ChildProcess){
    if(child!==this.proc)return;
    this.proc=undefined;this.connection=undefined;
    this.events.clear();
    for(const p of this.waits.values()){clearTimeout(p.timer);p.reject(Error('Chromium 会话结束'));}
    this.waits.clear();
    if(this.userData)void rm(this.userData,{recursive:true,force:true,maxRetries:3}).catch(()=>{});
    this.userData=undefined;
  }
  private handle(o:any){
    if(o.id===undefined){this.events.get(o.sessionId)?.(o.method,o.params);return;}
    const p=this.waits.get(o.id);
    if(!p)return;
    clearTimeout(p.timer);this.waits.delete(o.id);
    if(o.error)p.reject(Error('CDP 调用失败 '+Number(o.error.code)));
    else p.resolve(o.result);
  }
  command(method:string,params:Record<string,any>={},sessionId?:string,timeout=18000):Promise<any>{
    return new Promise((res,rej)=>{
      const out=this.proc?.stdio[3] as Writable|undefined;
      if(!out||out.destroyed){rej(Error('Chromium 未连接'));return;}
      const id=++this.seq;
      const timer=setTimeout(()=>{this.waits.delete(id);rej(Error('CDP 超时 '+method));},timeout);
      this.waits.set(id,{resolve:res,reject:rej,timer});
      out.write(JSON.stringify({id,sessionId,method,params})+'\0');
    });
  }
  async stop(){
    const p=this.proc;
    if(!p)return;
    const exited=once(p,'exit').catch(()=>{});
    const timer=setTimeout(()=>this.runtime.kill(p.pid,'SIGKILL'),1400);
    try{
      await this.command('Browser.close',{},undefined,1000).catch(()=>{this.runtime.kill(p.pid,'SIGTERM');});
      await exited;
    }finally{clearTimeout(timer);this.closed(p);}
  }
}
