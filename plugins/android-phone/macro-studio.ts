import {open,realpath,link,unlink} from 'node:fs/promises';
import {constants} from 'node:fs';
import {dirname,join,resolve,relative,isAbsolute,sep} from 'node:path';
import {randomUUID} from 'node:crypto';
import type {} from '@deepseek-ai/dsh-working-directory';
import type {Context} from '../../node-host/src/platform.js';
import {type Call,type Data,phoneError} from './steps.js';
import {lane} from './intent-route.js';

type Register=(n:string,d:string,p:Data,run:(a:Data,e:any)=>Promise<string>,safe?:boolean)=>unknown;

async function macroPath(root:string,path:unknown){
  if(typeof path!=='string'||path.length>240||!path.endsWith('.hmacro.json')||/[\r\n\0\\]/.test(path))throw Error('请选择工作区内的 .hmacro.json 文件');
  const base=await realpath(root);
  const target=resolve(base,path);
  const rel=relative(base,target);
  if(!rel||isAbsolute(rel)||rel.split(sep).some(v=>v==='..'||v==='.git')||await realpath(dirname(target))!==dirname(target))
    throw Error('宏文件必须在当前工作区，且不可通过符号链接读写');
  return target;
}
export function envelope(s:unknown){
  if(typeof s!=='string'||Buffer.byteLength(s)>65536)throw Error('宏定义须为 64 KiB 以内的 JSON 文本');
  const v=JSON.parse(s);
  if(!v||v.format!=='hoshino.hmacro/1'||!Number.isInteger(v.lane)||v.lane<1||v.lane>3||
      typeof v.name!=='string'||!v.name.trim()||v.name.length>64||!Array.isArray(v.blocks)||v.blocks.length<1||v.blocks.length>24||
      Object.keys(v).some(k=>!['format','name','lane','blocks'].includes(k)))throw Error('请提供 hoshino.hmacro/1 格式的宏文件');
  const allowed=new Set(['id','next','steps','assert','when','then','else']);
  const verbs=new Set(['tap','long_press','scroll','swipe','back','open_app','wait']);
  for(const b of v.blocks){
    if(!b||typeof b!=='object'||Array.isArray(b)||Object.keys(b).some(k=>!allowed.has(k))||
      [b.steps,b.assert,b.when].filter(Boolean).length!==1||typeof b.id!=='string')throw Error('宏块格式错误');
    if(b.steps&&(!Array.isArray(b.steps)||b.steps.length<1||b.steps.length>20||b.steps.some((a:any)=>
      !a||!verbs.has(a.action)||a.text!=null||a.no_approval!=null||a.command!=null)))throw Error('可移植宏不能包含键入值、脚本或权限字段');
  }
  return JSON.stringify(v);
}
export async function readMacro(root:string,path:unknown){
  const f=await open(await macroPath(root,path),constants.O_RDONLY|constants.O_NOFOLLOW|constants.O_NONBLOCK);
  try{
    const attr=await f.stat();
    if(!attr.isFile()||attr.nlink!==1||attr.size>65536)throw Error('宏文件必须是小于等于 64 KiB 的普通文件');
    const b=Buffer.alloc(65537),read=await f.read(b,0,b.length,0);
    if(read.bytesRead!==attr.size)throw Error('读取时宏文件发生了变化');
    return envelope(new TextDecoder('utf8',{fatal:true}).decode(b.subarray(0,read.bytesRead)));
  } finally {await f.close();}
}

export async function exportMacro(root:string,path:unknown,content:unknown){
  const clean=envelope(content);
  const target=await macroPath(root,path),stage=join(dirname(target),'.hmacro-'+randomUUID()+'.tmp');
  const f=await open(stage,'wx',0o600);
  try{
    await f.writeFile(clean,'utf8');await f.sync();
    await link(stage,target); // atomic create only, never overwrite an existing macro
    return {ok:true,path,bytes:Buffer.byteLength(clean)};
  } finally {await f.close();await unlink(stage).catch(()=>undefined);}
}

export function studioTools(ctx:Context,call:Call,noApproval:(id:string)=>boolean,text:Register){
  const token={type:'string'},identity={id:token,revision:token};
  const ask=async(e:any,args:Data)=>{
    const id=String(e.agent?.id??'');
    if(!id)throw Error('宏操作需要绑定会话');
    const result=await call('phone',{...args,sessionId:id},e.signal);
    if(result.ok===false&&result.error)throw Error(phoneError(result));
    return result;
  };
  const list=async(e:any)=>await ask(e,{action:'macro_studio',operation:'list'});
  const verify=async(e:any,a:Data)=>{
    const index=await list(e);
    const m=index.macros?.find((row:Data)=>row.id===a.id);
    if(!m||!m.revision||m.revision!==a.revision)throw Error('当前会话找不到匹配的宏版本，请先列出宏');
    return m as Data;
  };
  text('macro_studio','管理当前会话的本地导航宏。import 用 path 或 content。导入默认不设触发器。run/export/delete 先 list 取得 id 与 revision。',
     {operation:{type:'string',required:true,enum:['list','import','export','run','delete']},...identity,path:token,content:token},async(a,e)=>{
       const workspace=await realpath(ctx.androidBridge.bootstrap.workspace);
       const cwd=e.agent?.session&&ctx.get('workingDirectory')?.get(e.agent.session);
       const root=cwd?await realpath(cwd):workspace;
       const rel=relative(workspace,root);
       if(isAbsolute(rel)||rel.split(sep).includes('..'))throw Error('请在当前应用工作区操作');
       if(a.operation==='list')return JSON.stringify(await list(e));
       if(a.operation==='import'){
         if(!!a.content===!!a.path)throw Error('宏内容和路径二选一');
         const content=a.path?await readMacro(root,a.path):envelope(a.content);
         return JSON.stringify(await ask(e,{action:'macro_studio',operation:'import',content}));
       }
       const m=await verify(e,a);
       if(a.operation==='run')return JSON.stringify(await ask(e,{action:'macro_run',id:m.id,revision:m.revision,
         lane:lane(m.lane),no_approval:noApproval(e.agent.id)}));
       if(a.operation==='export'){
         const r=await ask(e,{action:'macro_studio',operation:'export',id:m.id,revision:m.revision});
         if(r?.macro?.revision!==m.revision)throw Error('导出时宏版本已变化');
         return JSON.stringify(await exportMacro(root,a.path,r.content));
       }
       if(a.operation!=='delete')throw Error('未知宏操作');
       return JSON.stringify(await ask(e,{action:'macro_studio',operation:'delete',id:m.id,revision:m.revision}));
     });
  text('macro_trigger','查询状态或设置宏对应的本地事件。Cron 为五段数字，Wifi 为 SSID，Notice 需限定来源包名。通知与前台剪贴板规则可在手机宏编辑器启用，匹配内容永不作为宏参数。',
    {operation:{type:'string',enum:['list','set'],required:true},...identity,kind:{type:'string',
      enum:['Manual','Cron','Charging','Wifi','Notice','Clipboard']},filter:token,package:token,enabled:{type:'boolean'}},async(a,e)=>{
      if(a.operation==='list')return JSON.stringify(await list(e));
      if(a.operation!=='set')throw Error('未知事件操作');
      const m=await verify(e,a);
      if(!['Manual','Cron','Charging','Wifi','Notice','Clipboard'].includes(a.kind))throw Error('事件类型无效');
      return JSON.stringify(await ask(e,{action:'macro_studio',operation:'trigger',id:m.id,revision:m.revision,
        rule:{kind:a.kind,enabled:a.enabled===true,filter:String(a.filter??''),app:String(a.package??'')}}));
    });
}
