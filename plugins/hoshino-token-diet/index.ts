import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/index.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import {join} from 'node:path';
import {brief,recall,digest,redact} from './rtk.js';
import {delta,handoff} from './delta.js';
import {bindMemo} from './memo-hooks.js';
import {DietMeter} from './measure.js';

export const name='hoshino-token-diet';
export const inject=['tools','androidBridge','hoshinoUnified'];
const eligible=/^(?:bash|shell|terminal|exec_command|system_shell|android_shell|run_tests|ffmpeg|adb|codex_shell|service_logs|terminal_read)$/;
class TokenDiet {
  constructor(readonly base:string){}
  delta=delta;handoff=handoff;redact=redact;
  readonly meter=new DietMeter();
  private measurements=new Map<string,{rawBytes:number;briefBytes:number;events:number;memoHits:number}>();
  directory(sid:string){return join(this.base,'logs',digest(sid));}
  status(sid:string){return {...(this.measurements.get(sid)??{rawBytes:0,briefBytes:0,events:0,memoHits:0})};}
  async pack(sid:string,text:string,exitCode:number,signal?:AbortSignal){
    const packed=await brief(this.directory(sid),text,exitCode,signal);
    this.record(sid,packed.bytes,Buffer.byteLength(packed.text),false);
    if(text.length<327680)this.meter.add(sid,redact(text),packed.text);
    return packed;
  }
  record(sid:string,raw:number,shown:number,ref:boolean){
    const row=this.status(sid);
    row.rawBytes+=raw;row.briefBytes+=shown;row.events++;if(ref)row.memoHits++;
    this.measurements.set(sid,row);
    if(this.measurements.size>256)this.measurements.delete(this.measurements.keys().next().value!);
  }
}
declare module '@deepseek-ai/cordis'{interface Context{hoshinoDiet:TokenDiet}}
export function apply(ctx:Context){
  const boot=ctx.androidBridge.bootstrap,service=new TokenDiet(boot.selfHome??join(boot.home,'hoshino'));
  ctx.provide('hoshinoDiet',service);
  bindMemo(ctx,service);
  ctx.effect(()=>ctx.hoshinoUnified.component('rtk-pipe','prefix','终端输出摘要与按需取回',
    ['plugins/hoshino-token-diet/index.ts'],{switch:['rtkPipe','压缩长日志并保留可回读的脱敏原文',true]}));
  ctx.tools.register(defineTool({
    name:'artifact_log_read',description:'Read a verified page of the redacted terminal log using artifact://log/<sha> from this session. Offset is in bytes.',
    parameters:{uri:{type:'string',required:true},offset:{type:'number'},bytes:{type:'number'}},
    output:{schema:{type:'string'},render:(_:unknown,v:string)=>[{type:'text',text:v}]},
    async execute(a:any,e:any){
      if(!e.agent)throw Error('需要活动会话');
      return JSON.stringify(await recall(service.directory(String(e.agent.id)),a.uri,a.offset,a.bytes));
    }
  } as any));
  ctx.on('tools/post-execute',async(e:any,r:any,next:()=>Promise<any>)=>{
    const decision=await next();
    if(!e.agent||!eligible.test(e.name)||!ctx.hoshinoUnified.switches.get('rtkPipe')||
       decision?.kind!=='accept'||Object.hasOwn(decision,'value'))return decision;
    const content=decision.content??r.content;
    if(!Array.isArray(content)||!content.length||content.some(b=>b.type!=='text'))return decision;
    const text=content.map(b=>b.text).join('\n');
    // Leave file reads, machine data and short interactive responses intact.
    if(text.length<1200||/^\s*[[{]/.test(text)||text.includes('artifact://log/'))return decision;
    const failed=r.isError||/\b(?:exit code[:= ]+[1-9]|BUILD FAILED|FAILURES!!!|[1-9]\d* failed)\b/i.test(text);
    try{
      const packed=await service.pack(String(e.agent.id),text,failed?1:0,e.signal);
      return {...decision,content:[{type:'text',text:packed.text}]};
    }catch{
      e.signal?.throwIfAborted();
      return {...decision,content:content.map(b=>({...b,text:redact(b.text)}))};
    }
  });
}
