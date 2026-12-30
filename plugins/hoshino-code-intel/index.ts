import {parser,fileLanguage,symbolName,declaration} from './indexer.js';
import {registerGraph} from './worker.js';
import type {Context} from '../../node-host/src/platform.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import type {} from '../hoshino-unified/index.js';
import type {} from '../android-policy/index.js';
import type {} from '@deepseek-ai/dsh-working-directory';
import {scopedDir} from './workspace.js';
import {inspect,type Request,type IntelResult} from './intel.js';
import {transact,type Edit} from './patch.js';
import {relative,resolve} from 'node:path';
const syntax=Object.freeze({parser,fileLanguage,symbolName,declaration});
export interface CodeIntel{
 readonly syntax:typeof syntax;
 inspect(root:string,query:Request,signal?:AbortSignal):Promise<IntelResult>;
}
declare module '@deepseek-ai/cordis'{interface Context{hoshinoCodeIntel:CodeIntel}}
export const name='hoshino-code-intel';
export const inject=['tools','workingDirectory','mobilePolicy','androidBridge','hoshinoUnified'];
const output={schema:{type:'string'} as const,render:(_:unknown,value:string)=>[{type:'text' as const,text:value}]};
const pathParam={type:'string',description:'Relative subdirectory of the agent working directory; defaults to current directory'};
export function apply(ctx:Context){
 const workspace=ctx.androidBridge.bootstrap.workspace;
 const rootOf=async(exec:any,sub?:string)=>{
   if(!exec.agent)throw Error('Project tools require an active agent session');
   const cwd=await scopedDir(workspace,await ctx.workingDirectory.ensure(exec.agent,exec.signal));
   return scopedDir(cwd,resolve(cwd,sub||'.'));
 };
 registerGraph(ctx,rootOf);
 ctx.provide('hoshinoCodeIntel',{syntax,inspect:async(root,req,signal)=>inspect(await scopedDir(workspace,root),req,signal)});
 const off=ctx.hoshinoUnified.component('code-intel','executors','离线代码索引、类型诊断与事务补丁',['plugins/hoshino-code-intel/index.ts']);ctx.effect(()=>off);
 ctx.tools.register(defineTool({name:'apply_structured_patch',description:'Apply 1–16 exact edits to existing UTF-8 project files as one reviewable transaction. Requires current file_fingerprint SHA-256 for each file, exact before+after or unified diff; a stale/ambiguous hunk rejects the transaction. Changed files are rolled back on commit failure unless externally edited.',parameters:{project:pathParam,edits:{type:'array',required:true,items:{type:'object',additionalProperties:false,properties:{path:{type:'string',required:true},sha256:{type:'string',required:true},before:{type:'string'},after:{type:'string'},diff:{type:'string'}}}}},output,
 async execute(args:any,exec:any){
   const root=await rootOf(exec,args.project),id=String(exec.agent.id);
   const guard=async(file:string)=>{
     const pol=ctx.mobilePolicy.options.get(id);
     if(pol?.tier==='read-only'||pol?.planMode)throw Error('Read-only session');
     const allowed=await ctx.hoshinoUnified.hooks.pre({name:'edit',args:{file_path:file},sessionId:id,callId:exec.callId});
     if(allowed)throw Error(allowed.deny);
     const squad=(ctx as any).get?.('hoshinoSquadPolicy');if(squad?.locked?.(id))throw Error('This squad session has no file-write grant');
     if(squad?.assertWrite)await squad.assertWrite(id,file);
   };
   return JSON.stringify(await transact(root,args.edits as Edit[],guard,exec.signal));
 }} as any));
 const tool=(name:string,description:string,params:any,make:(a:any)=>Request)=>ctx.tools.register(defineTool({name,description,parameters:{project:pathParam,...params},output,async execute(a:any,e:any){return JSON.stringify(await inspect(await rootOf(e,a.project),make(a),e.signal));}} as any));
 tool('project_symbol_index','Project TypeScript/JavaScript language-service symbol search, go-to-definition or find references. For a position use 1-based source line/column.',{operation:{type:'string',required:true,enum:['symbols','definition','references']},query:{type:'string'},path:{type:'string'},line:{type:'number'},column:{type:'number'}},a=>({operation:a.operation,path:a.path,line:a.line,column:a.column,query:a.query}));
 tool('lsp_diagnostics','Offline TS/JS compiler diagnostics with file, line, column and error code. Unavailable languages/backends and budget limits are explicit, never interpreted as a green result.',{path:{type:'string',description:'Optional file in this project'}},a=>({operation:'diagnostics',path:a.path}));
 tool('repo_map_snapshot','Compact directory, typed module exports and literal registered HTTP routes without executing application code or loading compiler plugins.',{},()=>({operation:'map'}));
}
