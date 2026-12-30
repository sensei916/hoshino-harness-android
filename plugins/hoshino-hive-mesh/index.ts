import {randomUUID} from 'node:crypto';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-mesh/index.js';
import type {} from '../hoshino-unified/index.js';
import type {} from '../hoshino-unified/studio.js';
import type {} from '../hoshino-unified/timeline.js';
import type {} from '../hoshino-delivery-gate/index.js';
import {Coordinator} from './coordinator.js';
import {localWriter} from './local-writer.js';

export const name='hoshino-hive-mesh';
export const inject=['tools','agents','studioRuntime','hoshinoUnified','hoshinoSwarm','hoshinoPeers','hoshinoDeliveryGate','mobilePolicy','workingDirectory','hoshinoCodex'];
declare module '@deepseek-ai/cordis'{interface Context{hoshinoHive:Coordinator}}
export function apply(ctx:Context){
  const peers=ctx.hoshinoPeers,rt=ctx.studioRuntime;
  const coordinator=new Coordinator(ctx.hoshinoSwarm,{
    run:(q,s)=>q.peer?peers.writeLane(q.sid,q.root,q.peer,{
      base:q.base,owned:q.owned,contracts:q.contracts,operation:q.operation,goal:q.goal,core:q.core,model:q.model
    },s):localWriter(ctx,q,s),
    judge:(sid,root,tests,signal)=>ctx.hoshinoDeliveryGate.judge(sid,root,tests,signal),
    async audit(sid,root,target,signal){
      const craft=ctx.get('hoshinoCraft' as any) as any;
      if(!craft)throw Error('视觉验收服务未启动');
      return craft.score(sid,root,target,signal);
    }
  });
  ctx.provide('hoshinoHive',coordinator);
  ctx.effect(()=>ctx.hoshinoUnified.component('hive-mesh','mesh','多端私有协作、并行写入和分支评审',
    ['plugins/hoshino-hive-mesh/index.ts','plugins/hoshino-hive-mesh/coordinator.ts']));
  ctx.effect(()=>rt.onStop(sid=>coordinator.stop(sid)));
  ctx.effect(()=>()=>coordinator.stop());
  const text={type:'string'},required={...text,required:true};
  rt.register(ctx,{name:'hive_status',description:'列出用户已经配对的电脑和备用手机、最近探测的能力和屏号。不发起网络探测。',
    parameters:{},readOnly:true,run:()=>peers.status()});
  rt.register(ctx,{name:'hive_dispatch',description:'在用户已配对的自有电脑执行已启用的固定任务。渲染、浏览器和索引需要新的输出目录。',
    parameters:{id:required,task:{...required,enum:['status','verify','blender','transcode','chromium','gradle','cargo','cmake','index']},
      path:text,frames:{type:'number'},output:text},run:(a,e,root)=>peers.submit(e.agent.id,root,a.id,a,e.signal)});
  rt.register(ctx,{name:'hive_handset',description:'在已启用共享的备用手机上运行一个虚拟屏动作。仅发送明确的打开、点击、滑动或返回意图，屏号 4–9。不会回传屏幕内容。',
    parameters:{lane:{type:'integer',required:true},intent:required,operation_id:text},
    run:(a,e)=>peers.phone(e.agent.id,a.lane,a.intent,a.operation_id??randomUUID(),e.signal)});
  const params={lanes:{type:'json',required:true},tests:{type:'array',items:text,required:true},
    contracts:{type:'array',items:text},merge:{type:'boolean'}};
  const details=' lanes 是 2–3 个 {core:"dsh"|"codex",goal,owned:[相对目录],peer?:已配对设备编号,model?:模型}。tests 指定主项目已有的 Node 测试，contracts 是共享只读路径。默认通过后快进，merge=false 只保留工作副本。';
  rt.register(ctx,{name:'hive_split',description:'从相同提交开始，分配不交叉的独占写入目录，在临时副本上跑交集测试。'+details,
    parameters:params,run:(a,e,root)=>coordinator.run(e.agent.id,root,a,false,e.signal)});
  rt.register(ctx,{name:'hive_think',description:'从相同提交、相同目录分别完成候选。独立双轮测试与可选 visual 视觉约束全部通过后才评优。跨模型传 sameModel=false。'+details,
    parameters:{...params,sameModel:{type:'boolean'},visual:{type:'json'}},run:(a,e,root)=>coordinator.run(e.agent.id,root,a,true,e.signal)});
}
