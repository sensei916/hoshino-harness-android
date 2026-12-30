import {normalizeDialect,controls,allowedFields} from './native-v2.js';
import {evaluateFormula} from './evaluator.js';
import {actionTypes,idPattern,widgetTypes,type ObjectValue as Obj} from './schema.js';
export const surfaceLimit=48*1024;
// Actual CSP uses a cryptographic per-load nonce for bundled scripts; see MiniSandbox.csp on Android.
export const offlineDirectives=["connect-src 'none'","img-src 'none'","frame-src 'none'","worker-src 'none'","form-action 'none'","base-uri 'none'"] as const;
const bad=()=>{throw Error('invalid surface');};
const obj=(v:unknown):Obj=>v!==null&&typeof v==='object'&&!Array.isArray(v)?v as Obj:bad();
const str=(v:unknown,n=100,blank=false):string=>typeof v==='string' && (blank||v.trim()) && v.length<=n?v:bad();
const arr=(v:unknown,n=32,empty=false):unknown[]=>Array.isArray(v)&&(v.length||empty)&&v.length<=n?v:bad();
const unique=(a:string[])=>{if(new Set(a).size!==a.length)bad();};
const pick=(v:unknown,a:readonly string[]):string=>typeof v==='string'&&a.includes(v)?v:bad();
const id=(v:unknown):string=>typeof v==='string'&&idPattern.test(v)?v:bad();
const num=(v:unknown,min=-1e12,max=1e12):number=>typeof v==='number'&&Number.isFinite(v)&&v>=min&&v<=max?v:bad();
const fields=(o:Obj,allowed:string)=>{for(const k of Object.keys(o))if(!allowed.split(' ').includes(k))bad();};
function bounds(o:Obj){const lo=num(o.min),hi=num(o.max);if(hi<=lo)bad();num(o.value??lo,lo,hi);if(o.step!=null)num(o.step,1e-9,hi-lo);}
function item(raw:unknown,t:string):Obj {
 const x=obj(raw);id(x.id);str(x.label,120);if(x.detail!==undefined)str(x.detail,1800,true);
 const base='id label detail ';let more='';
 switch(t){
  case 'comparison_matrix':more='cells';arr(x.cells,12).forEach(c=>str(c,400,true));break;
  case 'interactive_calculator':more='control min max step value options';pick(x.control??'slider',['slider','stepper','select']);bounds(x);if(x.control==='select'){const options=arr(x.options,16);options.forEach(v=>num(v,num(x.min),num(x.max)));if(x.value!=null&&!options.includes(x.value))bad();}else if(x.options!=null)bad();break;
  case 'hotspot_diagram':more='x y';num(x.x,0,100);num(x.y,0,100);break;
  case 'timeline_planner':more='start duration lane';num(x.start,0,1e8);num(x.duration,1e-6,1e8);str(x.lane??'1',60);break;
  case 'data_chart':more='value unit';num(x.value);if(x.unit!==undefined)str(x.unit,25,true);break;
  case 'structured_form':{more='control options min max step value';const k=pick(x.control,['toggle','text','single','multi','slider']);if(k==='single'||k==='multi'){const opts=arr(x.options,16).map(v=>str(v,100));unique(opts);if(x.value!==undefined){if(k==='single')pick(x.value,opts);else arr(x.value,16,true).forEach(o=>pick(o,opts));}}else if(k==='slider')bounds(x);else if(k==='toggle'&&x.value!==undefined&&typeof x.value!=='boolean')bad();else if(k==='text'&&x.value!==undefined)str(x.value,1000,true);break;}
  case 'diff_review_card':more='before after';str(x.before,1600,true);str(x.after,1600,true);break;
  case 'kpi_strip':case 'callout_grid':more='value unit';if(typeof x.value==='number')num(x.value);else str(x.value??'',300,true);if(x.unit!==undefined)str(x.unit,25,true);break;
  default:more=controls.has(t)?allowedFields(t,x):'';
 }
 fields(x,base+more);return x;
}
function widget(raw:unknown):Obj {
 const w=obj(raw);id(w.id);str(w.title,120);const t=pick(w.type,widgetTypes);const items=arr(w.items).map(v=>item(v,t));unique(items.map(x=>id(x.id)));let extra='';
 if(t==='single_choice'&&items.filter(r=>r.value===true).length>1)bad();
 if(t==='interactive_calculator'){extra='outputs';const vars=Object.fromEntries(items.map(x=>[id(x.id),num(x.value??x.min)]));arr(w.outputs,8).forEach(o=>{const y=obj(o);fields(y,'label formula unit');str(y.label,80);if(y.unit!==undefined)str(y.unit,25,true);evaluateFormula(str(y.formula,256),vars);});}
 if(t==='data_chart'){extra='chart';pick(w.chart??'line',['line','bar','radar','ring']);if(w.chart==='ring'&&items.some(i=>Number(i.value)<0))bad();}
 if(t==='comparison_matrix'){extra='columns';const columns=arr(w.columns,12);columns.forEach(c=>str(c,80));if(items.some(i=>(i.cells as unknown[]).length!==columns.length))bad();}
 if(t==='hotspot_diagram'){extra='paths';if(w.paths!==undefined)arr(w.paths,24,true).forEach(p=>{const s=str(p,1400);if(!/^[Mm][MmZzLlHhVvCcSsQqTtAa0-9.+, eE\-\s]*$/.test(s))bad();});}
 fields(w,'id title type items '+extra);return w;
}
export type Validated = {ok:true,spec:Obj}|{ok:false,markdown:string};
export function validateSurface(raw:unknown,engine:unknown):Validated{
 let title='交互卡片',fallback='';
 try{
  let data=raw;
  if(data&&typeof data==='object'&&!Array.isArray(data)&&Object.keys(data).length===1&&typeof (data as Obj).json==='string')data=(data as Obj).json;
  if(typeof data==='string'){if(Buffer.byteLength(data)>surfaceLimit)bad();let s=data.trim().replace(/^```(?:json)?\s*([\s\S]*?)\s*```$/i,'$1');data=JSON.parse(s);}
  if(Buffer.byteLength(JSON.stringify(data??null))>surfaceLimit)bad();
  const o=obj(engine==='native'?normalizeDialect(data):data);if(Buffer.byteLength(JSON.stringify(o))>surfaceLimit)bad();title=str(o.title,120);if(o.fallback!==undefined)fallback=str(o.fallback,3200,true);
  if(o.v!==undefined&&o.v!==1)bad();if(o.engine!==undefined&&o.engine!==engine)bad();pick(engine,['native','sandbox_html']);const acts=arr(o.actions??[],8,true).map(a=>{
   const x=obj(a);fields(x,'id label kind payload');const key=id(x.id);str(x.label,96);pick(x.kind,actionTypes);
   const payload=obj(x.payload??{});if(Buffer.byteLength(JSON.stringify(payload))>4096||Object.keys(payload).length>16)bad();
   // All model-originated payloads are data only, never platform capabilities.
   if(x.kind==='request_tool_execution'){if(payload.tool==='audio_master_switch_profile'){fields(payload,'tool profile');pick(payload.profile,['flat','quiet','soft']);}else{fields(payload,'tool');pick(payload.tool,['phone_status','audio_master_status']);}}
   if(x.kind==='propose_custom_ai_patch'){fields(payload,'profileId proposalId');for(const ref of [payload.profileId,payload.proposalId])if(typeof ref!=='string'||!/^[a-zA-Z0-9_-]{1,96}$/.test(ref))bad();}
   if(x.kind==='local_compute'){fields(payload,'key value');if(payload.key!==undefined)id(payload.key);}
   return key;
  });unique(acts);
  if(engine==='native'){fields(o,'v engine title fallback layout widgets actions');pick(o.layout??'stack',['stack','grid']);const w=arr(o.widgets,12).map(widget);unique(w.map(x=>id(x.id)));}
  else {fields(o,'v engine title fallback html actions');if(!safeMiniSource(str(o.html,32768)))bad();}
  return {ok:true,spec:{...o,v:1,engine}};
 }catch{return {ok:false,markdown:[title,fallback||'此内容无法安全显示为交互卡片，请以普通文字继续。'].join('\n\n')};}
}

/** Reject resource-bearing HTML early. This conservative screen is not an execution boundary:
 * Android never inserts this markup as a page and parses all model JS via an offline AST interpreter. */
export function safeMiniSource(html:string):boolean {
 if(html.length>32768)return false;
 if(/<\s*(?:iframe|frame|object|embed|base|link|audio|video|source|picture|img|foreignObject)\b/i.test(html))return false;
 if(/<\s*script\b[^>]*\bsrc\s*=|<\s*meta\b[^>]*http-equiv|<\s*form\b[^>]*action\s*=|@import\b/i.test(html))return false;
 return !/\b(?:src|srcset|href|xlink:href|poster|ping)\s*=\s*["']?\s*(?:https?:|\/\/|file:|content:|javascript:|blob:)/i.test(html);
}
