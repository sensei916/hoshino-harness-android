import type {Context} from '../../node-host/src/platform.js';
import {CodexRuntime} from './runtime.js';
export const name='hoshino-codex-native';
export const inject=['androidBridge','agents','tools','attachments','mobilePolicy','mobileM2','hoshinoQuota','hoshinoUnified'];
declare module '@deepseek-ai/cordis'{interface Context{hoshinoCodex:CodexRuntime}}
export async function apply(ctx:Context){
  const native=new CodexRuntime(ctx);
  ctx.provide('hoshinoCodex',native);
  const kernel=ctx.hoshinoUnified;
  ctx.effect(()=>kernel.component('codex-native','executors','内置 Codex 0.180.0 · 自动融合',
    ['plugins/hoshino-codex-native/index.ts'],{status:()=>native.status()}));
  ctx.effect(()=>kernel.registerExecutor({id:'codex-native',kind:'native',title:'Codex 0.180.0',status:()=>native.status()}));
  ctx.on('agent/disposed',({agent})=>native.stop(agent.id));
  ctx.effect(()=>()=>native.dispose());
  await native.start();
}
