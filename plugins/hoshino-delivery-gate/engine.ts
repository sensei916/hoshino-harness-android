import { createHash } from 'node:crypto';
export type Domain = 'web'|'api'|'script'|'android'|'research';
export const matrix = {
  web:['static','server','telemetry','desktop','mobile','interaction'],
  api:['static','deps','cold-start','api-normal','api-invalid','api-boundary','cleanup'],
  script:['static','deps','execution'],
  android:['compile','permissions'],
  research:['grounding'],
} as const;
export type Check = (typeof matrix)[Domain][number];
export type Ticket = Readonly<{ session:string; turn:number; revision:number; subject:string; source?:string }>;
export type Proof = {ok:boolean;detail:string;at:number;revision:number;subject:string;source?:string};
const visualKeys=new Set<Check>(['desktop','mobile','telemetry','interaction']);
const known = new Set<string>(Object.values(matrix).flat());
export type Decision = { state:'SKIP'|'PASS'|'REPAIR'|'BLOCK'; issues:string[]; attempt:number; changeStrategy:boolean; limit:number; evidence:Partial<Record<Check,Proof>> };
type Run = {turn:number;rev:number;subject:string;target?:string;attempts:number;last:string;repeats:number;proof:Partial<Record<Check,Proof>>;blocked:boolean;status?:Decision};
export class DeliveryLedger {
  private revision=0;
  private runs = new Map<string,Run>();
  private tickets = new WeakSet<object>();
  private run(id:string,turn:number):Run {
    let s=this.runs.get(id);
    if(!s || s.turn!==turn){ s={turn,rev:this.revision,subject:'',attempts:0,last:'',repeats:0,proof:{},blocked:false}; this.runs.set(id,s); }
    if(s.rev!==this.revision){s.proof={};s.rev=this.revision;s.status=undefined;}
    return s;
  }
  dispose(id:string){this.runs.delete(id);}
  dirty(){this.revision++;}
  begin(id:string,turn:number,subject?:string,source?:string):Ticket {
    const s=this.run(id,turn);
    if(subject!==undefined && subject!==s.subject){s.proof={};s.subject=subject;s.target=undefined;s.status=undefined;}
    const t=Object.freeze({session:id,turn,revision:s.rev,subject:s.subject,...(source?{source}:{})});
    this.tickets.add(t); return t;
  }
  expected(id:string,turn:number,source:string){
    const s=this.run(id,turn);s.target=source;
    for(const k of visualKeys){const p=s.proof[k];if(p?.ok&&p.source!==source){delete s.proof[k];s.status=undefined;}}
  }
  record(t:Ticket,k:Check,ok:boolean,detail:string):boolean {
    const s=this.runs.get(t?.session);
    if(!s || !this.tickets.has(t) || !known.has(k) || t.turn!==s.turn || t.revision!==this.revision || s.rev!==t.revision || t.subject!==s.subject) return false;
    if(visualKeys.has(k)&&ok&&(!t.source||(s.target&&t.source!==s.target))) {
      if(!s.proof[k]?.ok)s.proof[k]={ok:false,at:Date.now(),revision:t.revision,subject:t.subject,detail:'Rendered file does not match the current delivery entry'};
      s.status=undefined;return false;
    }
    s.proof[k]={ok:ok===true,...(visualKeys.has(k)&&t.source?{source:t.source}:{}),detail:detail.replace(/[\u0000-\u0008]/g,'').slice(0,1400),at:Date.now(),revision:t.revision,subject:t.subject}; s.status=undefined; return true;
  }
  snapshot(id:string,turn:number) { const s=this.run(id,turn); return {revision:s.rev,subject:s.subject,target:s.target,proof:structuredClone(s.proof),status:s.status&&structuredClone(s.status)}; }
  decide(id:string,turn:number,domains:Domain[],immediate=false):Decision {
    const s=this.run(id,turn), limit=domains.includes('research')&&domains.length===1?2:3;
    const req=[...new Set(domains.flatMap(d=>[...matrix[d]]))];
    const issues=req.filter(k=>s.proof[k]?.ok!==true).map(k=>k+': '+(s.proof[k]?.detail??'未取得当前版本的验证证据'));
    const evidence=structuredClone(s.proof);
    let state:Decision['state']='SKIP',changeStrategy=false;
    if(req.length){
      if(!issues.length){state='PASS';s.blocked=false;}
      else if(immediate || s.blocked || s.attempts>=limit){state='BLOCK';s.blocked=true;}
      else{state='REPAIR';s.attempts++;
        const hash=createHash('sha256').update(issues.join('\n').replace(/\b\d+(?:\.\d+)?\s*ms\b/g,'<time>')).digest('hex');
        s.repeats=s.last===hash?s.repeats+1:1;s.last=hash;changeStrategy=s.repeats>=2;
      }
    }
    s.status={state,issues,attempt:s.attempts,limit,changeStrategy,evidence};return structuredClone(s.status);
  }
}
export function domainsFor(human:string,changed:string[]):Domain[] {
  const d=new Set<Domain>(), f=changed.join(' ');
  const act=/(实现|制作|写|做|开发|修复|优化|构建|打包|修改|创建|更新|交付|implement|build|create|fix|develop|update|generate|write|make|deliver)/i.test(human);
  if((act&&/网页|网站|前端|交互界面|web\s*(app|site|page)|frontend|front.end|\bhtml\b/i.test(human)) || /\.(?:html?|vue|svelte|tsx|jsx|css)\b/i.test(f)) d.add('web');
  if((act&&/后端|全栈|接口服务|\bbackend\b|\bapi\b|\bfull.?stack\b/i.test(human))||/(?:^|[/ ])(?:server|api|backend)(?:[./])/i.test(f)) d.add('api');
  if(act&&/全栈|\bfull.?stack\b/i.test(human))d.add('web');
  if((act&&/安卓|Android|\bAPK\b|Kotlin/i.test(human))||/\.(?:kt|kts|gradle)\b|AndroidManifest\.xml/i.test(f))d.add('android');
  if(!d.size&&((act&&/脚本|\bscript\b/i.test(human))||/\.(?:[cm]?[jt]s|py|sh)\b/i.test(f)))d.add('script');
  if(!d.size&&/调研|调查报告|研究报告|架构文档|架构设计|进行研究|research report|research (the|how|whether)|architecture (document|proposal)/i.test(human))d.add('research');
  return [...d];
}
export function isMutation(name:string,a:Record<string,any>):boolean {
  if(['write','edit','apply_patch','apply_structured_patch','bash','shell','exec','sandbox_run','terminal_write','system_shell','self_build','external_executor','file_write'].includes(name))return true;
  if(name==='artifact')return a.action==='publish';
  return name==='isolated_workspace'&&a.action==='merge';
}
