import { DispatchFence, phoneDispatch } from './dispatch.js';
import { appendFileSync, mkdirSync, readFileSync, truncateSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { opKeyOf, VIRTUAL_SCREEN_TOOL } from './core.js';
import { type State, type Owner, type Driver, hash, type Receipt, type Data, digest, resource, writes,
  reads, parse, appKey, fingerprints } from './session-keys.js';

// One resident host. Journal entries contain hashes and indices only. Keep operation tombstones across compaction.
export class Sessions {
  private states=new Map<string,State>();
  private owners=new Map<string,Owner>();
  private active=new Map<string,{digest:string;job:Promise<any>;sid:string}>();
  private writer=Promise.resolve();
  private readers=new Set<Promise<unknown>>();
  private switching=new Set<string>();
  private preferredDefault?:Driver;
  constructor(private root:string,private available:()=>boolean=()=>false, private fence=new DispatchFence()) {}
  private file(sid:string){return join(this.root,hash(sid)+'.jsonl');}
  private configFile(){return join(this.root,'_default-driver.json');}
  selectedDefault():Driver{
    if(this.preferredDefault===undefined){
      try{
        const raw=JSON.parse(readFileSync(this.configFile(),'utf8'));
        this.preferredDefault=['291','A','B'].includes(raw?.driver)?raw.driver:'A';
      }catch{this.preferredDefault='A';}
    }
    return this.preferredDefault ?? 'A';
  }
  selected(sid:string){return this.state(sid).driver;}
  defaultDriver():Driver{
    const pref=this.selectedDefault();
    return pref === 'B' && !this.available() ? 'A' : pref;
  }
  setDefaultDriver(driver:Driver){
    if(!['291','A','B'].includes(driver))throw Error('内核无效');
    if(driver==='B'&&!this.available())throw Error('B 尚未通过能力门禁验证');
    mkdirSync(this.root,{recursive:true});
    writeFileSync(this.configFile(),JSON.stringify({driver})+'\n',{mode:0o600});
    this.preferredDefault=driver;
  }
  private state(sid:string){
    let state=this.states.get(sid);
    if(state)return state;
    state={driver:this.selectedDefault(),receipts:new Map(),open:new Map(),revision:0,epoch:0,fresh:false};
    let raw='';
    try{raw=readFileSync(this.file(sid),'utf8');}
    catch(e){if((e as NodeJS.ErrnoException).code!=='ENOENT')throw e;}
    // Only a newline commits a record. A torn receipt leaves its flushed intent unknown.
    // Corruption inside a committed record still fails closed.
    if(raw && !raw.endsWith('\n')){
      raw=raw.slice(0,raw.lastIndexOf('\n')+1);
      truncateSync(this.file(sid),Buffer.byteLength(raw));
    }
    for(const line of raw.split('\n')){
      if(!line)continue;
      const entry=JSON.parse(line);
      if(entry.driver){state.driver=entry.driver;state.fresh=true;state.explicit=true;}
      if(entry.thread)state.thread=entry.thread;
      if(entry.id){
        if(entry.state==='inflight')entry.state='unknown';
        this.indexReceipt(state,entry);
      }
    }
    this.states.set(sid,state);
    return state;
  }
  private indexReceipt(state:State,entry:Receipt){
    state.receipts.set(entry.id,entry);
    if(entry.state==='inflight'||entry.state==='unknown')state.open.set(entry.id,entry);
    else state.open.delete(entry.id);
    state.revision++;
  }
  private persist(sid:string,entry:Receipt|{driver:Driver}|{thread:string}){
    mkdirSync(this.root,{recursive:true});
    appendFileSync(this.file(sid),JSON.stringify(entry)+'\n',{mode:0o600,flush:true});
    if('id' in entry)this.indexReceipt(this.state(sid),entry);
  }
  driver(sid:string):Driver{
    const selected=this.state(sid).driver;
    return selected==='B'&&!this.available()?'A':selected;
  }
  thread(sid:string){return this.state(sid).thread;}
  bind(sid:string,thread:string){this.persist(sid,{thread});this.state(sid).thread=thread;}
  trackDispatch(sid:string,id:string){
    const flight=phoneDispatch.getStore();
    if(!flight||flight.sid!==sid)return;
    flight.signal.throwIfAborted();
    flight.id=id;
  }
  current(sid:string){return this.owners.get(sid);}
  pending(sid:string){return [...this.state(sid).open.values()];}
  begin(sid:string,turn:number,signal:AbortSignal){
    signal.throwIfAborted();
    if(this.switching.has(sid))throw Error('切换中');
    const state=this.state(sid);
    const old=this.current(sid);
    if(old && old.turn>turn)throw Error('旧回合');
    if(old?.turn===turn&&!old.signal.aborted)return old;
    this.revoke(sid);
    const stop=new AbortController();
    const owner:Owner={sid,turn,driver:this.driver(sid),epoch:++state.epoch,step:1,stop,
      signal:AbortSignal.any([signal,stop.signal]),retries:0,user:'',bCalls:0,bFailedCalls:0};
    this.owners.set(sid,owner);
    if(owner.driver==='B')this.remind(owner,true);
    return owner;
  }
  revoke(sid:string){
    const owner=this.current(sid);
    if(owner){owner.stop.abort();this.state(sid).epoch++;}
  }
  dispose(sid:string){this.revoke(sid);this.owners.delete(sid);this.states.delete(sid);}
  async select(sid:string,driver:Driver,cancel?:()=>void){
    if(!sid||!['291','A','B'].includes(driver))throw Error('会话或内核无效');
    if(driver==='B'&&!this.available())throw Error('B 尚未通过能力门禁验证');
    if(this.switching.has(sid))throw Error('切换中');
    const state=this.state(sid);
    if(driver===state.driver){
      if(!state.explicit){this.persist(sid,{driver});state.explicit=true;}
      return;
    }
    this.switching.add(sid);
    try{
      this.revoke(sid);
      cancel?.();
      // A revoked operation may still be queued behind a different session. It cannot pass check().
      let limit:NodeJS.Timeout|undefined;
      try{
        await Promise.race([Promise.allSettled([...this.active.values()].filter(x=>x.sid===sid).map(x=>x.job)),
          new Promise<void>(done=>{limit=setTimeout(done,1500);})]);
      }finally{clearTimeout(limit);}
      this.persist(sid,{driver});
      Object.assign(this.state(sid),{driver,fresh:true,explicit:true});
    }finally{this.switching.delete(sid);}
  }
  remind(owner:Owner,resuming=false){
    const remaining=this.pending(owner.sid).filter(r=>r.state==='unknown');
    if(!resuming&&!owner.pendingCheck&&!remaining.some(r=>r.turn===owner.turn))return;
    owner.pendingCheck=remaining.length?'仍有未核实操作，先回读：'+remaining.map(r=>r.id).join(','):undefined;
  }
  // Recover old resource hashes only from the original tool and exact argument digest, never from a guess.
  recover(owner:Owner,session:any){
    const missing=this.pending(owner.sid).filter(r=>!r.resource&&r.state==='unknown');
    if(!missing.length || typeof session?.eventAt!=='function')return;
    let turn:number|undefined;
    for(let i=0;i<session.seq;i++){
      const event=session.eventAt(i), d=event?.data;
      if(event?.type==='turn/start')turn=d.turn;
      if(event?.type!=='tool/call'||!missing.some(r=>r.tool===d.name))continue;
      let args:Data;
      try{args=JSON.parse(d.arguments);}catch{continue;}
      if(!args||typeof args!=='object')continue;
      const signature=digest(args);
      for(const r of missing){
        if((turn!==undefined&&turn!==r.turn)||r.tool!==d.name||r.digest!==signature||this.state(owner.sid).receipts.get(r.id)!==r)continue;
        const key=resource(d.name,args);
        if(key)this.persist(owner.sid,{...r,resource:key});
      }
    }
  }
  verifyNext(owner:Owner,id:string){
    owner.signal.throwIfAborted();
    const r=this.state(owner.sid).receipts.get(id);
    if(!r?.resource||r.state!=='unknown')throw Error('缺少可关联资源，保留未决');
    owner.proof=undefined;owner.proofFor=undefined;owner.verifyId=id;
  }
  reconcile(owner:Owner,id:string,verifiedPrefix:number){
    owner.signal.throwIfAborted();
    const r=this.state(owner.sid).receipts.get(id);
    if(!r||r.state!=='unknown'||!owner.proof||owner.proofFor!==r)throw Error('请先回读对应的实际业务状态');
    if(!Number.isInteger(verifiedPrefix)||verifiedPrefix<r.prefix||verifiedPrefix>r.steps.length)throw Error('前缀无效');
    this.persist(owner.sid,{...r,prefix:verifiedPrefix,proof:owner.proof,
      state:verifiedPrefix===r.steps.length?'confirmed':'unexecuted'});
    owner.proof=undefined;
    owner.proofFor=undefined;
    this.remind(owner,true);
  }
  checkpoint(owner:Owner,count:number){
    owner.signal.throwIfAborted();
    if(this.current(owner.sid)!==owner)throw Error('旧控制代次');
    const r=this.pending(owner.sid).find(x=>x.state==='inflight'&&x.tool==='phone_do_steps');
    if(r && count>r.prefix)this.persist(owner.sid,{...r,prefix:count});
  }
  async execute(owner:Owner,e:Data,next:()=>Promise<any>){
    const {sid,turn,step}=owner;
    const state=this.state(sid);
    const name=String(e.name);
    const args=e.arguments??{};
    const screen=VIRTUAL_SCREEN_TOOL.test(name);
    const key=opKeyOf(args);
    const check=()=>{owner.signal.throwIfAborted();e.signal.throwIfAborted();
      if(state.epoch!==owner.epoch||this.current(sid)!==owner)throw Error('旧控制代次');};
    check();
    if(name==='phone_do_steps'&&/^(reconcile|verify_next) /.test(args.script))return next();
    const settingRead=name==='system_shell'&&/^settings get (global|secure|system) [\w.-]+$/.test(String(args.command).trim());
    if((!screen&&!writes.test(name)&&!key)||settingRead){
      const observing=reads.test(name);
      const evidence=observing||settingRead||/^(read|file_fingerprint|clipboard_read)$/.test(name);
      const selected=owner.verifyId;
      const revision=state.revision;
      if(evidence){owner.verifyId=undefined;owner.proof=undefined;owner.proofFor=undefined;}
      const candidates=evidence?this.pending(sid).filter(r=>r.state==='unknown'&&r.resource&&(!selected||selected===r.id)):[];
      const read=observing?this.writer.then(async()=>{
        check();await this.fence.ready();check();
        return this.fence.run(sid,false,AbortSignal.any([owner.signal,e.signal]),next);
      }):next();
      if(observing)this.readers.add(read);
      const result=await read.finally(()=>this.readers.delete(read));
      check();
      // phone_view returns {text, image?}; the first line of text is Android's actual observation.
      const data=parse(name==='phone_view'&&typeof result.value?.text==='string'?{value:result.value.text}:result)??{};
      if(evidence&&!result.isError&&data.ok!==false&&!data.error&&!data.secure&&data.completed!==false&&
          (!settingRead||(data.exitCode??data.code??data.exit)===0)){
        const target=observing?appKey(data.app):resource(name,args);
        const matched=candidates.filter(r=>r.resource===target&&state.receipts.get(r.id)===r);
        if(matched.length===1&&state.revision===revision){
          owner.proof=digest([matched[0]!.id,result.value??result.content??null]);
          owner.proofFor=matched[0];
        }
        if(observing){state.fresh=false;owner.app=target??owner.app;this.remind(owner);}
      }
      return result;
    }
    const identity=owner.driver==='B'?[state.thread,e.callId]:[turn,step,e.callId];
    const id=digest([sid,name,key??identity]);
    const signature=digest(args);
    const inflight=this.active.get(id);
    if(inflight){
      if(inflight.digest!==signature)throw Error('同操作 ID 参数不一致');
      return inflight.job;
    }
    const steps=fingerprints(name,args);
    const run=async()=>{
      check();
      if(screen){await this.fence.ready();check();}
      const old=state.receipts.get(id);
      if(old&&old.digest!==signature)throw Error('同操作 ID 参数不一致');
      if(old?.state==='confirmed'||old?.prefix)throw Error('已有执行回执，请核实后仅执行剩余步骤');
      if(screen&&state.fresh&&/"(ref|x|y|observation_id)"\s*:/.test(JSON.stringify(args).replaceAll('\\','')))
        throw Error('控制权变化，请先重新观察');
      const conflict=this.pending(sid).find(r=>r.id===id||r.steps.some(x=>steps.includes(x)));
      if(conflict){
        owner.pendingCheck='先回读核实 '+conflict.id+' 的业务状态，禁止重放';
        throw Error(owner.pendingCheck);
      }
      if(screen&&steps.length>1&&[...state.receipts.values()].some(r=>r.prefix>0&&r.prefix<r.steps.length&&
          r.digest===signature&&r.state==='unexecuted'))throw Error('已有已执行前缀，仅执行剩余步骤');
      const record:Receipt={id,digest:signature,tool:name,turn,steps,prefix:0,state:'inflight',resource:resource(name,args,owner.app)};
      this.persist(sid,record);
      owner.proof=undefined;owner.proofFor=undefined;owner.verifyId=undefined;
      try{
        const result=await this.fence.run(sid,screen,AbortSignal.any([owner.signal,e.signal]),next);
        const data=parse(result)??{};
        const rows:Data[]=Array.isArray(data.results)?data.results:[];
        const failed=rows.findIndex(x=>!x.ok||x.met===false||/received; no visible change|no_effect/.test(x.detail??''));
        const reason=String(data.reason??data.error??result.error?.message??'');
        const revoked=screen&&(!!data.user_takeover||data.result==='stopped'||/user_takeover|display changed|^stopped(?:$|:)/i.test(reason)||
          data.stop==='stopped'||data.stop==='scroll_failed'&&/user_takeover|display changed|^stopped(?:$|:)/i.test(data.detail??''));
        const uncertain=revoked||result.isError||data.ok===false||data.completed===false||failed>=0||
          (data.effect==='no_effect'&&!rows.at(-1)?.met);
        const proved=failed<0?(uncertain?Math.max(0,rows.length-1):rows.length):failed;
        const prefix=Math.max(state.receipts.get(id)!.prefix,data.local_prefix??proved);
        const missed=screen&&/missing or ambiguous|target .*not found|stale|declined/i.test(reason);
        const lost=owner.signal.aborted||e.signal.aborted;
        const status=lost?'unknown':!uncertain?'confirmed':missed?'unexecuted':'unknown';
        const app=screen?appKey(data.app):undefined;
        if(app&&!lost)owner.app=app;
        this.persist(sid,{...record,resource:app??record.resource,state:status,prefix:status==='confirmed'?steps.length:prefix,
          proof:digest(result.value??result.content??null)});
        if(revoked&&!lost&&this.current(sid)===owner&&state.epoch===owner.epoch){
          state.fresh=true;
          this.revoke(sid);
        }
        check();
        this.remind(owner);
        if(screen&&missed&&!owner.pendingCheck)owner.pendingCheck='重新定位并只重算后缀';
        return result;
      }catch(error){
        const last=state.receipts.get(id)!;
        if(last.state==='inflight'){
          this.persist(sid,{...last,state:'unknown'});
          this.remind(owner);
          if(screen&&/user_takeover|display changed|^stopped(?:$|:)/i.test(String((error as Error)?.message))&&
              this.current(sid)===owner&&!owner.signal.aborted){state.fresh=true;this.revoke(sid);}
        }
        throw error;
      }
    };
    const job=(screen?Promise.allSettled([this.writer,...this.readers]):Promise.resolve()).then(run);
    const active={sid,digest:signature,job};
    this.active.set(id,active);
    if(screen)this.writer=job.then(()=>{},()=>{});
    try{return await job;}finally{this.active.delete(id);}
  }
}
export { type Driver, type Owner, digest } from './session-keys.js';
