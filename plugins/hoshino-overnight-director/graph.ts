import {DatabaseSync} from 'node:sqlite';
import {chmodSync,mkdirSync,realpathSync,lstatSync} from 'node:fs';
import {resolve,join} from 'node:path';
import {randomUUID} from 'node:crypto';
import {digest,planOf,assertPublic,type MissionPlan,type NodeSpec,type Phase,type Point} from './spec.js';
import {initial,type Watch} from './watchdog.js';

export type Access={provider?:string;tier?:string;planMode?:boolean;model?:string;reasoning?:string;mode?:string};
export type Job={id:string;owner:string;root:string;created:number;title:string;plan:MissionPlan;access:Access;paused:boolean};
export type Artifact={path:string;bytes:number;sha256:string};
export type Checkpoint=Point & {outputs?:Artifact[]};
export type Call={key:string;tool:string;safe:boolean;since:number;step:number;ticket:string};
export type Result={
  ok:boolean;tokens:number;saved:number;ms:number;diff?:string;tree?:string;fault?:string;account?:string;
  artifacts?:Artifact[];metrics?:Record<string,number>;checks?:string[];milestone?:string;valueHash:string;
};
export type RecordState={
  id:string;run:string;sid:string;spec:NodeSpec;phase:Phase;point:Checkpoint;watch:Watch;cursor:number;
  pending?:Call;attempt:number;started:number;elapsed:number;tokens:number;saved:number;account:Record<string,number>;
  prepared?:boolean;needsSnapshot?:boolean;revision:number;fault?:string;diagnostic?:string;lastDigest?:string;receipts:Result[];recovered:number;
  previous?:Checkpoint;recoveryDue?:boolean;strategyUsed?:string;notBefore?:number;
};
type Row=Record<string,unknown>;
const parse=<T>(s:unknown):T=>JSON.parse(String(s)) as T;
const redact=(s:string)=>s.replace(/[^\p{L}\p{N} ._:/·-]/gu,' ').slice(0,160);
export function block(s:RecordState,why:string,diagnostic?:string){
  s.phase='BLOCKED_WITH_DIAGNOSTIC';s.fault=redact(why);
  s.diagnostic=diagnostic?.slice(0,64);
}
export const passed=(n:RecordState)=>n.phase==='PASSED'||n.phase==='MERGED';
const stalled=(n:RecordState)=>['BLOCKED_WITH_DIAGNOSTIC','CANCELLED','ROLLED_BACK'].includes(n.phase);
export function receiptKey(s:RecordState,tool:string,args:unknown){
  return 'mission.'+digest(JSON.stringify([s.run,s.id,s.cursor,tool,args]));
}
export class MissionGraph{
  private db:DatabaseSync;
  private closed=false;
  constructor(home:string,readonly now=Date.now){
    mkdirSync(home,{recursive:true,mode:0o700});
    if(realpathSync(home)!==resolve(home))throw Error('任务目录不可使用链接');
    const file=join(home,'missions.db');
    for(const suffix of ['','-wal','-shm','-journal']){
      const st=lstatSync(file+suffix,{throwIfNoEntry:false});
      if(st&&(!st.isFile()||st.nlink!==1))throw Error('任务数据库路径不安全');
    }
    this.db=new DatabaseSync(file,{allowExtension:false});
    chmodSync(file,0o600);
    this.db.exec('PRAGMA busy_timeout=5000;PRAGMA foreign_keys=ON;PRAGMA journal_mode=WAL;PRAGMA synchronous=FULL;PRAGMA trusted_schema=OFF');
    this.db.exec(
      'CREATE TABLE IF NOT EXISTS missions(id TEXT PRIMARY KEY,owner TEXT,created INTEGER,document TEXT NOT NULL);'+
      'CREATE TABLE IF NOT EXISTS nodes(run TEXT REFERENCES missions(id) ON DELETE CASCADE,id TEXT,phase TEXT,revision INTEGER,state TEXT,PRIMARY KEY(run,id));'+
      'CREATE INDEX IF NOT EXISTS ready ON nodes(phase,run);'+
      'CREATE TABLE IF NOT EXISTS receipts(op TEXT PRIMARY KEY,run TEXT REFERENCES missions(id) ON DELETE CASCADE,node TEXT,stamp INTEGER,payload TEXT NOT NULL);'+
      'CREATE TABLE IF NOT EXISTS transitions(sequence INTEGER PRIMARY KEY,run TEXT REFERENCES missions(id) ON DELETE CASCADE,node TEXT,stamp INTEGER,event TEXT,detail TEXT);'+
      'CREATE INDEX IF NOT EXISTS history ON transitions(run,sequence)');
  }
  close(){if(this.closed)return;this.db.close();this.closed=true;}
  private atomic<T>(fn:()=>T){
    this.db.exec('BEGIN IMMEDIATE');
    try{const value=fn();this.db.exec('COMMIT');return value;}
    catch(e){this.db.exec('ROLLBACK');throw e;}
  }
  private event(run:string,node:string,event:string,detail:string){
    this.db.prepare('INSERT INTO transitions(run,node,stamp,event,detail) VALUES(?,?,?,?,?)')
      .run(run,node,this.now(),event,redact(detail));
  }
  create(owner:string,root:string,input:unknown,access:Access={},operationId?:string){
    if(!owner||owner.length>256||!root||!lstatSync(root).isDirectory()||realpathSync(root)!==resolve(root))
      throw Error('任务需绑定有效的本地会话与真实项目目录');
    const plan=planOf(input);
    if(this.db.prepare("SELECT 1 FROM nodes WHERE json_extract(state,'$.sid')=? LIMIT 1").get(owner))
      throw Error('派生会话不能递归创建夜间任务');
    const id=operationId?'run-'+digest(JSON.stringify([owner,operationId])).slice(0,32):randomUUID();
    const job:Job={id,owner,created:this.now(),title:plan.title,root:resolve(root),plan,access:{...access},paused:false};
    assertPublic(job.access);
    return this.atomic(()=>{
      const exists=this.db.prepare('SELECT document FROM missions WHERE id=?').get(id);
      if(exists){
        const saved=parse<Job>(exists.document);
        if(saved.owner!==owner||saved.root!==job.root||JSON.stringify(saved.plan)!==JSON.stringify(plan))
          throw Error('该操作编号已用于其他计划');
        return saved;
      }
      this.db.prepare('INSERT INTO missions VALUES(?,?,?,?)').run(id,owner,job.created,JSON.stringify(job));
      for(const spec of plan.nodes){
        const state:RecordState={id:spec.id,run:id,sid:randomUUID(),spec,phase:'READY',cursor:0,attempt:0,
          started:0,elapsed:0,tokens:0,saved:0,account:{},revision:0,watch:initial(),receipts:[],recovered:0,
          point:{commit:null,root:job.root,display:spec.display,sequence:0}};
        this.db.prepare('INSERT INTO nodes VALUES(?,?,?,?,?)').run(id,spec.id,state.phase,0,JSON.stringify(state));
      }
      this.event(id,'','CREATE',String(plan.nodes.length));return job;
    });
  }
  job(id:string,owner?:string){
    const row=this.db.prepare('SELECT document FROM missions WHERE id=?').get(id);
    const job=row&&parse<Job>(row.document);
    if(!job||owner!==undefined&&owner!==job.owner)throw Error('找不到本会话的任务');
    return job;
  }
  list(owner?:string,active=false){
    const sql='SELECT document FROM missions WHERE '+(owner!==undefined?'owner=? AND ':'')+
      (active?"EXISTS(SELECT 1 FROM nodes n WHERE n.run=missions.id AND n.phase IN ('READY','RUNNING')) ":"1 ")+
      'ORDER BY created DESC'+(active?'':' LIMIT 100');
    return this.db.prepare(sql).all(...(owner!==undefined?[owner]:[])).map(r=>parse<Job>(r.document));
  }
  nodes(run:string){
    return this.db.prepare('SELECT state FROM nodes WHERE run=? ORDER BY rowid').all(run).map(r=>parse<RecordState>(r.state));
  }
  one(run:string,id:string){
    const row=this.db.prepare('SELECT state FROM nodes WHERE run=? AND id=?').get(run,id);
    if(!row)throw Error('任务节点不存在');
    return parse<RecordState>(row.state);
  }
  history(run:string){
    return this.db.prepare('SELECT node,stamp,event,detail FROM transitions WHERE run=? ORDER BY sequence DESC LIMIT 120').all(run) as Row[];
  }
  private update(s:RecordState,event:string,detail=''){
    const version=s.revision+1;
    const result=this.db.prepare('UPDATE nodes SET phase=?,revision=?,state=? WHERE run=? AND id=? AND revision=?')
      .run(s.phase,version,JSON.stringify({...s,revision:version}),s.run,s.id,s.revision);
    if(!result.changes)throw Error('节点租约已更新');
    this.event(s.run,s.id,event,detail||s.phase);
    return {...s,revision:version};
  }
  mutate(s:RecordState,event:string,detail=''){return this.atomic(()=>this.update(s,event,detail));}
  claim(run:string,id:string){
    return this.atomic(()=>{
      const job=this.job(run),all=this.nodes(run),s=all.find(v=>v.id===id);
      if(!s||s.phase!=='READY'||job.paused||(s.notBefore??0)>this.now())return;
      const deps=all.filter(v=>s.spec.after.includes(v.id));
      if(deps.some(stalled)){
        block(s,'上游节点未通过');this.update(s,'DEPENDENCY');return;
      }
      if(!deps.every(passed))return;
      const busy=all.filter(i=>i.phase==='RUNNING');
      if(s.spec.display&&this.db.prepare("SELECT 1 FROM nodes WHERE phase='RUNNING' AND json_extract(state,'$.spec.display')=? LIMIT 1").get(s.spec.display))return;
      if(busy.length>=job.plan.parallel||busy.some(i=>i.spec.display&&i.spec.display===s.spec.display))return;
      s.phase='RUNNING';s.started=this.now();s.fault=undefined;s.diagnostic=undefined;
      return this.update(s,'CLAIM',String(s.cursor));
    });
  }
  begin(s:RecordState,call:Call){
    if(s.phase!=='RUNNING'||s.pending||call.step!==s.cursor)throw Error('操作状态已改变');
    return this.mutate({...s,pending:call},'BEGIN',call.tool);
  }
  receipt(key:string){
    const row=this.db.prepare('SELECT payload FROM receipts WHERE op=?').get(key);
    return row?parse<Result>(row.payload):undefined;
  }
  record(s:RecordState,r:Result){
    if(!r.ok||!s.pending)throw Error('只有完成的步骤能记录回执');
    const key=s.pending.key;
    this.atomic(()=>{
      const current=this.one(s.run,s.id);
      if(current.pending?.key!==key||current.revision!==s.revision)throw Error('操作身份已变更');
      const existing=this.receipt(key);
      if(existing&&existing.valueHash!==r.valueHash)throw Error('回执不一致');
      this.db.prepare('INSERT OR IGNORE INTO receipts VALUES(?,?,?,?,?)').run(key,s.run,s.id,this.now(),JSON.stringify(r));
    });
  }
  finish(s:RecordState,result:Result,advance:boolean,event:string){
    if(!s.pending)throw Error('缺少操作编号');
    const key=s.pending.key;
    return this.atomic(()=>{
      if(advance){
        if(!result.ok)throw Error('未通过的操作不能推进检查点');
        const old=this.receipt(key);
        if(old&&old.valueHash!==result.valueHash)throw Error('幂等回执不匹配');
        this.db.prepare('INSERT OR IGNORE INTO receipts VALUES(?,?,?,?,?)').run(key,s.run,s.id,this.now(),JSON.stringify(result));
      }
      const n={...s,pending:undefined,receipts:[...s.receipts,result].slice(-96)};
      if(advance)n.cursor++;
      return this.update(n,event,s.fault??String(n.cursor));
    });
  }
  pause(id:string,paused:boolean){
    return this.atomic(()=>{
      const j=this.job(id);j.paused=paused;
      this.db.prepare('UPDATE missions SET document=? WHERE id=?').run(JSON.stringify(j),id);
      for(const s of this.nodes(id)){
        if(paused&&s.phase==='READY'){s.phase='PAUSED';this.update(s,'PAUSE');}
        else if(!paused&&s.phase==='PAUSED'){s.phase='READY';this.update(s,'CONTINUE');}
      }
      return j;
    });
  }
  forget(id:string,owner:string,destroyed=false){
    this.atomic(()=>{
      this.job(id,owner);
      if(this.nodes(id).some(s=>s.phase==='RUNNING'||(!destroyed&&s.pending)))throw Error('仍有操作未确定，不能清除');
      this.db.prepare('DELETE FROM missions WHERE id=?').run(id);
    });
  }
  brief(run:string,owner?:string){
    const {id,created,title,paused}=this.job(run,owner);
    const entries=this.nodes(id),done=entries.filter(passed).length,blocked=entries.filter(stalled).length;
    const nodes=entries.map(s=>({id:s.id,title:s.spec.title,phase:s.phase,step:s.cursor,steps:s.spec.steps.length,
      attempts:s.attempt,reason:s.fault,diagnostic:s.diagnostic,domains:s.spec.domains,dependencies:s.spec.after,
      spent:s.tokens,saved:s.saved,account:s.account,elapsedMs:s.elapsed,slot:s.spec.display,worktree:s.point.worktree,
      commit:s.point.commit,outputs:s.point.outputs??[],metrics:s.receipts.map(r=>r.metrics).filter(Boolean).slice(-8),
      recovered:s.recovered,hasPending:!!s.pending,lastKey:s.lastDigest,limit:s.spec.maxTokens,timeoutMs:s.spec.maxMs}));
    const tokens=nodes.reduce((sum,n)=>sum+n.spent,0),saved=nodes.reduce((sum,n)=>sum+n.saved,0);
    return {id,created,title,paused,done,blocked,tokens,saved,nodes,finished:entries.every(n=>passed(n)||stalled(n))};
  }
}
