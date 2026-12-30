import type {Context} from '../../node-host/src/platform.js';
import type {} from '@deepseek-ai/dsh-working-directory';
import type {} from '../hoshino-unified/index.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import {ToolResultMemo,memoAllowed} from './memo.js';
import {WorkspaceTrees} from './workspace-stamp.js';
import type {DietMeter} from './measure.js';

type Binder={meter:DietMeter;record:(sid:string,a:number,b:number,ref:boolean)=>void};
export function bindMemo(ctx:Context,service:Binder){
  const trees=new WorkspaceTrees(),memo=new ToolResultMemo();
  const rootOf=(agent:any)=>agent?.session&&(ctx.get('workingDirectory')?.get(agent.session)??agent.session.header.cwd);
  ctx.effect(()=>()=>{trees.invalidate();memo.forget();service.meter.close();});
  ctx.effect(()=>ctx.hoshinoUnified.component('tool-memo','prefix','相同读取结果只返回短引用',
    ['plugins/hoshino-token-diet/memo.ts'],{switch:['toolMemo','按工作区版本压缩会话内相同读结果',true]}));
  ctx.on('agent/disposed',({agent})=>memo.forget(String(agent.id)));
  ctx.on('session/event',(s:any,event:any)=>{
    if(event.type==='compaction/summary')memo.forget(String(s.id));
  });
  ctx.tools.register(defineTool({
    name:'tool_result_read',
    description:'Recover unchanged original text from this session. Accepts the digits or full UNCHANGED_REF line. Historical snapshot only.',
    parameters:{ref:{type:'string',required:true}},
    output:{schema:{type:'string'},render:(_:unknown,v:string)=>[{type:'text',text:v}]},
    async execute(a:any,e:any){
      const root=rootOf(e.agent);
      if(!root)throw Error('需要工作区和活动会话');
      const allowed=new Set(ctx.tools.getAll(e.agent).map(x=>x.name));
      return memo.recall(String(e.agent.id),root,a.ref,allowed);
    }
  } as any));
  ctx.on('tools/post-execute',async(e:any,r:any,next:()=>Promise<any>)=>{
    const decision=await next();
    if(!e.agent||r.isError||decision?.kind!=='accept'||Object.hasOwn(decision,'value')||
       !ctx.hoshinoUnified.switches.get('toolMemo'))return decision;
    try{
      const root=rootOf(e.agent);
      if(!root)return decision;
      if(/^(?:write|edit|apply_patch|ast_edit|apply_structured_patch|bash|exec|shell|artifact|isolated_workspace)$/.test(e.name)){
        trees.invalidate(root);return decision;
      }
      if(!memoAllowed(e.name))return decision;
      const blocks=decision.content??r.content;
      if(!Array.isArray(blocks)||blocks.length!==1||blocks[0].type!=='text')return decision;
      const body=blocks[0].text;
      if(typeof body!=='string'||body.length<160||body.length>262144)return decision;
      const sid=String(e.agent.id);
      const revision=await trees.revision(root);
      if(!revision||e.signal?.aborted)return decision;
      const text=memo.show(sid,root,e.name,e.arguments,revision,body);
      if(text===body)return decision;
      service.record(sid,Buffer.byteLength(body),Buffer.byteLength(text),true);
      service.meter.add(sid,body,text);
      return {...decision,content:[{type:'text',text}]};
    }catch{
      e.signal?.throwIfAborted();
      return decision;
    }
  });
}
