export interface BoundCall {sessionId:string;callId:string}
export function boundCall(sessionId:unknown,callId:unknown):BoundCall {
 const ok=(s:unknown):s is string=>typeof s==='string'&&s.length>0&&s.length<=256&&!/[\x00-\x1f]/.test(s);
 if(!ok(sessionId)||!ok(callId))throw Error('交互卡片必须绑定当前会话与工具调用。');
 return {sessionId,callId};
}
/** The Android native sidecar owns cards, pin confirmations, and durable per-user state. */
export function offerPin(call:BoundCall,source:unknown) {
 return {op:'offerPin',...call,sourceCallId:boundCall(call.sessionId,source).callId};
}
