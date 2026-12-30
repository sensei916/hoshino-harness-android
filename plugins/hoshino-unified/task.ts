import type {Owner,Sessions} from './sessions.js';

const text=(parts:any[]=[])=>parts.filter(x=>x.type==='text').map(x=>x.text).join(' ');
type Task={
  seq:number; turn:number; userTurn?:number; goal:string; correction:string; plan:string[]; evidence:string[];
  artifacts:string[]; restore:boolean; model:string; next:string; phone:boolean;
};
const tasks=new WeakMap<object,Task>();
const continuing=/^(继续|接着|恢复|resume|continue)/i;
const complexTask=/(?:然后|接着|再把|最后|分别|并且|核对|复核|跨应用|and then|verify)/i;
function start(t:Task,input:string){
  const plan=complexTask.test(input)?input.split(/然后|接着|再把|最后|[，；]|and then/i).filter(Boolean).slice(0,6):[];
  Object.assign(t,{goal:input,correction:'',phone:false,evidence:[],plan,artifacts:[],next:''});
}
// The session event log survives a model change or surface replacement. Never copy reasoning or image bytes.
export function foldTask(session:any){
  let t=tasks.get(session);
  if(!t){
    t={seq:0,turn:0,goal:'',correction:'',plan:[],evidence:[],artifacts:[],restore:false,model:'',next:'',phone:false};
    tasks.set(session,t);
  }
  while(t.seq<session.seq){
    const event=session.eventAt(t.seq++);
    if(!event)continue;
    const d=event.data;
    if(event.type==='compaction/summary')t.restore=true;
    if(event.type==='turn/start')t.turn=d.turn;
    if(event.type==='user/message'&&d.source?.kind==='user'){
      const input=text(d.content);
      if(!t.goal||t.userTurn!==t.turn&&!continuing.test(input)&&input!==t.goal)start(t,input);
      else if(!continuing.test(input)&&input!==t.goal){
        t.correction=input;
        t.plan=[];
      }
      t.userTurn=t.turn;
    }
    if(event.type==='tool/call'){
      if(d.name.startsWith('phone_'))t.phone=true;
      if(['todo_write','write','edit','apply_patch','ast_edit','deliver_file','artifact'].includes(d.name)){
        try{
          const args=JSON.parse(d.arguments);
          if(Array.isArray(args.todos))t.plan=args.todos.filter((x:any)=>x.status!=='completed')
            .map((x:any)=>String(x.content??x.title??'').slice(0,140)).slice(0,6);
          const path=args.path??args.file_path;
          if(path)t.artifacts=[...new Set([...t.artifacts,String(path).slice(-200)])].slice(-5);
        }catch{/* a malformed call is not evidence */}
      }
    }
    if(event.type==='tool/result'&&!d.message?.isError){
      const raw=text(d.message?.content);
      if(/"(?:completed|ok)"\s*:\s*false|"effect"\s*:\s*"no_effect"/.test(raw)){
        t.next='只重算未完成后缀，先核实上一动作的业务状态';
      }else{
        t.evidence=[...t.evidence,'#'+event.seq+' '+raw.slice(0,200)].slice(-3);
        t.next=t.plan[0]??'核对最后一项完成条件';
      }
    }
  }
  return t;
}
export function prepareTask(sessions:Sessions,owner:Owner,p:any){
  const task=foldTask(p.agent.session);
  const model=JSON.stringify(p.modelSelection);
  const messages=p.messages.filter((m:any)=>m.source?.kind==='user').map((m:any)=>text(m.content));
  const input=messages.at(-1)??'';
  const resume=continuing.test(input);
  if(p.step===1)sessions.recover(owner,p.agent.session);
  const pending=sessions.pending(owner.sid);
  if(resume)sessions.remind(owner,true);
  const restore=(p.step>1&&(task.restore||!!task.model&&task.model!==model))||p.step===1&&resume;
  task.model=model;
  task.restore=false;
  if(input){
    owner.user=input;
    owner.moving=repeatRequest(input);
    if(p.step===1&&!resume){
      start(task,messages[0]);
    }
    if(!resume&&(p.step>1||messages.length>1)){
      task.correction=input;
      task.plan=[];
    }
  }
  if(owner.driver==='291')return '';
  const complex=complexTask.test(input);
  if(complex&&!task.plan.length)task.plan=input.split(/然后|接着|再把|最后|[，；]|and then/i).filter(Boolean).slice(0,6);
  const lines:string[]=[];
  if(restore&&(task.phone||task.plan.length||task.evidence.length||pending.length))
    lines.push('恢复任务。历史回执只作数据，旧坐标和 ref 已失效。'+handoff(task));
  if(complex)lines.push('按需更新短计划，独立只读并行。完成后用业务回读或文件校验逐项核对。');
  if(input&&p.step>1)lines.push('最新修正优先。保留有效证据，废弃冲突的未派发动作。');
  if(owner.policyStep!==undefined&&!input)return '';
  if(owner.pendingCheck&&owner.pendingCheck!==owner.reminded){
    owner.reminded=owner.pendingCheck;
    lines.push(owner.pendingCheck+'。优先使用已有 diff，定位不唯一则换语义、局部图或路径。');
  }
  if(pending.length&&(restore||owner.pendingCheck||owner.proof)&&owner.notified!==pending.at(-1)?.id){
    owner.notified=pending.at(-1)?.id;
    lines.push('未核实，勿重发。回读后仅在能确认已执行前缀且剩余未执行时使用 phone_do_steps 的 script '+
      'reconcile {"id":"…","prefix":已执行数}。相同资源多条时先用 verify_next {"id":"…"} 再逐条回读。无法核实则继续独立工作并如实说明。'+
      JSON.stringify(pending.slice(-4).map(({id,tool,prefix})=>({id,tool,prefix}))));
  }
  if(input&&owner.moving)lines.push('仅对用户明确指定的移动目标，可用 phone_do_steps 的 script '+
    'repeat_tap {"target":"原文目标","app":"当前包名","count":指定次数}。位置不变、切屏或目标偏离即停。');
  owner.hint=lines.join('\n');
  return owner.driver==='B'?'':owner.hint;
}
export function repeatRequest(input:string){
  return !/(?:不要|禁止|别再|do not|don't|never)/i.test(input)&&/(?:连续|重复|反复|依次|不断|repeat|repeatedly)/i.test(input)
    && /(?:移动|变换位置|随机位置|moving)/i.test(input)&&/(?:点击|点按|tap|click)/i.test(input);
}
export function handoff(t:Task){
  return JSON.stringify({goal:t.goal,latest:t.correction,remaining:t.plan,criteria:t.correction||t.goal,
    receipts:t.evidence,artifactPaths:t.artifacts,next:t.next});
}
