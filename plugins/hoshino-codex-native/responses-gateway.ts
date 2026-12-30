import {createServer,type IncomingMessage,type ServerResponse} from 'node:http';
import {timingSafeEqual,randomBytes} from 'node:crypto';
import {once} from 'node:events';
import {zstdDecompressSync,gunzipSync} from 'node:zlib';
import {Readable} from 'node:stream';
import {pipeline} from 'node:stream/promises';
import type {Provider} from '../../node-host/src/platform.js';
import type {QuotaRouter} from '../hoshino-quota-router/index.js';
import {translated} from './responses-stream.js';
import {endpoint,type Json} from './responses-codec.js';

export interface Binding {
  model:string;provider:string;providers:Provider[];
  signal?:AbortSignal;
  prepare?:(body:Json,signal:AbortSignal)=>Promise<void>;
  key:(p:Provider,fresh?:boolean)=>Promise<string>;
  mcp:(msg:Json,signal:AbortSignal)=>Promise<unknown>;
}
const maxBytes=32*1024*1024;
async function body(req:IncomingMessage){
  const chunks=[];let size=0;
  for await(const data of req){
    if((size+=data.length)>maxBytes)throw Error('请求体过大');
    chunks.push(data);
  }
  let raw:Buffer=Buffer.concat(chunks);
  const encoding=req.headers['content-encoding'];
  if(encoding==='zstd')raw=zstdDecompressSync(raw,{maxOutputLength:maxBytes});
  else if(encoding==='gzip')raw=gunzipSync(raw,{maxOutputLength:maxBytes});
  else if(encoding&&encoding!=='identity')throw Error('不支持的压缩格式');
  return JSON.parse(raw.toString('utf8'));
}
function encoded(res:ServerResponse,status:number,value:unknown){
  if(!res.headersSent)res.writeHead(status,{'Content-Type':'application/json','Cache-Control':'no-store'});
  res.end(JSON.stringify(value));
}
function authorized(req:IncomingMessage,key:string){
  const a=Buffer.from(req.headers.authorization??''),b=Buffer.from('Bearer '+key);
  return a.length===b.length&&timingSafeEqual(a,b);
}
function catalog(b:Binding){
  const p=b.providers.find(p=>p.id===b.provider.replace(/--responses$/,''));
  return {models:(p?.models??[b.model]).map((slug,i)=>{
    const meta=p?.metadata?.models?.find(x=>x.id===slug);
    return {slug,display_name:slug,description:'Hoshino · '+slug,priority:i,
      default_reasoning_level:'medium',supported_reasoning_levels:['low','medium','high','xhigh'].map(effort=>({effort,description:effort})),
      shell_type:'shell_command',visibility:'list',supported_in_api:true,base_instructions:'Use the current workspace and its project instructions.',
      supports_reasoning_summaries:true,supports_verbosity:true,default_reasoning_summary:'auto',
      truncation_policy:{mode:'tokens',limit:12000},supports_parallel_tool_calls:true,
      context_window:meta?.contextLength??128000,experimental_supported_tools:[],
      input_modalities:meta?.vision===false?['text']:['text','image'],apply_patch_tool_type:'function',
      supports_search_tool:false};
  })};
}
export class ResponsesGateway {
  readonly token=randomBytes(32).toString('hex');
  readonly mcpToken=randomBytes(32).toString('hex');
  private server=createServer((req,res)=>{void this.handle(req,res);});
  binding?:Binding;
  port=0;
  stats={requests:0,mcpCalls:0,models:0};
  constructor(readonly quota:QuotaRouter){}
  async listen(){
    this.server.listen(0,'127.0.0.1');
    await once(this.server,'listening');
    const address=this.server.address();
    if(!address||typeof address==='string')throw Error('无法启动本机网关');
    this.port=address.port;return this.port;
  }
  close(){this.binding=undefined;this.server.close();this.server.closeAllConnections();}
  get base(){return 'http://127.0.0.1:'+this.port;}
  private async handle(req:IncomingMessage,res:ServerResponse){
    const cancel=new AbortController();
    res.once('close',()=>{if(!res.writableFinished)cancel.abort();});
    try{
      const path=req.url?.split('?')[0]??'';
      const mcp=path==='/mcp';
      if(req.headers.origin||!authorized(req,mcp?this.mcpToken:this.token)){
        encoded(res,401,{error:'unauthorized'});return;
      }
      const b=this.binding;
      if(!b){encoded(res,503,{error:'offline'});return;}
      const signal=AbortSignal.any([cancel.signal,...(b.signal?[b.signal]:[])]);
      if(req.method==='GET'&&['/codex-v1/models.json','/codex-v1/models'].includes(path)){
        this.stats.models++;encoded(res,200,catalog(b));return;
      }
      if(req.method!=='POST'||(!mcp&&path!=='/codex-v1/responses')){encoded(res,404,{});return;}
      const request:Json=await body(req);
      signal.throwIfAborted();
      if(mcp){
        if(request.method==='tools/call')this.stats.mcpCalls++;
        encoded(res,200,await b.mcp(request,signal));return;
      }
      this.stats.requests++;
      const primary=b.provider.replace(/--responses$/,'');
      const model=b.model;
      request.model=model;
      await b.prepare?.(request,signal);
      await this.quota.dispatch(b.providers,primary,model,async p=>{
        const key=await b.key(p,false);
        if(!['openai-codex','openai-responses'].includes(p.type)&&!b.provider.endsWith('--responses'))
          return translated(p,model,key,request,res,signal);
        const headers=new Headers(p.headers);
        headers.set('Content-Type','application/json');
        if(key)headers.set('Authorization','Bearer '+key);
        headers.set('Accept',request.stream===false?'application/json':'text/event-stream');
        const payload=JSON.stringify(request);
        const send=()=>fetch(endpoint(p)+'/responses',{method:'POST',body:payload,headers,signal,redirect:'error'});
        let upstream=await send();
        // Only retry an explicit sign-in rejection, before sending a single byte downstream.
        if(p.type==='openai-codex'&&upstream.status===401){
          await upstream.body?.cancel();signal.throwIfAborted();
          const refreshed=await b.key(p,true);
          if(!refreshed)throw Object.assign(Error('登录过期'),{status:401});
          headers.set('Authorization','Bearer '+refreshed);
          upstream=await send();
        }
        return {status:upstream.status,headers:upstream.headers,discard:async()=>{await upstream.body?.cancel();},
          commit:async()=>{
            if(!upstream.ok){await upstream.body?.cancel();encoded(res,upstream.status,{error:{message:'模型服务返回 '+upstream.status}});return;}
            res.writeHead(upstream.status,{'Content-Type':upstream.headers.get('content-type')??'text/event-stream','Cache-Control':'no-store'});
            if(upstream.body)await pipeline(Readable.fromWeb(upstream.body as any),res,{signal});
            else res.end();
          }};
      },signal);
    }catch(e:any){
      if(res.headersSent){res.destroy();return;}
      const status=Number(e?.status);
      encoded(res,status>=400&&status<600?status:e instanceof SyntaxError?400:502,
        {error:{message:'本机中转失败，请检查模型、配额或连接'}});
    }
  }
}
