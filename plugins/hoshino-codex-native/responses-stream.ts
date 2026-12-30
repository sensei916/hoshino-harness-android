import {once} from 'node:events';
import {normalizeContext} from '@earendil-works/pi-ai/utils/transcript';
import type {ServerResponse} from 'node:http';
import type {Provider} from '../../node-host/src/platform.js';
import type {Attempt} from '../hoshino-quota-router/failover.js';
import {requestContext,rid,responseUsage,toResponseItem,type Json} from './responses-codec.js';

export async function translated(p:Provider,modelId:string,key:string,r:Json,res:ServerResponse,signal:AbortSignal):Promise<Attempt>{
  const meta=requestContext(p,r,modelId);
  const adapter=await import('@earendil-works/pi-ai/api/'+meta.model.api);
  let status=200,headers:Headers|undefined;
  const options={apiKey:key,signal,maxRetries:0,timeoutMs:300000,
    maxTokens:Math.min(meta.model.maxTokens,r.max_output_tokens??meta.model.maxTokens),
    temperature:r.temperature,sessionId:r.prompt_cache_key,
    reasoning:meta.model.reasoning&&r.reasoning?.effort!=='none'?r.reasoning?.effort:undefined,
    onResponse:(info:any)=>{status=info.status??200;headers=new Headers(info.headers);}};
  // pi-ai 1.11 provider entrypoints only consume TranscriptContext. A raw Context
  // drops system instructions and tool declarations from every translated call.
  const events=adapter.streamSimple(meta.model,normalizeContext(meta.context),options)[Symbol.asyncIterator]();
  let first=await events.next();
  while(!first.done&&first.value.type==='start')first=await events.next();
  if(first.done||first.value.type==='error'){
    const e=first.value?.error;
    const code=Number(e?.error?.status??e?.status??String(e?.errorMessage).match(/\b(401|402|403|429|5\d\d)\b/)?.[1]);
    if(status<400)status=code>=400&&code<600?code:502;
    return {status,headers,commit:async()=>{res.writeHead(status,{'Content-Type':'application/json'}).end(
      JSON.stringify({error:{code:'provider_error',message:'模型未返回有效响应，状态码 '+status}}));}};
  }
  return {status,headers,discard:async()=>{await events.return?.();},commit:async()=>{
    const stream=r.stream!==false;
    if(stream)res.writeHead(200,{'Content-Type':'text/event-stream; charset=utf-8','Cache-Control':'no-store','X-Accel-Buffering':'no'});
    let seq=0;
    const emit=async(type:string,body:Json)=>{
      if(!stream)return;
      signal.throwIfAborted();
      const data={...body,type,sequence_number:seq++};
      if(!res.write('event: '+type+'\ndata: '+JSON.stringify(data)+'\n\n'))await once(res,'drain',{signal});
    };
    const response:Json={id:rid('resp'),object:'response',created_at:Math.floor(Date.now()/1000),status:'in_progress',model:modelId,output:[]};
    await emit('response.created',{response});
    await emit('response.in_progress',{response});
    const ids=new Map<number,string>(),opened=new Set<number>(),sent=new Set<number>();
    const ident=(i:number,type:string)=>{
      if(!ids.has(i))ids.set(i,rid(type==='text'?'msg':type==='thinking'?'rs':'fc'));
      return ids.get(i)!;
    };
    async function start(i:number,kind:'text'|'thinking'){
      if(opened.has(i))return;
      opened.add(i);
      const id=ident(i,kind),thinking=kind==='thinking';
      const item=thinking?{id,type:'reasoning',summary:[]}:{id,type:'message',role:'assistant',content:[],status:'in_progress'};
      await emit('response.output_item.added',{output_index:i,item});
      await emit(thinking?'response.reasoning_summary_part.added':'response.content_part.added',
        {item_id:id,output_index:i,...(thinking?{summary_index:0,part:{type:'summary_text',text:''}}:
          {content_index:0,part:{type:'output_text',text:'',annotations:[]}})});
    }
    async function finish(i:number,b:Json){
      const id=ident(i,b.type),item:any=toResponseItem(b,meta,id);
      const ref={item_id:id,output_index:i};
      if(b.type==='toolCall'){
        const custom=item.type==='custom_tool_call',field=custom?'input':'arguments';
        const prefix=custom?'response.custom_tool_call_input.':'response.function_call_arguments.';
        await emit('response.output_item.added',{output_index:i,item:{...item,status:'in_progress',[field]:''}});
        await emit(prefix+'delta',{...ref,delta:item[field]});
        await emit(prefix+'done',{...ref,[field]:item[field]});
      } else if(b.type==='thinking'){
        await start(i,'thinking');
        const data={...ref,summary_index:0};
        if(!sent.has(i))await emit('response.reasoning_summary_text.delta',{...data,delta:b.thinking});
        await emit('response.reasoning_summary_text.done',{...data,text:b.thinking});
        await emit('response.reasoning_summary_part.done',{...data,part:item.summary[0]});
      } else {
        await start(i,'text');
        const data={...ref,content_index:0};
        if(!sent.has(i))await emit('response.output_text.delta',{...data,delta:b.text});
        await emit('response.output_text.done',{...data,text:b.text});
        await emit('response.content_part.done',{...data,part:item.content[0]});
      }
      response.output[i]=item;
      await emit('response.output_item.done',{output_index:i,item});
    }
    let finished=false;
    for(let x=first; !x.done; x=await events.next()){
      const e=x.value,i=e.contentIndex;
      if(e.type==='error')break;
      if(e.type==='text_delta'||e.type==='thinking_delta'){
        const thought=e.type==='thinking_delta';
        await start(i,thought?'thinking':'text');sent.add(i);
        await emit(thought?'response.reasoning_summary_text.delta':'response.output_text.delta',
          {item_id:ids.get(i),output_index:i,...(thought?{summary_index:0}:{content_index:0}),delta:e.delta});
      } else if(e.type==='done'){
        for(const [idx,b] of e.message.content.entries())if(!response.output[idx])await finish(idx,b);
        response.usage=responseUsage(e.message.usage);
        response.status=e.reason==='length'?'incomplete':'completed';
        if(response.status==='incomplete')response.incomplete_details={reason:'max_output_tokens'};
        finished=true;break;
      }
    }
    if(!finished){response.status='failed';response.error={code:'stream_interrupted',message:'模型连接中断'};}
    if(stream){await emit('response.'+response.status,{response});res.end('data: [DONE]\n\n');}
    else res.writeHead(finished?200:502,{'Content-Type':'application/json'}).end(JSON.stringify(response));
  }};
}
