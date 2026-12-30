import {createHash} from 'node:crypto';
import type {Domain} from '../hoshino-delivery-gate/engine.js';
const matrix:Record<Domain,boolean>={web:true,api:true,script:true,android:true,'3d':true,media:true,cross_app:true,research:true};
const cleanPath=(p:string)=>{
  if(!p||p.split('/').some(x=>!x||x==='.'||x==='..'||/^(?:\.git|\.env(?:\..*)?|\.aws|\.gnupg|\.ssh|\.npmrc|\.netrc|local\.properties|secrets?|credentials(?:\.json)?|hoshino-isolated|.*\.(?:pem|key|p12|jks|keystore|pfx))$/i.test(x))
    ||/[\0-\x1f\\:*?[\]]/.test(p))throw Error('任务路径无效');
  return p;
};

export const digest=(value:string)=>createHash('sha256').update(value).digest('hex');
export type Point={commit:string|null;worktree?:string;display?:number;snapshot?:number;root:string;sequence:number};
export type Invocation={tool:string;args:Record<string,unknown>};
export type Step=Invocation & {
  alternate?:Invocation;expected:number;milestone?:string;
  expect?:{field:string;equals:string|number|boolean|null};
};
export type NodeSpec={
  id:string;title:string;after:string[];steps:Step[];domains:Domain[];outputs:string[];
  write:string[];display?:number;maxTokens:number;maxMs:number;
};
export type MissionPlan={title:string;nodes:NodeSpec[];contracts:string[];tests:string[];parallel:number};
export type Phase='READY'|'RUNNING'|'PASSED'|'PAUSED'|'BLOCKED_WITH_DIAGNOSTIC'|'CANCELLED'|'ROLLED_BACK'|'MERGED';
export const object=(v:unknown):v is Record<string,any>=>!!v&&typeof v==='object'&&!Array.isArray(v);
const checkString=(v:unknown,size:number,kind:string)=>{
  if(typeof v!=='string'||!v.trim()||v.length>size||/[\0-\x08\x0b\x0c\x0e-\x1f]/.test(v))throw Error(kind+'无效');
  return v.trim();
};
const limit=(v:unknown,def:number,lo:number,hi:number)=>{
  if(v===undefined)return def;
  if(!Number.isSafeInteger(v)||Number(v)<lo||Number(v)>hi)throw Error('预算、槽位或并发量超出可用范围');
  return Number(v);
};
const list=(v:unknown,n:number)=>{
  if(v===undefined)return [];
  if(!Array.isArray(v)||v.length>n)throw Error('列表项过多或格式不符');
  return v.map(x=>checkString(x,512,'条目'));
};
export function assertPublic(value:unknown,depth=0){
  if(depth>16)throw Error('任务参数层数过多');
  if(typeof value==='string'){
    if(/(?:bearer\s+[a-z0-9._~/-]{5,}|(?:sk|ghp)[-_][\w-]{12,}|-----BEGIN [\w ]*PRIVATE KEY|:\/\/[^/\s@]+:[^/\s@]+@|(?:token|api[_-]?key|secret|password|cookie|authorization)\s*[=:]\s*\S+)/i.test(value))
      throw Error('任务正文不能包含凭据，请使用系统中已配置的账户');
    return;
  }
  if(!value||typeof value!=='object')return;
  for(const [key,v] of Object.entries(value)){
    if(/^(?:__proto__|prototype|constructor|(?:access[_-]?|refresh[_-]?)?token|authorization|cookie|api[_-]?key|password|private[_-]?key|secret)$/i.test(key))
      throw Error('任务参数不能持久化凭据或特殊字段');
    assertPublic(v,depth+1);
  }
}
function invoke(v:unknown):Invocation{
  if(!object(v)||!object(v.args??{}))throw Error('任务步骤无效');
  const tool=checkString(v.tool,100,'工具名');
  if(!/^[A-Za-z_][\w.-]*$/.test(tool)||/^(?:mission_|overnight_|direct_mission)/.test(tool))throw Error('不允许递归派发任务');
  const args=structuredClone(v.args??{});
  if(tool==='agent')args.prompt=checkString(args.prompt,6000,'子任务说明');
  return {tool,args};
}
function step(v:unknown):Step{
  if(!object(v))throw Error('无效的任务步骤');
  const st:Step={...invoke(v),expected:limit(v.expected,1500,1,1000000)};
  if(v.alternate!==undefined)st.alternate=invoke(v.alternate);
  if(v.milestone!==undefined)st.milestone=checkString(v.milestone,96,'里程碑');
  if(v.expect!==undefined){
    const e=v.expect;
    if(!object(e)||typeof e.field!=='string'||!/^[a-zA-Z0-9_.-]{1,120}$/.test(e.field)||
        (!['string','number','boolean'].includes(typeof e.equals)&&e.equals!==null))
      throw Error('步骤验收条件无效');
    st.expect={field:e.field,equals:e.equals};
  }
  return st;
}
const key=(v:string)=>{if(!/^[a-zA-Z0-9][a-zA-Z0-9_-]{0,47}$/.test(v))throw Error('节点编号无效');return v;};
function node(v:any):NodeSpec{
  if(!object(v)||!Array.isArray(v.steps)||!v.steps.length||v.steps.length>80)throw Error('每个节点需包含 1 到 80 步');
  const domains=list(v.domains,8);
  if(domains.some(d=>!Object.hasOwn(matrix,d)))throw Error('交付验收域不存在');
  const id=key(checkString(v.id,48,'节点编号'));
  return {id,title:checkString(v.title??id,120,'任务名称'),after:[...new Set(list(v.after,64).map(key))],
    steps:v.steps.map(step),domains:[...new Set(domains)] as Domain[],outputs:list(v.outputs,48).map(cleanPath),
    write:list(v.write,24).map(cleanPath),maxTokens:limit(v.maxTokens,96000,1,10000000),
    maxMs:limit(v.maxMs,1800000,10,86400000),...(v.display!==undefined?{display:limit(v.display,1,1,9)}:{})};
}
export function decompose(goal:string){
  const tasks=checkString(goal,6000,'目标').split(/\n+(?:[-*•]|\d+[.)、])?\s*|(?:然后|接着|再接着)[，,]?\s*/u)
    .map(s=>s.trim()).filter(Boolean);
  return {title:tasks[0].slice(0,120),nodes:tasks.map((prompt,i)=>({id:'task'+(i+1),title:prompt.slice(0,100),
    after:i?['task'+i]:[],steps:[{tool:'agent',args:{prompt},milestone:'子任务完成'}]}))};
}
export function planOf(input:unknown):MissionPlan{
  const x=typeof input==='string'?decompose(input):input;
  if(!object(x)||!Array.isArray(x.nodes)||!x.nodes.length||x.nodes.length>64)throw Error('需要 1 到 64 个任务节点');
  assertPublic(x);
  if(Buffer.byteLength(JSON.stringify(x))>384000)throw Error('任务正文超过上限');
  const nodes:NodeSpec[]=x.nodes.map(node);
  const ids=new Set(nodes.map(n=>n.id));
  if(ids.size!==nodes.length||nodes.some(n=>n.after.some(id=>!ids.has(id))))throw Error('存在重复或未知节点');
  const placed=new Set<string>();
  while(placed.size<nodes.length){
    const ready=nodes.filter(n=>!placed.has(n.id)&&n.after.every(id=>placed.has(id)));
    if(!ready.length)throw Error('任务之间存在循环依赖');
    for(const n of ready)placed.add(n.id);
  }
  const tests=list(x.tests,24).map(cleanPath);
  if(tests.some(f=>!/\.(?:cjs|js|mjs)$/.test(f)))throw Error('交集测试需要工作区内的 Node 测试文件');
  if(nodes.some(n=>n.write.length)&&!tests.length)throw Error('并行写入需要指定合并前的交集测试');
  return {title:checkString(x.title,120,'任务标题'),nodes,contracts:list(x.contracts,24).map(cleanPath),tests,
    parallel:limit(x.parallel,2,1,3)};
}
export function meets(st:Step,value:unknown):boolean{
  if(!st.expect)return true;
  let x:any=value;
  for(const seg of st.expect.field.split('.')){
    if(!x||typeof x!=='object'||!Object.hasOwn(x,seg))return false;
    x=x[seg];
  }
  return x===st.expect.equals;
}
