import {boundCall} from './pin-store.js';
export interface Origin {turn:number;seq:number;name:string}
type WireEvent={type:string;seq?:number;data?:{turn?:number;callId?:string;name?:string;message?:{toolCallId?:string}}};
/** Only observes genuine synchronous engine events in this process, never freeform arguments or replay. */
export class LiveOrigins{
 private active=new Map<string,Map<string,Origin>>();
 private static names=new Set(['render_interactive_ui','pin_interactive_ui']);
 observe(sid:string,e:WireEvent){
  if(typeof sid!=='string'||!sid||!e)return;const d=e.data??{};const bucket=this.active.get(sid);
  if(e.type==='turn/end'||e.type==='session/disposed'){this.active.delete(sid);return;}
  if(e.type==='tool/result'){const id=d.message?.toolCallId;if(id&&bucket?.get(id)?.turn===d.turn)bucket?.delete(id);if(bucket?.size===0)this.active.delete(sid);return;}
  if(e.type!=='tool/call'||typeof d.callId!=='string'||!LiveOrigins.names.has(d.name??'')||!Number.isSafeInteger(e.seq)||e.seq!<0||!Number.isSafeInteger(d.turn)||d.turn!<0)return;
  if(this.active.size>=512&&!bucket)return;const m=bucket??new Map<string,Origin>();if(m.size>=64)return;
  if(m.has(d.callId)){m.delete(d.callId);return;}m.set(d.callId,{seq:e.seq!,turn:d.turn!,name:d.name!});this.active.set(sid,m);
 }
 require(sid:unknown,cid:unknown,toolName:string){
  const where=boundCall(sid,cid);const row=this.active.get(where.sessionId)?.get(where.callId);
  if(!row||row.name!==toolName)throw Error('未找到当前轮次的实际工具调用。');
  return {...where,seq:row.seq,turn:row.turn};
 }
 clear(){this.active.clear();}
}
