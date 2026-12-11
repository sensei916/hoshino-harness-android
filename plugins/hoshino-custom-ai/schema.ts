// One versioned, bounded document. Credentials, transcript, run history and private memory are never fields in a profile.
export const keys = ['identity','persona','skills','knowledge','memory','output'] as const;
export const groups = ['files','network','device','mcp','plugins'] as const;
export const levels = ['off','read','ask','auto'] as const;
export const efforts = ['off','low','medium','high','xhigh','max','ultra'] as const;
export type Group = typeof groups[number];
export type Level = typeof levels[number];
export type Ref = {providerId:string;modelId:string};
export type Layer = {key:typeof keys[number];enabled:boolean;locked:boolean;text:string};
export type Mount = {path:string;sha256:string};
export type Profile = {id:string;version:number;name:string;description:string;radar:number[];rules:string[];layers:Layer[];primary:Ref|null;fallback:Ref[];reasoning:typeof efforts[number];outputCap:number|null;encrypted:boolean;capabilities:Record<Group,Level>;isolated:boolean;mounts:Mount[];memory:'none'|'private'|'shared';triggerIds:string[];uiPreferences:string[]};
export function object(v:unknown):Record<string,unknown>{if(!v||typeof v!=='object'||Array.isArray(v))throw Error('应为结构化对象');return v as Record<string,unknown>;}
function only(o:Record<string,unknown>, allowed:readonly string[]){if(Object.keys(o).some(k=>!allowed.includes(k)))throw Error('配置含不支持的字段');}
export function string(v:unknown,max:number,min=0){if(typeof v!=='string'||v.length>max||v.trim().length<min||/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/u.test(v))throw Error('文本为空、超长或包含控制字符');return v;}
export function integer(v:unknown,min:number,max:number){if(!Number.isSafeInteger(v)||Number(v)<min||Number(v)>max)throw Error('参数超出范围');return Number(v);}
export function bool(v:unknown){if(typeof v!=='boolean')throw Error('应为开关值');return v;}
export function one<T extends string>(v:unknown,allowed:readonly T[]):T{if(typeof v!=='string'||!allowed.includes(v as T))throw Error('无效选项');return v as T;}
function list<T>(v:unknown,limit:number,parse:(x:unknown)=>T):T[]{if(!Array.isArray(v)||v.length>limit)throw Error('列表长度无效');return v.map(parse);}
const unique=(v:string[])=>{if(v.length!==new Set(v).size)throw Error('重复条目');return v;};
export function idOf(v:unknown){if(typeof v!=='string'||!/^[a-z][a-z0-9_-]{0,39}$/.test(v))throw Error('无效角色标识');return v;}
export function relativePath(v:unknown,allowEmpty=false){const p=string(v,512);if(allowEmpty&&!p)return '';if(!p||p.startsWith('/')||p.includes('\\')||p.includes(':')||p.split('/').some(s=>!s||s==='.'||s==='..'||s.startsWith('.')||/^(hoshino-isolated|node_modules)$/i.test(s)))throw Error('请选择工作区内的普通文件或目录');return p;}
const ref=(x:unknown):Ref=>{const r=object(x);only(r,['providerId','modelId']);return {providerId:string(r.providerId,160,1),modelId:string(r.modelId,256,1)};};
export const PATCHABLE=['name','description','radar','rules','layers','reasoning','uiPreferences'] as const;
export const cleanCaps=():Record<Group,Level>=>({files:'read',network:'off',device:'off',mcp:'off',plugins:'read'});
export function profile(v:unknown):Profile{
 const o=object(v);only(o,['id','version','name','description','radar','rules','layers','primary','fallback','reasoning','outputCap','encrypted','capabilities','isolated','mounts','memory','triggerIds','uiPreferences']);
 const radar=list(o.radar,6,x=>integer(x,0,100));if(radar.length!==6)throw Error('必须有六个人格维度');
 const layers=list(o.layers,6,x=>{const l=object(x);only(l,['key','enabled','locked','text']);return {key:one(l.key,keys),enabled:bool(l.enabled),locked:bool(l.locked),text:string(l.text,6000)};});
 if(layers.length!==6||new Set(layers.map(l=>l.key)).size!==6)throw Error('需要互异的六个图层');
 const c=object(o.capabilities);only(c,groups);const caps=cleanCaps();for(const k of groups)caps[k]=one(c[k],levels);
 const mounts=list(o.mounts,32,x=>{const m=object(x);only(m,['path','sha256']);if(typeof m.sha256!=='string'||!/^[0-9a-f]{64}$/u.test(m.sha256))throw Error('无效知识指纹');return{path:relativePath(m.path),sha256:m.sha256};});unique(mounts.map(x=>x.path));
 const primary=o.primary===null?null:ref(o.primary),fallback=list(o.fallback,2,ref);unique([...(primary?[primary]:[]),...fallback].map(x=>JSON.stringify(x)));
 return {id:idOf(o.id),version:integer(o.version,0,0x7fffffff),name:string(o.name,64,1).trim(),description:string(o.description,500),radar,rules:unique(list(o.rules,24,x=>string(x,180,1))),layers,primary,fallback,reasoning:one(o.reasoning,efforts),outputCap:o.outputCap===null?null:integer(o.outputCap,1,2_000_000),encrypted:bool(o.encrypted),capabilities:caps,isolated:bool(o.isolated),mounts,memory:one(o.memory,['none','private','shared']),triggerIds:unique(list(o.triggerIds,24,x=>string(x,96,1))),uiPreferences:unique(list(o.uiPreferences,24,x=>string(x,96,1)))};
}
function template(id:string,name:string,description:string,mission:string,radar:number[],output:string,pref:string[]):Profile{
 return {id,name,description,version:0,radar,rules:['先结论后细节','不确定必须标明假设'],layers:keys.map(key=>({key,enabled:true,locked:false,text:key==='identity'?mission:key==='output'?output:''})),primary:null,fallback:[],reasoning:'medium',outputCap:null,encrypted:true,capabilities:cleanCaps(),isolated:false,mounts:[],memory:'none',triggerIds:[],uiPreferences:pref};
}
export const templates=()=>[
 template('studio-editor','文字编辑','保留作者的语气，逐条解释关键改动。','你是一位中文责任编辑。先理解读者和作者的意图，再去掉赘词；保留自然的个人表达。',[35,37,20,30,48,74],'交付可直接使用的正文；重大改动另附简短对照。',['diff_review_card']),
 template('studio-reviewer','方案审阅','从证据、约束和代价出发作比较。','你的任务是审阅方案。区分事实、假设和验证办法，对不确定项明确标记。',[65,62,14,42,24,80],'必要时展示可筛选的方案对比；不要虚构评分。',['comparison_matrix','action_checklist']),
 template('studio-planner','行程规划','把时间、预算和体力限制放进可调整的行程。','从目的地、天数和预算出发，给出有余量且容易改动的行程。不要假装完成预订。',[60,31,52,58,71,38],'适合时用时间轴及可交互的预算分解。',['timeline_planner','interactive_calculator'])];
