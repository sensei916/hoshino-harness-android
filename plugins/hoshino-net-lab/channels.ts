import {request,createServer,type IncomingMessage,type ServerResponse} from 'node:http';
import * as h2 from 'node:http2';
import type {Socket} from 'node:net';
import {createRequire} from 'node:module';
import {once} from 'node:events';
import {setTimeout as delay} from 'node:timers/promises';
import {Trace,frames,isMethod,validPath,type Failure,type Frame,type Protocol,type Sample} from './trace.js';

const WS=createRequire(import.meta.url)('ws');
const host='127.0.0.1';
type Headers=Record<string,string|string[]|undefined>;
type Reply={status:number;body:Buffer;type:string;grpc?:string};
type Input={method:string;path:string;type:string;body:Buffer;protocol:Protocol};
export type Chaos={fault:Failure;latencyMs?:number};
export type Endpoint={port:number;mode:'http1'|'h2';mock:boolean;close:()=>Promise<void>;live:()=>boolean};
export function faults(raw:Chaos[]){
  if(!Array.isArray(raw)||!raw.length||raw.length>32)throw Error('需要 1–32 条故障设置');
  return raw.map(q=>{
    if(!q||!['ok','drop','malformed','429','502','503'].includes(q.fault))throw Error('不支持的故障类型');
    const ms=q.latencyMs??0;if(!Number.isInteger(ms)||ms<0||ms>10000)throw Error('延迟范围为 0–10000 毫秒');
    return {latencyMs:ms,fault:q.fault};
  });
}
function media(headers:Headers){
  const type=String(headers['content-type']??'').split(';')[0].toLowerCase();
  if(/^application\/grpc(?:\+proto)?$/.test(type))return type;
  return ['application/json','text/plain','application/octet-stream'].includes(type)?type:'application/octet-stream';
}
function allowed(h:Headers,port:number){
  const authority=String(h[':authority']??h.host??'');
  return authority===host+':'+port&&(!h.origin||h.origin==='http://'+authority)&&!h['proxy-authorization'];
}
async function collect(stream:AsyncIterable<Buffer>){
  const out:Buffer[]=[];let total=0;
  for await(const chunk of stream){
    if((total+=chunk.length)>1024*1024||out.length>4096)throw Error('单次调试数据过大');
    out.push(chunk);
  }
  return Buffer.concat(out);
}
const finite=(status:number)=>Number.isInteger(status)&&status>=100&&status<=599;
export async function local(port:number,i:Input,signal:AbortSignal):Promise<Reply>{
  if(!Number.isInteger(port)||port<1024||port>65535||!validPath(i.path)||!isMethod(i.method))throw Error('无效测试端点');
  signal.throwIfAborted();
  const timeout=AbortSignal.any([signal,AbortSignal.timeout(15000)]);
  const headers={'content-type':i.type,'content-length':String(i.body.length)};
  if(i.protocol==='http1'){
    const q=request({host,port,path:i.path,method:i.method,headers,agent:false,signal:timeout,maxHeaderSize:16384});
    q.on('error',()=>{});const response=once(q,'response',{signal:timeout});q.end(i.body);
    const [res]=await response as [IncomingMessage];
    return {status:res.statusCode??502,body:await collect(res),type:media(res.headers)};
  }
  const session=h2.connect('http://'+host+':'+port,{maxSessionMemory:4});
  session.on('error',()=>{});
  const abort=()=>session.destroy();
  timeout.addEventListener('abort',abort,{once:true});
  try{
    const req=session.request({':path':i.path,':method':i.method,...headers,...(i.protocol==='grpc'?{te:'trailers'}:{})},{endStream:false});
    let status=0,responseType='',grpc:string|undefined;
    req.on('response',h=>{status=Number(h[':status']);responseType=media(h as Headers);grpc=h['grpc-status']?.toString();});
    req.on('trailers',h=>{grpc=h['grpc-status']?.toString();});
    req.end(i.body);const body=await collect(req);
    if(!finite(status))throw Error('上游提前断开');
    return {status,type:responseType,body,grpc:grpc&&/^\d{1,2}$/.test(grpc)?grpc:undefined};
  }finally{timeout.removeEventListener('abort',abort);session.destroy();}
}
export async function open(mode:'http1'|'h2',trace:Trace,config:Chaos[],upstream?:()=>number){
  if(mode!=='http1'&&mode!=='h2')throw Error('需要选择 HTTP/1.1 或 HTTP/2 明文调试入口');
  const plan=faults(config),controller=new AbortController(),sockets=new Set<Socket>(),connections=new Set<any>();
  let n=0,port=0,active=0,closed=false;
  const next=()=>plan[n++%plan.length];
  const handle=async(req:IncomingMessage|h2.Http2ServerRequest,res:ServerResponse|h2.Http2ServerResponse)=>{
    const path=req.url||'/',method=req.method||'',start=performance.now();
    const headers=req.headers as Headers,type=media(headers);
    if(!allowed(headers,port)||!validPath(path)||!isMethod(method)){res.statusCode=403;res.end();return;}
    if(active>=16||closed){res.statusCode=503;res.end();return;}
    const grpc=type.startsWith('application/grpc');
    if(grpc&&(mode!=='h2'||method!=='POST')){res.statusCode=415;res.end();return;}
    active++;
    const protocol=grpc?'grpc':mode;
    const {latencyMs,fault}=next();
    const cancelled=new AbortController(),signal=AbortSignal.any([controller.signal,cancelled.signal,AbortSignal.timeout(30000)]);
    const stop=()=>cancelled.abort();res.once('close',stop);req.on('error',stop);res.on('error',stop);
    let body:Buffer=Buffer.alloc(0),out:Buffer=Buffer.alloc(0),status=0,valid=true;
    let sent:Frame[]|undefined,received:Frame[]|undefined,gStatus:string|undefined;
    try{
      body=await collect(req);
      if(grpc)sent=frames(body);
      if(latencyMs)await delay(latencyMs,null,{signal});
      if(fault==='drop'){res.destroy();return;}
      let responseType=grpc?'application/grpc':'application/json';
      if(fault==='ok'&&upstream){
        const r=await local(upstream(),{method,path,type,protocol,body},signal);
        status=r.status;out=r.body;responseType=r.type;
        if(grpc)gStatus=r.grpc??'2';
      }else{
        status=fault==='ok'||fault==='malformed'?200:Number(fault);
        if(grpc){
          out=fault==='malformed'?Buffer.of(0,0,0,0,4):status===200?Buffer.alloc(5):Buffer.alloc(0);
          gStatus=status===200?'0':status===429?'8':'14';
        }else out=Buffer.from(fault==='malformed'?'{"ok":':JSON.stringify({ok:status===200,status,requestBytes:body.length}));
      }
      if(grpc){try{received=frames(out);}catch{valid=false;}}
      else if(responseType==='application/json'&&out.length){try{JSON.parse(out.toString());}catch{valid=false;}}
      if(method==='HEAD')out=Buffer.alloc(0);
      res.statusCode=status;res.setHeader('content-type',responseType);res.setHeader('cache-control','no-store');
      res.setHeader('x-content-type-options','nosniff');
      if(grpc&&gStatus)res.addTrailers({'grpc-status':gStatus});
      res.end(out);
    }catch{
      valid=false;status=upstream?502:400;
      if(!res.headersSent&&!res.destroyed){res.statusCode=status;res.end();}
    }finally{
      active--;res.off('close',stop);
      trace.append({method,status,protocol,ms:Math.round(performance.now()-start),requestBytes:body.length,responseBytes:out.length,
        sent,received,valid,grpcStatus:gStatus},path,body,out);
    }
  };
  const serve=(req:any,res:any)=>{void handle(req,res).catch(()=>res.destroy());};
  const server=mode==='http1'?createServer({requestTimeout:18000,headersTimeout:5000,maxHeaderSize:16384},serve):
    h2.createServer({maxSessionMemory:6,settings:{maxConcurrentStreams:16}},serve);
  const upgrade=new WS.WebSocketServer({noServer:true,maxPayload:65536,perMessageDeflate:false});
  if(mode==='http1')server.on('upgrade',(req:IncomingMessage,s:Socket,head:Buffer)=>{
    if(!validPath(req.url)||!allowed(req.headers,port)||connections.size>=16||closed){s.destroy();return;}
    const path=req.url;
    if(upstream){try{upstream();}catch{s.destroy();return;}}
    upgrade.handleUpgrade(req,s,head,(client:any)=>{
      const start=performance.now();
      const {latencyMs,fault}=next();
      const close=()=>{if(!connections.delete(client))return;try{remote?.terminate();}catch{}try{client.terminate();}catch{}};
      connections.add(client);
      let remote:any,seen=0,pending=0;
      const record=(b:Buffer,binary:boolean,sent:boolean)=>{
        const frame={type:binary?'binary' as const:'text' as const,size:b.length};
        trace.append({method:'GET',status:fault==='drop'?0:101,protocol:'ws',ms:Math.round(performance.now()-start),
          requestBytes:sent?b.length:0,responseBytes:sent?0:b.length,sent:sent?[frame]:[],received:sent?[]:[frame]},path);
      };
      client.on('error',close);client.on('close',close);
      try{
        if(upstream){
          remote=new WS('ws://'+host+':'+upstream()+path,{followRedirects:false,perMessageDeflate:false,maxPayload:65536,handshakeTimeout:4000});
          remote.on('error',close);remote.on('close',close);
          remote.on('message',(b:Buffer,binary:boolean)=>{if(++seen>256||client.bufferedAmount>131072)return close();
            record(b,binary,false);client.send(b,{binary});});
        }
      }catch{close();return;}
      let queue=Promise.resolve();
      client.on('message',(b:Buffer,binary:boolean)=>{
        if(++seen>256||++pending>16)return close();
        queue=queue.then(async()=>{
          if(!connections.has(client))return;
          record(b,binary,true);
          if(fault==='drop'){close();return;}
          if(latencyMs)await delay(latencyMs,null,{signal:controller.signal});
          if(!connections.has(client))return;
          if(remote){
            if(remote.readyState===WS.CONNECTING)await once(remote,'open',{signal:AbortSignal.timeout(4200)});
            if(remote.readyState!==WS.OPEN||remote.bufferedAmount>131072)throw Error('本地测试连接不可用');
            remote.send(b,{binary});
          }else{
            const out=Buffer.from(fault==='malformed'?'{':JSON.stringify({ok:fault==='ok',status:fault,bytes:b.length}));
            record(out,false,false);client.send(out,{binary:false});
          }
        }).catch(close).finally(()=>{pending--;});
      });
    });
  });
  server.on('connection',(s:Socket)=>{
    sockets.add(s);s.once('close',()=>sockets.delete(s));s.on('error',()=>{});s.setTimeout(30000,()=>s.destroy());
  });
  server.maxConnections=24;
  server.listen(0,host);await once(server,'listening');
  const addr=server.address();if(!addr||typeof addr==='string')throw Error('无法在本机监听');
  port=addr.port;
  return {port,mode,mock:!upstream,live:()=>!closed,async close(){
    if(closed)return;closed=true;controller.abort();
    const done=new Promise<void>(resolve=>server.close(()=>resolve()));
    for(const c of connections)c.terminate();
    upgrade.close();for(const s of sockets)s.destroy();
    await done;
  }};
}
