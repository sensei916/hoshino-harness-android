import { createHash } from 'node:crypto';
import { normalize } from 'node:path';
import { VIRTUAL_SCREEN_TOOL } from './core.js';

export type Driver = '291' | 'A' | 'B';
export type Data = Record<string, any>;
export type Receipt = {
  id:string; tool:string; digest:string; steps:string[]; prefix:number; turn:number;
  state:'inflight'|'confirmed'|'unknown'|'unexecuted'; proof?:string; resource?:string;
};
export type State = {driver:Driver; explicit?:boolean; receipts:Map<string,Receipt>; open:Map<string,Receipt>; revision:number; epoch:number; thread?:string; fresh:boolean};
export interface Owner {
  proofFor?:Receipt; policyStep?:number; hint?:string; verifyId?:string; app?:string;
  sid:string; driver:Driver; turn:number; step:number; epoch:number; signal:AbortSignal;
  notified?:string; reminded?:string; stop:AbortController; proof?:string; pendingCheck?:string; retries:number; user:string; moving?:boolean;
  bCalls?:number; bFailedCalls?:number; bError?:string;
}
export const hash=(value:string)=>createHash('sha256').update(value).digest('hex');
export const digest=(value:unknown)=>hash(JSON.stringify(value,(_,v)=>v && typeof v==='object' && !Array.isArray(v)
  ? Object.fromEntries(Object.keys(v).sort().map(k=>[k,v[k]])) : v));
export const writes=/^(write|edit|apply_patch|ast_edit|bash|system_shell|share_text|share_file|clipboard_write|deliver_file|notification_post|phone_notification_act|phone_intent|phone_setting|phone_package_control|phone_tweak|phone_tweak_destructive|phone_firewall|phone_component_control)$/;
export const reads=/^phone_(observe|view|extract|query|screenshot|wait)$/;
function resourceOf(args:Data){
  const path=args.path??args.file_path;
  return typeof path==='string' && path ? digest(normalize(path)) : undefined;
}
export const appKey = (app:unknown) => typeof app==='string' && app.trim() ? digest(['app',app.trim()]) : undefined;
export function resource(name:string,args:Data,app?:string):string|undefined {
  if (/^(read|write|edit|apply_patch|ast_edit|file_fingerprint)$/.test(name)) return resourceOf(args);
  if (/^clipboard_(read|write)$/.test(name)) return digest(['clipboard']);
  if (name==='bash' && typeof args.command==='string' && !args.cwd) {
    // Only literal single-target forms. Never execute a command to infer its effects.
    const match=/^(?:(?:echo|printf) [^;&|<>$\x60\\"'\n]+ >>? *|cp (?:-- )?[\w./-]+ +)([\w./-]+)$/.exec(args.command.trim());
    return match ? resourceOf({path:match[1]}) : undefined;
  }
  if (name==='system_shell' && typeof args.command==='string') {
    const m=/^settings (?:put|delete|get) (global|secure|system) ([\w.-]+)(?: [\w.-]+)?$/.exec(args.command.trim());
    if(m)return digest(['settings',m[1],m[2]]);
  }
  if (VIRTUAL_SCREEN_TOOL.test(name)) {
    const last = Array.isArray(args.steps) ? args.steps.at(-1) : args;
    const expected=last?.expect?.app ?? (last?.action==='open_app'||name==='phone_launch_app'?last?.app:undefined);
    const pkg=typeof args.resource_id==='string' ? args.resource_id.split(':id/')[0] : undefined;
    return appKey(expected) ?? (args.resource_id?.includes?.(':id/') ? appKey(pkg) : undefined) ?? app;
  }
}
export function fingerprints(name:string,args:Data) {
  const step=(x:Data)=>{const {expect,...action}=x;return digest(action);};
  if(name==='phone_do_steps' && Array.isArray(args.steps))return args.steps.map(step);
  if(name==='phone_do_steps' && typeof args.script==='string'){
    if(args.script.startsWith('repeat_tap ')){
      const {target,count}=JSON.parse(args.script.slice(11));
      if(Number.isInteger(count)&&count>1&&count<=1000)return Array(count).fill(step({action:'tap',target}));
    }
    try{return args.script.trim().split(/\n/).map((line:string)=>{
      const [action,...rest]=line.trim().split(/\s+/);
      return step({...JSON.parse(rest.join(' ')||'{}'),action});
    });}catch{/* invalid script is handled by the tool */}
  }
  return [step({...args,action:name.replace(/^phone_/,'').replace('type_text','type')
    .replace('launch_app','open_app').replace('press_key','key').replace('clear_text','clear')})];
}
export function parse(result:Data):Data {
  if(typeof result.value==='object')return result.value??{};
  try{return JSON.parse(String(result.value).split('\n')[0]!);}catch{return {};}
}
