import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/studio.js';
import {MediaTimeline} from './timeline.js';
import {probe} from './probe.js';
import {synth} from './foley.js';
import {compose} from './cut-compose.js';
import {qaGrid} from './qa-grid.js';
declare module '@deepseek-ai/cordis'{interface Context{hoshinoMediaTimeline:MediaTimeline;hoshinoFrameCheck:typeof qaGrid}}
export const name='hoshino-studio-media';
export const inject=['studioRuntime','androidBridge','tools','hoshinoUnified'];
export function apply(ctx:Context){
  ctx.provide('hoshinoFrameCheck',qaGrid);
  const rt=ctx.studioRuntime,required={type:'string',required:true};
  const timeline=new MediaTimeline(rt,ctx.androidBridge.bootstrap.workspace);
  ctx.provide('hoshinoMediaTimeline',timeline);
  ctx.effect(()=>()=>timeline.close());
  ctx.on('agent/disposed',({agent})=>timeline.stop(agent.id));
  ctx.effect(()=>ctx.hoshinoUnified.component('studio-media','executors','本地剪辑与视听质检',['plugins/hoshino-studio-media/index.ts']));
  rt.register(ctx,{name:'media_probe',description:'Read local video and audio streams, frame count, duration and tags.',
    parameters:{path:required},readOnly:true,run:(a,e,root)=>probe(rt,root,a.path,e.signal)});
  rt.register(ctx,{name:'media_foley',description:'Create an original, deterministic 48 kHz pulse and percussion WAV.',
    parameters:{out:required,duration:{type:'number',required:true},seed:{type:'number'}},
    run:(a,e,root)=>synth(rt,root,a.out,a.duration,a.seed)});
  rt.register(ctx,{name:'media_cut_compose',description:'Cut and join zero-based [start,end) frame ranges. Export H.264 BT.709, optional UTF-8 SRT and -14 LUFS AAC. Audio replaces the source soundtrack.',
    parameters:{path:required,out:required,segments:{type:'array',items:{type:'object',additionalProperties:false,properties:{start:{type:'number'},end:{type:'number'}}}},
      audio:{type:'string'},srt:{type:'string'},mute:{type:'boolean'},fps:{type:'number'}},
    run:(a,e,root)=>compose(rt,root,a,e.signal,e.agent.id)});
  rt.register(ctx,{name:'media_qa_frames',description:'Build a nine-frame JPEG (120KB limit). Measure black, freeze, silence, A/V drift, loudness and true peak.',
    parameters:{path:required,out:required},run:(a,e,root)=>qaGrid(rt,root,a.path,a.out,e.signal,e.agent.id)});
}
