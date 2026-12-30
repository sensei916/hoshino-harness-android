import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/studio.js';
import type {} from '../hoshino-token-diet/index.js';
import type {} from '../hoshino-backend-debug/index.js';
import {NetLab} from './lab.js';

export const name='hoshino-net-lab';
export const inject=['tools','studioRuntime','hoshinoDiet','hoshinoBackend','hoshinoUnified'];
declare module '@deepseek-ai/cordis'{interface Context{hoshinoLab:NetLab}}
export function apply(ctx:Context){
  const rt=ctx.studioRuntime,lab=new NetLab(ctx.hoshinoBackend,ctx.hoshinoDiet.redact);
  ctx.provide('hoshinoLab',lab);
  ctx.effect(()=>ctx.hoshinoUnified.component('net-lab','executors','自有测试服务的本地协议检查与故障模拟',
    ['plugins/hoshino-net-lab/index.ts','plugins/hoshino-net-lab/trace.ts']));
  ctx.on('agent/disposed',({agent})=>{void lab.close(agent.id);});
  ctx.effect(()=>rt.onStop(sid=>{void lab.close(sid);}));
  ctx.effect(()=>()=>lab.close().then(()=>{}));
  const id={type:'string',required:true},text={type:'string'},mode={type:'string',enum:['http1','h2']};
  rt.register(ctx,{name:'netlab_status',description:'只查看本会话的本机调试端口和请求数。',parameters:{},
    readOnly:true,run:async(_,e)=>lab.status(e.agent.id)});
  rt.register(ctx,{name:'netlab_mock',description:'在本机随机回环端口创建临时测试服务。http1 含 WS，h2 含明文 gRPC。plan 为循环故障序列，例如 [{"fault":"429","latencyMs":40},{"fault":"ok"}]，支持 drop、502、503、malformed。只供自有测试客户端。',
    parameters:{mode,plan:{type:'json'}},run:(a,e)=>lab.start(e.agent.id,a.mode??'http1',a.plan??[{fault:'ok'}],undefined,e.signal)});
  rt.register(ctx,{name:'netlab_listen',description:'显式绑定本会话新回环测试端口，仅转发到已启动的 service_launch 服务编号或 netlab_mock 编号。测试客户端须主动使用返回的地址。不能接入系统代理、外部地址或认证会话。',
    parameters:{mode,mock:text,service:text},run:(a,e)=>lab.start(e.agent.id,a.mode??'http1',[{fault:'ok'}],a,e.signal)});
  rt.register(ctx,{name:'netlab_report',description:'返回结构化 OpenAPI 3.1、合成 curl 与 service_probe 样例。仅保留常用字段类型、状态、帧长度及时延。details=0 省略样本详情。',
    parameters:{id,details:{type:'integer'}},readOnly:true,run:async(a,e)=>lab.report(e.agent.id,a.id,a.details)});
  rt.register(ctx,{name:'netlab_replay',description:'将编号 n 的结构样本重放到同协议本机会话模拟器 mock。不留存或复用原始负载、请求头或账号。',
    parameters:{id,n:{type:'integer',required:true},mock:id},run:(a,e)=>lab.replay(e.agent.id,a.id,a.n,a.mock,e.signal)});
  rt.register(ctx,{name:'netlab_close',description:'关闭指定调试端口以及依赖它的转发入口并释放结构记录。',
    parameters:{id},run:(a,e)=>lab.close(e.agent.id,a.id)});
}
