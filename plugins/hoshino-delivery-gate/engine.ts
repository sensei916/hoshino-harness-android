import { createHash } from 'node:crypto';
export const matrix = {
  web:['static','server','console_zero_err','viewport_390','viewport_844','viewport_1280','interaction_live','anim_multiframe'],
  api:['static','deps','cold_start','health_probe','api_normal','api_invalid','api_boundary','process_cleanup'],
  script:['static','deps','execution','idempotency'],
  android:['compile','unit_test','apk_align_sign','assets_diff_zero','manifest_perms'],
  '3d':['mesh_manifold','normals_valid','poly_budget','origin_scale','render_4view'],
  media:['ffprobe_codec','bt709_mobile_compat','av_sync','no_black_freeze','loudness_norm'],
  cross_app:['target_pkg_verified','state_postcondition','audit_recorded'],
  research:['grounding','source_freshness'],
} as const;
export type Domain=keyof typeof matrix;
export type Legacy='telemetry'|'desktop'|'mobile'|'interaction'|'cold-start'|'api-normal'|'api-invalid'|'api-boundary'|'cleanup'|'permissions';
export type Check = (typeof matrix)[Domain][number]|Legacy|'codex_review';
export type Ticket = Readonly<{ session:string; turn:number; revision:number; subject:string; source?:string }>;
export type Proof = {ok:boolean;detail:string;at:number;revision:number;subject:string;source?:string;sha256?:string};
const visualKeys=new Set<Check>(['desktop','mobile','telemetry','interaction',...matrix.web.slice(2)]);
const known = new Set<string>([...Object.values(matrix).flat(),...visualKeys,'codex_review','cold-start','api-normal','api-invalid','api-boundary','cleanup','permissions']);
export const rootCause=(issues:string[])=>createHash('sha256').update(issues.join('\n')
  .replace(/\b\d+(?:\.\d+)?\s*(?:ms|seconds?|毫秒)|\b\d{4}-\d\d-\d\dT[\d:.]+Z|\b[0-9a-f]{64}\b/gi,'<varying>')
  .replace(/127\.0\.0\.1:\d+/g,'localhost')).digest('hex');
