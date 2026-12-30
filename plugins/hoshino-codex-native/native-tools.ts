import {discoveryName,discoveryTool,lookupResult} from './tool-catalog.js';
import {projectToolSchema} from '@deepseek-ai/dsh-tools';
import {createHash} from 'node:crypto';
import type {Context} from '../../node-host/src/platform.js';
import type {Json} from './responses-codec.js';
import type {} from '../hoshino-quota-router/index.js';

export function nativeTools(ctx:Context,sid:string){
  const agent=ctx.agents.get(sid as any);
  return ctx.tools.getAll(agent).map(def=>projectToolSchema(def,true)).filter(t=>
    /^[a-zA-Z0-9_.-]{1,96}$/.test(t.name)&&t.name!=='external_executor').map(t=>({
      name:t.name,description:t.description,inputSchema:t.parameters
    }));
}
export async function serveTool(ctx:Context,sid:string,request:Json,signal:AbortSignal,active:boolean,epoch:number) {
  const {method,params}=request;
  const tools=nativeTools(ctx,sid);
  const directory=!tools.some(t=>t.name===discoveryName);
  if(method==='tools/list')return {tools:directory?[...tools,discoveryTool]:tools};
  const name=params?.name;
  const agent=ctx.agents.get(sid as any);
  if(!active || !agent || method!=='tools/call'||!(directory&&name===discoveryName||tools.some(t=>t.name===name)))
    throw Error('工具不可用或会话已结束');
  signal.throwIfAborted();
  const args=params.arguments??{};
  if(!args || typeof args!=='object'||Array.isArray(args))throw Error('工具参数无效');
  if(directory&&name===discoveryName)return lookupResult(tools,args);
  const id=createHash('sha256').update(JSON.stringify([sid,epoch,request.id,name,args])).digest('hex');
  return ctx.hoshinoQuota.ledger.once(id,async()=>{
    const batch=await ctx.tools.execute({agent,signal,
      calls:[{type:'tool-call',id:id as any,name,arguments:JSON.stringify(args)}]});
    const result=batch.results[0]?.result;
    if(!result)throw Error('无工具结果');
    const content:Json[]=[];
    for(const block of result.content){
      if(block.type==='text')content.push({type:'text',text:block.text});
      if(block.type==='image'){
        const {ref,data}=await ctx.attachments.readImage(block.attachment,signal);
        content.push({type:'image',data:Buffer.from(data).toString('base64'),mimeType:ref.mediaType});
      }
    }
    if(!content.length)content.push({type:'text',text:JSON.stringify(result.value??null)});
    return {content,isError:!!result.isError};
  });
}
