import {spawn,type ChildProcess} from 'node:child_process';
import {randomUUID} from 'node:crypto';
import {createInterface} from 'node:readline';
import {createServer} from 'node:net';
import {setTimeout as delay} from 'node:timers/promises';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {assertLocal,probe,type Case} from './probe.js';
import {bench} from './bench.js';
type Line={seq:number;line:string};
type Service={id:string;sid:string;pgid:number;port:number;child:ChildProcess;health:string;lines:Line[];seq:number;
  retired:boolean;failed:boolean;cleanup?:Promise<Cleanup>};
type Cleanup={id:string;pgid:number;port:number;groupGone:boolean;portFree:boolean;pass:boolean};
export type Config={entry:string;args?:string[];health?:string;timeoutMs?:number};
async function vacant(port=0):Promise<number>{
  const server=createServer();
  return new Promise((resolve,reject)=>{
    server.once('error',reject);
    server.listen({port,host:'127.0.0.1',exclusive:true},()=>{
      const a=server.address();
      server.close(()=>{if(!a||typeof a==='string')reject(Error('端口不可用'));else resolve(a.port);});
    });
  });
}
function alive(pgid:number){
  if(!Number.isSafeInteger(pgid)||pgid<2)return false;
  try{process.kill(-pgid,0);return true;}
  catch(e:any){return e.code!=='ESRCH';}
}
export class Backend {
  private services=new Map<string,Service>();
  constructor(private rt:StudioRuntime,private redact:(s:string)=>string){}
  private get(sid:string,id:string){
    const s=this.services.get(id);
    if(!s||s.sid!==sid)throw Error('未找到本会话的服务');
    return s;
  }
  leasedPort(sid:string,id:string){
    const svc=this.get(sid,id);
    if(svc.retired||svc.failed||svc.child.exitCode!==null||svc.child.signalCode!==null)throw Error('本机测试服务已退出');
    return svc.port;
  }
  async launch(root:string,sid:string,a:Config,signal?:AbortSignal){
    if(!sid||this.services.size>=12)throw Error('请先停止空闲服务');
    if(!/\.(mjs|js|cjs|py)$/i.test(a.entry))throw Error('需要本地 Node 或 Python 入口文件');
    if(a.args&&(!Array.isArray(a.args)||a.args.length>32||a.args.some(x=>typeof x!=='string'||x.length>2048||x.includes('\0'))))
      throw Error('服务参数无效');
    const health=a.health??'/health';
    assertLocal({path:health});
    const started=performance.now();
    const entry=await this.rt.file(root,a.entry);
    const port=await vacant();
    signal?.throwIfAborted();
    const binary=entry.endsWith('.py')?'python3':process.execPath;
    const env={...this.rt.env(),PORT:String(port),HOST:'127.0.0.1',PYTHONUNBUFFERED:'1',NODE_ENV:'test'};
    const child=spawn(binary,[entry,...a.args??[]],{cwd:root,env,stdio:['ignore','pipe','pipe'],detached:true,windowsHide:true});
    child.on('error',()=>{});
    if(!child.pid)throw Error('本地服务启动失败');
    const id=randomUUID();
    const service:Service={id,sid,pgid:child.pid,port,health,child,lines:[],seq:0,retired:false,failed:false};
    this.services.set(id,service);
    for(const [stream,prefix] of [[child.stdout,'out'],[child.stderr,'err']] as const){
      const reader=createInterface({input:stream,crlfDelay:Infinity});
      let privateBlock=false;
      reader.on('line',line=>{
        if(/-----BEGIN .*PRIVATE KEY/.test(line))privateBlock=true;
        const safe=privateBlock?'[private]':this.redact(line).slice(0,2000);
        if(/-----END .*PRIVATE KEY/.test(line))privateBlock=false;
        service.lines.push({seq:++service.seq,line:prefix+' '+safe});
        if(service.lines.length>512)service.lines.shift();
      });
    }
    child.once('exit',()=>{if(!service.retired){service.failed=true;void this.terminate(service);}});
    try{
      let retry=20;
      const until=started+Math.min(120000,Math.max(500,a.timeoutMs??12000));
      while(performance.now()<until&&!service.retired&&!service.failed){
        signal?.throwIfAborted();
        try{
          const response=await probe(port,{path:health},signal,900);
          if(response.pass&&child.exitCode===null&&!service.failed&&!service.retired)
            return {id,pgid:service.pgid,port,origin:'http://127.0.0.1:'+port,health:response,coldStartMs:performance.now()-started,
              entry:a.entry,entrySha256:await this.rt.hash(entry)};
        }catch{signal?.throwIfAborted();}
        await delay(retry,undefined,{signal});retry=Math.min(retry*2,360);
      }
      throw Error(service.failed?'本地服务提前退出':'健康探测超时');
    }catch(e){await this.terminate(service);throw e;}
  }
  logs(sid:string,id:string,since=0){
    const s=this.get(sid,id);
    return {id,cursor:s.seq,dropped:Math.max(0,(s.lines[0]?.seq??1)-since-1),text:s.lines.filter(r=>r.seq>since).map(r=>r.line).join('\n')};
  }
  probe(sid:string,id:string,item:Case,signal?:AbortSignal){
    const s=this.get(sid,id);if(s.retired)throw Error('服务已结束');
    return probe(s.port,item,signal);
  }
  bench(sid:string,id:string,cases:Case[],seeds:number[],count?:number,concurrency?:number,signal?:AbortSignal){
    const s=this.get(sid,id);if(s.retired)throw Error('服务已结束');
    return bench(s.port,cases,seeds,count,concurrency,signal);
  }
  stop(sid:string,id:string){return this.terminate(this.get(sid,id));}
  async dispose(sid?:string){
    return Promise.all([...this.services.values()].filter(s=>!sid||s.sid===sid).map(s=>this.terminate(s)));
  }
  private terminate(s:Service):Promise<Cleanup>{
    return s.cleanup??=this.cleanup(s);
  }
  private async cleanup(s:Service){
    s.retired=true;
    if(alive(s.pgid))this.rt.kill(s.pgid,'SIGTERM');
    const wait=async(until:number)=>{while(alive(s.pgid)&&performance.now()<until)await delay(25);};
    await wait(performance.now()+800);
    if(alive(s.pgid))this.rt.kill(s.pgid,'SIGKILL');
    await wait(performance.now()+1300);
    const groupGone=!alive(s.pgid);
    const portFree=await vacant(s.port).then(()=>true,()=>false);
    if(groupGone)this.services.delete(s.id);
    else s.cleanup=undefined;
    return {id:s.id,pgid:s.pgid,port:s.port,groupGone,portFree,pass:groupGone&&portFree};
  }
}