export type Decision = { state:'SKIP'|'PASS'|'REPAIR'|'BLOCK'; issues:string[]; attempt:number; changeStrategy:boolean; limit:number; rootCause?:string;tier:'Fast'|'Pro'; evidence:Partial<Record<Check,Proof>> };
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
  latest(id:string){
    const s=this.runs.get(id);
    if(!s)return {turn:0,revision:this.revision,proof:{},domains:matrix};
    return {...this.snapshot(id,s.turn),turn:s.turn,domains:matrix};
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
  seal(t:Ticket,keys:readonly Check[],path:string,sha256:string){
    const r=this.runs.get(t.session);
    if(!r||!this.tickets.has(t)||r.turn!==t.turn||r.rev!==this.revision||t.revision!==r.rev||
        r.subject!==t.subject||!/^[a-f0-9]{64}$/.test(sha256))return false;
    for(const key of keys){
      const p=r.proof[key];if(!p)continue;
      p.source=path;p.sha256=sha256;
    }
    return true;
  }
  invalidate(id:string,turn:number,source:string){
    const s=this.run(id,turn);
    for(const p of Object.values(s.proof))if(p.source===source){
      p.ok=false;p.detail='验证后的文件已经变化';s.status=undefined;
    }
  }
  snapshot(id:string,turn:number) { const s=this.run(id,turn); return {revision:s.rev,subject:s.subject,target:s.target,proof:structuredClone(s.proof),status:s.status&&structuredClone(s.status)}; }
  decide(id:string,turn:number,domains:Domain[],immediate=false,craft:readonly string[]=[]):Decision {
    const s=this.run(id,turn), limit=domains.includes('research')&&domains.length===1?2:3;
    const req=[...new Set(domains.flatMap(d=>[...matrix[d]]))];
    const issues=req.filter(k=>s.proof[k]?.ok!==true).map(k=>k+': '+(s.proof[k]?.detail??'未取得当前版本的验证证据'));
    issues.push(...craft);
    if(s.proof.codex_review?.ok===false)issues.push('codex_review: '+s.proof.codex_review.detail);
    const evidence=structuredClone(s.proof);
    let state:Decision['state']='SKIP',changeStrategy=false;
    if(req.length||craft.length){
      if(!issues.length){state='PASS';s.blocked=false;}
      else if(immediate || s.blocked || s.attempts>=limit){state='BLOCK';s.blocked=true;}
      else{state='REPAIR';s.attempts++;
        const hash=rootCause(issues);
        s.repeats=s.last===hash?s.repeats+1:1;s.last=hash;changeStrategy=s.repeats>=2;
      }
    }
    s.status={state,issues,attempt:s.attempts,limit,changeStrategy,evidence,rootCause:issues.length?rootCause(issues):undefined,tier:changeStrategy?'Pro':'Fast'};return structuredClone(s.status);
  }
}
// This decides whether to validate a *workspace deliverable*, not whether to let a tool run.
// Quoted tasks, inline examples and "How would I …?" are not evidence that the user ordered a file.
const INLINE_ONLY = /(?:只(?:要|给|需|输出|返回|回复|贴)|(?:原样|逐字)(?:输出|返回|回复)).{0,12}(?:代码|源码|文本|正文|一句话|字符串|命令|JSON|CSV|YAML|XML)|(?:不要|不必|不用|别|禁止|无需)(?:再|真的|单独)?(?:创建|生成|写入|保存|修改|改动|动|交付|上传|输出)?(?:任何)?(?:文件|工作区|工具)|\b(?:code|source|text|json|csv|yaml|xml) only\b|\b(?:no tools?|no files?|without (?:using tools|(?:creating|changing|writing) files))\b/i;
const DISCUSSION = /^(?:(?:请(?:问)?|麻烦|帮我|能否|可以|能不能|你能|先|就|用(?:一句话|大白话|中文|英文)|please)\s*)*(?:(?:只)?(?:解释|讲讲|聊聊|说明|说说|翻译|引用|转述|复述|分析|比较|对比|举例)|什么是|为什么|为啥|(?:要|该|应该)?(?:怎么|怎样|如何)|区别|我在想|我想知道|我想了解|听说|难道|假设|举个例子|如果.{0,100}(?:会|怎样|怎么|是否|好不好|吗)|what\b|why\b|how (?:do|does|can I|would|to|should|could|is)\b|explain\b|translate\b|quote\b|compare\b|tell me (?:how|why|about)\b|should (?:I|we)\b)/i;
const EMBEDDED_QUESTION = /(?:与|和|跟|有什么|有啥).{0,40}(?:区别|不同)|(?:是|该|应该|要)?(?:如何|怎么|怎样)(?:写|做|创建|开发|构建|打包|优化)|(?:是什么意思|是什么(?:原理)?|指什么|是啥意思|有什么用)/;
const PERSONAL_REPORT = /^(?:(?:我|我们)(?:刚|已经|之前|以前|正在|昨天|昨晚|一直|总是|试着|自己|在做|在写|打算|准备以后)|(?:刚(?:才)?|昨天|昨晚|前天|之前)(?:在|我|做|写))|(?:写|做|修|改)(?:得|好了|完了|了(?:半天|一天|一晚))|\b(?:I (?:just|already|finished|was|used to)|we (?:just|already|finished|were))\b/i;
const EXPLICIT_SECOND_ACTION = /(?:然后|顺便|另外|并且|接着|之后|再帮我|再请你|但请|but (?:please|actually)|then|also)\s*(?:(?:请|帮我|你|直接|实际|把它|把|再|please)\s*)*(?:写|做|修复|改|制作|创建|生成|开发|打包|实现|更新|导出|交付|保存|build\b|create\b|write\b|save\b|fix\b|generate\b)/i;
const ACT = /实现|制作|写|做|绘制|设计|重绘|重构|画|开发|修复|优化|构建|打包|修改|创建|生成|更新|交付|\b(?:implement|build|create|fix|develop|update|generate|write|make|deliver|draw|design|improve|redesign)\b/i;
export function projectRequest(human:string):string {
  const t=human.slice(-16000)
    .replace(/```[\s\S]*?(?:```|$)|~~~[^\n]*\n[\s\S]*?(?:~~~|$)/g,' ')
    .replace(/^[^\S\n]*>[^\n]*/gm,' ')
    .trim();
  // Keep literal filenames for domain selection, but never infer a requested action from quoted text.
  const intent=t.replace(/「[^」\n]*」|『[^』\n]*』|“[^”\n]*”|“[^”\n]*$|"[^"\n]*"|`[^`\n]*`/g,' ');
  if (!ACT.test(intent) && !/调研|调查报告|研究报告|架构文档|架构设计|进行研究|research|architecture/i.test(intent)) return '';
  if (INLINE_ONLY.test(intent)) return ''; // actual writes below still require evidence
  if (EXPLICIT_SECOND_ACTION.test(intent)) return t;
  const clauses=intent.split(/[。！？!?；;\n，,]+/u).map(s=>s.trim()).filter(Boolean);
  const isRemark=(c:string)=>DISCUSSION.test(c)||EMBEDDED_QUESTION.test(c)||PERSONAL_REPORT.test(c);
  return !clauses.some(isRemark) || clauses.some(c=>ACT.test(c)&&!isRemark(c)) ? t : '';
}
export function domainsFor(human:string,changed:string[]):Domain[] {
  const d=new Set<Domain>(), f=changed.join(' ');
  const raw=human;human=projectRequest(human);
  const act=ACT.test(human);
  if((act&&/网页|网站|前端|交互界面|web\s*(app|site|page)|frontend|front.end|\bhtml\b/i.test(human)) || /\.(?:html?|vue|svelte|tsx|jsx|css)\b/i.test(f)) d.add('web');
  if((act&&/后端|全栈|接口服务|\bbackend\b|\bapi\b|\bfull.?stack\b/i.test(human))||/(?:^|[/ ])(?:server|api|backend)(?:[./])/i.test(f)) d.add('api');
  if(act&&/全栈|\bfull.?stack\b/i.test(human))d.add('web');
  if((act&&/安卓|Android|\bAPK\b|Kotlin/i.test(human))||/\.(?:kt|kts|gradle)\b|AndroidManifest\.xml/i.test(f))d.add('android');
  if((act&&/模型建模|3[dD]|三维|建模|模型转盘|\b(?:glb|gltf|mesh|blender)\b/i.test(human))||/\.(?:glb|gltf|stl|obj)\b/i.test(f))d.add('3d');
  if((act&&/剪辑|成片|视频|宣传片|\b(?:media|movie|video|mp4|ffmpeg)\b/i.test(human))||/\.(?:mp4|mkv|webm|mov)\b/i.test(f))d.add('media');
  if(/(?:跨\s*app|跨应用|控屏|手机自动化|跨软件|cross.app).{0,20}(?:执行|打开|操作|任务|跳转|流程)|(?:执行|打开|操作|完成|自动).{0,18}(?:跨\s*app|跨应用|跨软件|cross.app)/i.test(human||(!DISCUSSION.test(raw)?raw:'')))d.add('cross_app');
  if(!d.size&&((act&&/脚本|\bscript\b/i.test(human))||/\.(?:[cm]?[jt]s|py|sh)\b/i.test(f)))d.add('script');
  if(!d.size&&/调研|调查报告|研究报告|架构文档|架构设计|进行研究|research report|research (the|how|whether)|architecture (document|proposal)/i.test(human))d.add('research');
  return [...d];
}
export function isMutation(name:string,a:Record<string,any>):boolean {
  if(['write','edit','apply_patch','ast_edit','craft_tournament','apply_structured_patch','bash','shell','exec','sandbox_run','terminal_write','system_shell','self_build','external_executor','file_write'].includes(name))return true;
  if(name==='artifact')return a.action==='publish';
  return name==='isolated_workspace'&&a.action==='merge';
}
