import type {Context} from '../../node-host/src/platform.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import {type Call,type Approve,type Data,runSteps,render,parseStepScript,checkSteps,phoneError} from './steps.js';
import {lane} from './intent-route.js';
import {localVisionTools} from './hybrid.js';
import {studioTools} from './macro-studio.js';
import {MacroBank,decode,compile} from './macro-compiler.js';
type Register=(n:string,d:string,p:Data,run:(a:Data,e:any)=>Promise<string>,safe?:boolean)=>unknown;
export function liveTools(ctx:Context,call:Call,approve:Approve,noApproval:(sid:string)=>boolean,
    text:Register,canImage:(ctx:Context,e:any,strict?:boolean)=>Promise<boolean>){
  const macros=new MacroBank(),sid=(e:any)=>String(e.agent?.id??'');
  const display={type:'number',description:'屏号1–3，默认1'};
  const selected=(e:any,a:Data,macro=false):Call=>(method,b,signal)=>{
    const body={...b,lane:lane(a.lane),sessionId:sid(e)};
    return call(method,macro&&b.action==='steps'?{...body,program:compile(b.steps).program,steps:undefined}:body,signal);
  };
  const run=(e:any,a:Data,steps:Data[],macro=false)=>runSteps(selected(e,a,macro),approve,sid(e),steps,
    undefined,e.signal,undefined,noApproval(sid(e)));
  ctx.on('agent/disposed',({agent})=>macros.forget(agent.id));
  localVisionTools(ctx,call,approve,noApproval,text,async (context,exec)=>{
    try { return await canImage(context,exec,true); }
    catch { exec.signal?.throwIfAborted();return false; }
  });
  studioTools(ctx,call,noApproval,text);
  text('phone_display_pool','管理三路独立虚拟屏，禁止向主屏注入。',
    {operation:{type:'string',required:true,enum:['list','acquire','release']},lane:display},
    async(a,e)=>JSON.stringify(await call('phone',{action:'pool',operation:a.operation,lane:lane(a.lane),sessionId:sid(e)},e.signal)));
  text('phone_parallel','各屏并行运行不同脚本，同屏动作有序。',
    {tasks:{type:'array',required:true,items:{type:'object',additionalProperties:false,properties:{
      lane:{...display,required:true},script:{type:'string',required:true}}}}},async(a,e)=>{
      if(!Array.isArray(a.tasks)||a.tasks.length<1||a.tasks.length>3)throw Error('需要 1–3 组动作');
      const jobs=a.tasks.map((t:any)=>({lane:lane(t.lane),steps:parseStepScript(t.script)}));
      if(new Set(jobs.map((t:any)=>t.lane)).size!==jobs.length)throw Error('同一批不能重复占用一个屏幕');
      return JSON.stringify(await Promise.all(jobs.map(async(t:any)=>{
        try{return {lane:t.lane,receipt:render(await run(e,t,t.steps))};}
        catch{return {lane:t.lane,error:'该路未能完成，请检查屏幕再决定是否继续'};}
      })));
    },true);
  text('macro_compile','将操作脚本校验编译为会话私有宏。输入文字不入日志。',
    {script:{type:'string',required:true}},async(a,e)=>JSON.stringify(macros.remember(sid(e),parseStepScript(a.script))));
  text('macro_list','列出本会话自动和手工编译的宏。',{},
    async(_,e)=>JSON.stringify(macros.list(sid(e))),true);
  text('macro_replay','单次下发本地宏，步骤间不调模型。结果不明时禁止重放。',
    {id:{type:'string',required:true},lane:display},async(a,e)=>{
      const steps=decode(macros.get(sid(e),a.id).program);
      return render(await run(e,a,steps,true));
    });
  for(const op of ['start','stop','annotate']){
    text('live_screen_'+op,op==='annotate'?'在该虚拟屏画笔迹，坐标0–999。':
      op==='start'?'开启虚拟屏增量树和可选画面。':'停止该路并清除批注。',
      {lane:display,...(op==='annotate'?{points:{type:'array',required:true,items:{type:'number'}}}:{})},async(a,e)=>{
        const result=await call('phone',{action:'live',operation:op,lane:lane(a.lane),sessionId:sid(e),points:a.points},e.signal);
        if(!result.ok)throw Error(phoneError(result));return JSON.stringify(result);
      });
  }
  ctx.tools.register(defineTool({name:'live_screen_next',description:'下一帧语义树，视觉模型可附 JPEG。',
    parameters:{lane:display,image:{type:'boolean'},after:{type:'number'}},
    output:{schema:{type:'object',additionalProperties:false,properties:{text:{type:'string',required:true},image:{type:'string'}}},
      render:(_:unknown,r:any)=>[{type:'text',text:r.text},...(r.image?[{type:'image',attachment:JSON.parse(r.image)}]:[])]},
    async execute(a:any,e:any){
      const send=selected(e,a);
      const view=await send('phone',{action:'live',operation:'next',after:a.after},e.signal);
      if(!view.ok)throw Error(phoneError(view));
      const text=render(view);
      if(!a.image||view.secure||view.needs_user||!await canImage(ctx,e))return {text};
      const frame=await send('phone',{action:'screenshot',observation_id:view.observation_id,region_protocol:1},e.signal);
      if(!frame.ok||!frame.data||frame.unchanged_image)return {text};
      const attachment=await ctx.attachments.saveImage({data:Buffer.from(frame.data,'base64'),mediaType:'image/jpeg',name:'agent-frame.jpg'});
      return {text,image:JSON.stringify(attachment)};
    }
  } as any));
  return {
    remember(sessionId:string,steps:Data[],result:Data){
      if(result.completed&&!result.pending)try{const macro=macros.remember(sessionId,checkSteps(steps),true);if(macro)result.macro=macro;}catch{}
      return result;
    }
  };
}
