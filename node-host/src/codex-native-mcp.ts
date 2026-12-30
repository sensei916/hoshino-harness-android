import {currentIdentity} from './runtime-identity.js';
import {createInterface} from 'node:readline';
import {once} from 'node:events';
const endpoint = new URL(process.env.HOSHINO_MCP_ENDPOINT ?? 'about:blank');
const secret = process.env.HOSHINO_MCP_TOKEN;
if(!secret || endpoint.protocol!=='http:' || endpoint.hostname!=='127.0.0.1' ||
    endpoint.username||endpoint.password||endpoint.pathname!=='/mcp')process.exit(2);
delete process.env.HOSHINO_MCP_TOKEN;
const active = new Map<string|number, AbortController>();
async function send(body:object){
  if(!process.stdout.write(JSON.stringify({jsonrpc:'2.0',...body})+'\n'))await once(process.stdout,'drain');
}
async function handle(line:string){
  let id:number|string|null=null;
  try{
    const msg=JSON.parse(line);
    id=msg.id??null;
    const {method,params={}}=msg;
    if(method==='notifications/cancelled'){active.get(params.requestId)?.abort();return;}
    if(id===null)return;
    if(method==='initialize')return send({id,result:{
      protocolVersion:['2024-11-05','2025-03-26','2025-06-18','2025-11-25'].includes(params.protocolVersion)?params.protocolVersion:'2025-06-18',
      capabilities:{tools:{listChanged:true}},serverInfo:{name:'hoshino_native',version:currentIdentity().info.appVersion}
    }});
    if(method==='ping')return send({id,result:{}});
    if(method!=='tools/list'&&method!=='tools/call')return send({id,error:{code:-32601,message:'Unsupported method'}});
    const controller=new AbortController();active.set(id,controller);
    const progressToken=params?._meta?.progressToken;
    const start=performance.now();
    const progress=()=>{if(progressToken!==undefined)void send({method:'notifications/progress',params:{
      progressToken,progress:Math.floor(performance.now()-start),message:'正在执行 '+String(params.name??'').slice(0,90)
    }});};
    progress();
    const timer=setInterval(progress,1000);
    try{
      const r=await fetch(endpoint,{method:'POST',redirect:'error',body:JSON.stringify({method,params,id}),
        signal:AbortSignal.any([controller.signal,AbortSignal.timeout(299000)]),
        headers:{Authorization:'Bearer '+secret,'Content-Type':'application/json'}});
      if(!r.ok)throw Error('MCP '+r.status);
      const result=await r.json();
      return send({id,result});
    }finally{clearInterval(timer);active.delete(id);}
  } catch {return send({id,error:{code:-32603,message:'本机工具请求失败或已中止'}});}
}
const rl=createInterface({input:process.stdin,crlfDelay:Infinity});
rl.on('line',line=>{void handle(line);});
rl.once('close',()=>{for(const c of active.values())c.abort();});
