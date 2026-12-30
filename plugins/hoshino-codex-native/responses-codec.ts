import {modelTools} from './tool-catalog.js';
import {randomUUID} from 'node:crypto';
import type {Provider} from '../../node-host/src/platform.js';

export type Json=Record<string,any>;
const zeroCost={input:0,output:0,cacheRead:0,cacheWrite:0,total:0};
const usage={...zeroCost,totalTokens:0,cost:zeroCost};
const parts=(x:any)=>Array.isArray(x)?x:[{type:'input_text',text:String(x??'')}];
function inputBlock(p:Json) {
  if(p.type==='input_image'||p.type==='image_url'){
    const url=typeof p.image_url==='string'?p.image_url:p.image_url?.url;
    // Only decode images that the user has already supplied. Never fetch an embedded URL.
    const m=/^data:(image\/(?:jpeg|png|gif|webp));base64,([a-zA-Z0-9+/=\r\n]+)$/.exec(url);
    if(!m)throw Error('此模型需要内联图像');
    return {type:'image',mimeType:m[1],data:m[2]};
  }
  return {type:'text',text:String(p.text??p.refusal??'')};
}
export function endpoint(provider:Provider) {
  const url=new URL(provider.baseURL);
  if(!/^https?:$/.test(url.protocol)||url.username||url.password)throw Error('无效的模型服务地址');
  const root=url.pathname.replace(/\/+$/,'').replace(/\/(?:chat\/completions|responses|messages)$/,'');
  url.pathname=provider.type==='anthropic'?root.replace(/\/v1$/,''):root||
    (provider.type==='gemini-native'?'/v1beta':'/v1');
  return url.toString().replace(/\/$/,'');
}
export function requestContext(p:Provider,r:Json,modelId:string){
  const api=p.type==='anthropic'?'anthropic-messages':p.type==='gemini-native'?'google-generative-ai':'openai-completions';
  const meta=p.metadata?.models?.find(m=>m.id===modelId);
  const model={id:modelId,api,provider:p.id,name:modelId,baseUrl:endpoint(p),input:meta?.vision===false?['text']:['text','image'],
    cost:zeroCost,contextWindow:meta?.contextLength||128000,maxTokens:meta?.maxOutput||16384,
    reasoning:meta?.reasoning??!!r.reasoning?.effort,headers:p.headers,
    ...(api==='openai-completions'?{compat:{supportsStore:false,supportsDeveloperRole:false,maxTokensField:'max_tokens'}}:{})};
  const custom=new Set<string>(),names=new Map<string,string>(),namespaces=new Map<string,string>();
  const tools:any[]=[];
  function add(t:Json,namespace?:string){
    if(t.type==='namespace'){for(const tool of t.tools??[])add(tool,t.name);return;}
    if(!['function','custom'].includes(t.type)||!t.name)return;
    const name=namespace?namespace+'__'+t.name:t.name;
    if(namespace)namespaces.set(name,namespace);
    if(t.type==='custom')custom.add(name);
    tools.push({name,description:t.description??name,parameters:t.type==='custom'?
      {type:'object',properties:{input:{type:'string',description:'Raw input for '+name}},required:['input']}:
      t.parameters??{type:'object',properties:{}}});
  }
  for(const t of r.tools??[])add(t);
  const messages:any[]=[],system=[r.instructions??''];
  let pending:any[]=[];
  function assistant(content:Json[]){
    messages.push({role:'assistant',content:[...pending,...content],api,provider:p.id,model:modelId,
      usage,stopReason:content.some(b=>b.type==='toolCall')?'toolUse':'stop',timestamp:Date.now()});
    pending=[];
  }
  for(const item of typeof r.input==='string'?[{role:'user',content:r.input}]:r.input??[]){
    if(item.type==='reasoning'){
      for(const x of item.summary??[])if(x.text)pending.push({type:'thinking',thinking:x.text});
    } else if(['function_call','custom_tool_call'].includes(item.type)){
      const name=item.namespace?item.namespace+'__'+item.name:item.name;
      names.set(item.call_id,name);
      const call={type:'toolCall',id:item.call_id,name,arguments:item.type==='custom_tool_call'?{input:item.input}:
        typeof item.arguments==='string'?JSON.parse(item.arguments):item.arguments??{}};
      if(messages.at(-1)?.stopReason==='toolUse')messages.at(-1).content.push(call);
      else assistant([call]);
    } else if(['function_call_output','custom_tool_call_output'].includes(item.type)){
      messages.push({role:'toolResult',toolCallId:item.call_id,toolName:names.get(item.call_id)??'tool',
        content:parts(item.output).map(inputBlock),isError:false,timestamp:Date.now()});
    } else if(['system','developer'].includes(item.role))system.push(parts(item.content).map(x=>x.text).join('\n'));
    else if(item.role==='assistant')assistant(parts(item.content).map(inputBlock));
    else if(item.role==='user')messages.push({role:'user',content:parts(item.content).map(inputBlock),timestamp:Date.now()});
    else if(!['item_reference','compaction'].includes(item.type))throw Error('不支持的输入项');
  }
  const projected=modelTools(meta?.contextLength,tools,r.input);
  if(projected!==tools)system.push('Use mcp__hoshino_native__hoshino_find_tool to discover additional tools. Pass query and optional offset. The returned tools can be called directly on your next step.');
  return {model,context:{tools:projected,messages,systemPrompt:system.filter(Boolean).join('\n\n')},custom,namespaces};
}
export function toResponseItem(block:any,meta:ReturnType<typeof requestContext>,id:string){
  if(block.type==='toolCall'){
    const custom=meta.custom.has(block.name),namespace=meta.namespaces.get(block.name);
    return {id,type:custom?'custom_tool_call':'function_call',status:'completed',call_id:block.id,
      name:namespace?block.name.slice(namespace.length+2):block.name,...(namespace?{namespace}:{}),
      ...(custom?{input:String(block.arguments.input??'')}:{arguments:JSON.stringify(block.arguments)})};
  }
  if(block.type==='thinking')return {id,type:'reasoning',summary:[{type:'summary_text',text:block.thinking??''}]};
  return {id,type:'message',role:'assistant',status:'completed',content:[{type:'output_text',text:block.text,annotations:[]}]};
}
export function responseUsage(u:any){
  const input=(u?.input??0)+(u?.cacheRead??0)+(u?.cacheWrite??0),output=u?.output??0;
  return {input_tokens:input,output_tokens:output,total_tokens:input+output,
    input_tokens_details:{cached_tokens:u?.cacheRead??0},output_tokens_details:{reasoning_tokens:u?.reasoning??0}};
}
export const rid=(kind:string)=>kind+'_'+randomUUID().replaceAll('-','');
