import type {Context} from '../../node-host/src/platform.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import {componentFormat} from './schema.js';
import {validateSurface} from './validator.js';
import {offerPin} from './pin-store.js';
import {LiveOrigins} from './live-origin.js';
import {promptHint,surfaceOffer} from './prompt-hint.js';
export const name='hoshino-intelligent-ui';
export const inject=['tools','androidBridge'];
const output={schema:{type:'string'} as const,render:(_:unknown,value:string)=>[{type:'text' as const,text:value}]};
declare module '@deepseek-ai/cordis' {
 interface Context { hoshinoSurfaceOffer: typeof surfaceOffer }
}
export function apply(ctx:Context){
 ctx.provide('hoshinoSurfaceOffer',surfaceOffer);
 const origins=new LiveOrigins();
 ctx.on('session/event',(session,event)=>origins.observe(session.id,event as Parameters<LiveOrigins['observe']>[1]));
 ctx.effect(()=>()=>origins.clear());
 ctx.tools.register(defineTool({name:'render_interactive_ui',description:promptHint+' '+componentFormat,parameters:{
  engine:{type:'string',enum:['native','sandbox_html'],required:true},
  ui_spec:{type:'object',additionalProperties:true,properties:{
    json:{type:'string',description:'Portable representation: the complete v1 surface DSL serialized as a JSON string. Preferred on strict model providers.'}
  },required:true,description:'Pass {json: "<surface JSON>"} or the native v1 surface object directly, including a readable fallback.'}
 },output,async execute(args,exec){const result=validateSurface(args.ui_spec,args.engine);
   if(!result.ok)return result.markdown;
   try{const who=origins.require(exec.agent?.id,exec.callId,'render_interactive_ui');const ack=await ctx.androidBridge.call<{rendered?:boolean;callId?:string}>('intelligent-ui',{op:'render',...who,spec:result.spec},exec.signal);
    if(ack?.rendered!==true||ack.callId!==who.callId)throw Error('unconfirmed');
    return '交互卡片：'+String(result.spec.title)+'\n'+String(result.spec.fallback||'可在此消息内操作。')+'\n卡片引用：'+who.callId;
   }catch{return String(result.spec.fallback||result.spec.title)+'\n（交互视图暂不可用，已显示文字。）';}
 }}));
 ctx.tools.register(defineTool({name:'pin_interactive_ui',description:'Offer the user a native confirmation to pin an existing card in this conversation. Does not automatically pin.',parameters:{source_call_id:{type:'string',required:true,description:'Original render_interactive_ui result reference.'}},output,async execute(args,exec){
  const req=offerPin(origins.require(exec.agent?.id,exec.callId,'pin_interactive_ui'),args.source_call_id);
  const ack=await ctx.androidBridge.call<{offered?:boolean}>('intelligent-ui',req,exec.signal);if(ack?.offered!==true)throw Error('请求未被确认');return '已提供钉选入口；仅用户点选后会保存。';
 }}));
}
