import {randomUUID} from 'node:crypto';
import {createRequire} from 'node:module';
import {once} from 'node:events';
import {Trace,samplePath,synthetic,frames,type Sample} from './trace.js';
import {open,local,type Endpoint,type Chaos} from './channels.js';
const WS=createRequire(import.meta.url)('ws');
type Mode='http1'|'h2';
type Entry={sid:string;id:string;service?:string;target?:string;endpoint:Endpoint;tracker:Trace;timer:NodeJS.Timeout};
type Backend={leasedPort(sid:string,service:string):number};
async function replay(record:Sample,port:number,signal:AbortSignal){
  const path=samplePath(record.route),protocol=record.protocol;
  const start=performance.now();
  if(protocol==='ws'){
    const socket=new WS('ws://127.0.0.1:'+port+path,{maxPayload:65536,handshakeTimeout:4100,perMessageDeflate:false});
    socket.on('error',()=>{});
    try{
      await once(socket,'open',{signal});
      const ready=once(socket,'message',{signal});
      socket.send(record.sent?.[0]?.type==='binary'?Buffer.from([0]):'example');
      const [bytes]=await Promise.race([ready,once(socket,'close',{signal}).then(()=>{throw Error('连接已结束');})]);
      return {status:101,ms:Math.round(performance.now()-start),bytes:bytes.length,synthetic:true};
    }finally{socket.terminate();}
  }
  const method=record.method;
  const body=protocol==='grpc'?Buffer.alloc(Math.max(1,record.sent?.length??0)*5):
    method==='GET'||method==='HEAD'||!record.input?Buffer.alloc(0):Buffer.from(JSON.stringify(synthetic(record.input)));
  const r=await local(port,{method,path,protocol,body,type:protocol==='grpc'?'application/grpc':'application/json'},signal);
  let valid=true;
  try{if(protocol==='grpc')frames(r.body);else if(r.body.length)JSON.parse(r.body.toString());}
  catch{valid=false;}
  return {status:r.status,ms:Math.round(performance.now()-start),bytes:r.body.length,grpcStatus:r.grpc,valid,synthetic:true};
}
export class NetLab{
  private items=new Map<string,Entry>();
  private accepting=0;
  private generation=0;
  constructor(private backend:Backend,private redact:(s:string)=>string){}
  private lookup(sid:string,id:string){
    const entry=this.items.get(id);
    if(!entry||entry.sid!==sid||!entry.endpoint.live())throw Error('当前会话没有这个调试端口或已到期');
    return entry;
  }
  private describe(v:Entry){
    return {id:v.id,mode:v.endpoint.mode,port:v.endpoint.port,origin:'http://127.0.0.1:'+v.endpoint.port,
      mock:v.endpoint.mock,target:v.target,service:v.service,requests:v.tracker.total(),lifetimeMinutes:30};
  }
  status(sid:string){return {entries:[...this.items.values()].filter(v=>v.sid===sid).map(v=>this.describe(v))};}
  async start(sid:string,mode:Mode,plan:Chaos[],dest?:{mock?:string;service?:string},signal?:AbortSignal){
    if(!sid||this.items.size+this.accepting>=12)throw Error('本机调试端口已满');
    const generation=this.generation;
    this.accepting++;
    try{
      signal?.throwIfAborted();
      const tracker=new Trace(this.redact),id=randomUUID();
      let upstream:(()=>number)|undefined;
      const service=dest?.service,mock=dest?.mock;
      if(dest){
        if(!!mock===!!service)throw Error('只支持指定一个本会话的模拟器或工作区测试服务');
        if(service){
          if(mode!=='http1')throw Error('本地测试服务使用 HTTP/1.1');
          upstream=()=>this.backend.leasedPort(sid,service);
        }else if(mock)upstream=()=>{
          const e=this.lookup(sid,mock);
          if(!e.endpoint.mock||e.endpoint.mode!==mode)throw Error('需要同协议的本会话模拟器');
          return e.endpoint.port;
        };
        upstream!();
      }
      const endpoint=await open(mode,tracker,plan,upstream);
      if(generation!==this.generation||signal?.aborted){await endpoint.close();throw Error('已停止');}
      const timer=setTimeout(()=>{if(this.items.has(id))void this.close(sid,id).catch(()=>{});},30*60*1000).unref();
      const entry={id,sid,endpoint,tracker,timer,target:mock,service};
      this.items.set(id,entry);
      return this.describe(entry);
    }finally{this.accepting--;}
  }
  report(sid:string,id:string,details=10){
    const item=this.lookup(sid,id);
    return {...this.describe(item),...item.tracker.report(item.service,details)};
  }
  async replay(sid:string,id:string,n:number,mock:string,signal:AbortSignal){
    const src=this.lookup(sid,id),dst=this.lookup(sid,mock),row=src.tracker.get(n);
    if(!dst.endpoint.mock||src.endpoint.mode!==dst.endpoint.mode)throw Error('只能向本会话同协议模拟器发送合成样本');
    try{return await replay(row,dst.endpoint.port,AbortSignal.any([signal,AbortSignal.timeout(16000)]));}
    catch{signal.throwIfAborted();return {status:0,disconnected:true,synthetic:true};}
  }
  async close(sid?:string,id?:string){
    if(id)this.lookup(sid!,id);
    if(!id)this.generation++;
    const jobs=[...this.items.values()].filter(r=>(!id||id===r.id||r.target===id)&&(!sid||r.sid===sid));
    await Promise.all(jobs.map(async row=>{
      clearTimeout(row.timer);this.items.delete(row.id);await row.endpoint.close();
    }));
    return {closed:jobs.length};
  }
  control(sid:string,q:Record<string,unknown>){
    if(!sid)throw Error('请选择本地会话');
    if(q.action==='sample'){
      const item=this.lookup(sid,String(q.id));
      if(!item.endpoint.mock)throw Error('测试样本只能发给本会话的模拟器');
      const record:Sample={n:0,at:Date.now(),ms:0,method:'POST',route:'/v1/items/1',protocol:item.endpoint.mode,status:0,
        requestBytes:0,responseBytes:0,input:{type:'object',properties:{count:{type:'integer'},title:{type:'string'}}}};
      return replay(record,item.endpoint.port,AbortSignal.timeout(13000)).catch(()=>({disconnected:true,status:0,synthetic:true}));
    }
    if(q.action==='replay')return this.replay(sid,String(q.id),Number(q.n),String(q.mock),AbortSignal.timeout(16000));
    if(q.action==='report')return this.report(sid,String(q.id),20);
    if(q.action==='close')return this.close(sid,String(q.id));
    if(q.action==='mock')return this.start(sid,q.mode==='h2'?'h2':'http1',q.plan as Chaos[]);
    if(q.action==='listen')return this.start(sid,q.mode==='h2'?'h2':'http1',[{fault:'ok'}],
      {mock:typeof q.mock==='string'?q.mock:undefined,service:typeof q.service==='string'?q.service:undefined});
    if(!q.action||q.action==='status')return this.status(sid);
    throw Error('未知调试操作');
  }
}
