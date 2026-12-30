import {validateSceneOptions,type Scene,type SceneOptions} from './craft-probe.js';
import {createHash} from 'node:crypto';
export type Size={width:number;height:number};
export type Issue={category:'network'|'console'|'pageError';code?:number;detail?:string};
export type Action={kind:'tap'|'fill'|'swipe'|'wait'|'press'|'scroll'|'focus';selector?:string;value?:string;
  x?:number;y?:number;x2?:number;y2?:number;ms?:number};
export type Request=Size&{sessionId:string;tab:string;action:'open'|'close'|'step';url?:string;html?:string;
  actions?:Action[];picture?:boolean;delta?:boolean;settle?:boolean;craft?:SceneOptions;signal?:AbortSignal};
export type Mark={ref:string;role:string;label:string;box?:number[];states?:string[]};
export type Snapshot={nodes:Mark[];overflow:number;covered:string[];viewport:Size;touch:boolean;
  scene?:Scene;issues:Issue[];image?:string;engine:string;capture?:'beginFrame'|'automatic';revision?:string;removed?:string[];partial?:boolean};
export const sizes:Size[]=[{width:390,height:844},{width:844,height:390},{width:1280,height:800}];
export function validate(r:Request){
  if(r.craft)validateSceneOptions(r.craft);
  if(!r.sessionId||r.sessionId.length>512||!/^[a-z0-9_-]{1,45}$/i.test(r.tab))throw Error('浏览器标签名无效');
  if(![r.width,r.height].every(n=>Number.isInteger(n)&&n>=240&&n<=1920)||r.width*r.height>2073600)
    throw Error('视口尺寸超出本地预算');
  if(r.action==='open'){
    if(!!r.url===!!r.html)throw Error('需提供一个本地预览地址或独立 HTML');
    if(r.url){
      const u=new URL(r.url);
      if(!['localhost','127.0.0.1','[::1]'].includes(u.hostname)||u.protocol!=='http:'||u.username||u.password||!u.port)
        throw Error('请提供本工作区的本地 HTTP 预览地址');
    }
    if(r.html&&Buffer.byteLength(r.html)>2*1024*1024)throw Error('HTML 超过 2 MiB，请通过本地服务预览');
  }
  if((r.actions?.length??0)>48)throw Error('批量动作上限 48');
  for(const a of r.actions??[]){
    if(!['tap','fill','swipe','wait','press','scroll','focus'].includes(a.kind))throw Error('未知动作');
    if((a.value?.length??0)>8192||(a.selector?.length??0)>512)throw Error('动作参数过长');
    for(const n of [a.x,a.y,a.x2,a.y2,a.ms])if(n!==undefined&&(!Number.isFinite(n)||Math.abs(n)>3000))throw Error('动作坐标或延迟无效');
    if(['tap','focus','fill'].includes(a.kind)&&!a.selector&&(a.x===undefined||a.y===undefined))throw Error('需要选择器或坐标');
    if(a.kind==='press'&&!['Enter','Tab','Escape','Backspace'].includes(a.value??''))throw Error('不支持该按键');
  }
}
export const domProbe=String.raw`(()=>{
  const nodes=[],covered=[],w=innerWidth,h=innerHeight;
  const selector='button,a[href],input,select,textarea,[role],h1,h2,h3,h4,p,li,label,output,canvas,video,img,summary,[tabindex],[contenteditable]';
  let seq=0;
  for(const el of document.querySelectorAll(selector)){
    if(++seq>2400||nodes.length>=300)break;
    const box=el.getBoundingClientRect(),css=getComputedStyle(el);
    if(!box.width||!box.height||css.visibility==='hidden'||css.opacity==='0'||el.closest('[aria-hidden=true]'))continue;
    const role=el.getAttribute('role')||el.tagName.toLowerCase();
    const id='n'+seq;
    const label=(el.getAttribute('aria-label')||el.getAttribute('alt')||el.getAttribute('placeholder')||
      (el.tagName==='INPUT'||el.tagName==='TEXTAREA'?'':el.innerText)||'').replace(/\s+/g,' ').trim().slice(0,200);
    const states=['disabled','checked','selected','expanded','pressed'].filter(a=>el[a]===true||el.getAttribute('aria-'+a)==='true');
    nodes.push({ref:id,role,label,box:[box.x,box.y,box.width,box.height].map(Math.round),states});
    if(!el.matches('button,a[href],input,textarea,select,[role=button]')||el.disabled||css.pointerEvents==='none')continue;
    const x=box.x+box.width/2,y=box.y+box.height/2;
    if(x<0||y<0||x>=w||y>=h)continue;
    const top=document.elementFromPoint(x,y);
    if(top&&top!==el&&!el.contains(top)&&!top.contains(el))covered.push(id);
  }
  return {nodes,covered,overflow:Math.max(0,document.documentElement.scrollWidth-w),viewport:{width:w,height:h},touch:navigator.maxTouchPoints>0};
})()`;
export class DeltaTree{
  private state=new Map<string,string>();
  diff(s:Snapshot,delta:boolean){
    const prev=this.state;
    const latest=this.state=new Map(s.nodes.map(n=>[n.ref,JSON.stringify(n)]));
    const revision=createHash('sha256').update([...latest.values()].join('\n')).digest('hex').slice(0,16);
    if(!delta||prev.size===0)return {...s,revision,partial:false};
    return {...s,revision,nodes:s.nodes.filter(n=>prev.get(n.ref)!==latest.get(n.ref)),
      removed:[...prev.keys()].filter(k=>!latest.has(k)),partial:true};
  }
}
export function targetExpression(a:Action){
  const target=a.selector?'document.querySelector('+JSON.stringify(a.selector)+')':`document.elementFromPoint(${a.x},${a.y})`;
  const focus=['focus','fill'].includes(a.kind);
  return `(()=>{const el=${target}; if(!el)return null;
    el.scrollIntoView({block:'nearest',inline:'nearest',behavior:'instant'});
    const r=el.getBoundingClientRect(),x=r.x+r.width/2,y=r.y+r.height/2;
    const hit=document.elementFromPoint(x,y);
    if(!(r.width&&r.height&&hit&&(hit===el||el.contains(hit))))return null;
    if(${focus})el.focus();if(${a.kind==='fill'}){if(el.type==='password'||!el.select)return null;el.select();}
    return {x,y}})()`;
}
