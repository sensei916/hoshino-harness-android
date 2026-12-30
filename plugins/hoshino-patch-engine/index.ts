import {defineTool} from '@deepseek-ai/dsh-tools';
import {lstat,realpath} from 'node:fs/promises';
import {relative,resolve,isAbsolute,sep} from 'node:path';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../android-policy/index.js';
import type {} from '../hoshino-unified/index.js';
import {planAst} from './ast.js';

export const name='hoshino-patch-engine';
export const inject=['mobilePolicy','tools','hoshinoUnified','hoshinoCodeIntel'];
export async function checkAstTarget(cwd:string,target:string){
  const base=await realpath(cwd),p=resolve(base,target),path=relative(base,p);
  if(!path||isAbsolute(path)||path.split(sep).some(x=>!x||x==='..'||x==='.git'||x==='.hoshino')||await realpath(p)!==p)
    throw Error('只支持当前工程内的普通文件，不能通过链接编辑');
  const stat=await lstat(p);
  if(!stat.isFile()||stat.nlink!==1)throw Error('不支持链接或特殊文件');
  return p;
}
const makePlan=(ctx:Context)=>planAst.bind(null,ctx.hoshinoCodeIntel.syntax);
declare module '@deepseek-ai/cordis'{
  interface Context {hoshinoPatchEngine:{plan:ReturnType<typeof makePlan>;check:typeof checkAstTarget}}
}
export function apply(ctx:Context){
  ctx.provide('hoshinoPatchEngine',{plan:makePlan(ctx),check:checkAstTarget});
  ctx.effect(()=>ctx.hoshinoUnified.component('ast-edit','executors','语法树局部修改与提交前校验',
    ['plugins/hoshino-patch-engine/ast.ts']));
  ctx.tools.register(defineTool({
    name:'ast_edit',
    description:'Replace one named declaration (node) or its body. Use file_fingerprint first. Keep the same name and kind. Body includes braces when present. Indentation is relative. Rejects stale, ambiguous, malformed or multi-node edits.',
    parameters:{
      file_path:{type:'string',required:true},expected_sha256:{type:'string',required:true},
      symbol:{type:'string',required:true},scope:{type:'string',description:'Outer.Inner, empty for top-level'},
      line:{type:'integer',description:'1-based declaration start for overloads'},kind:{type:'string'},
      part:{type:'string',enum:['node','body']},replacement:{type:'string',required:true}
    },
    output:{schema:{type:'string'},render:(_:unknown,v:string)=>[{type:'text',text:v}]},
    async execute(args:any,e:any){return ctx.mobilePolicy.commitAst(e.token,e.signal,args.file_path);}
  } as any));
}
