import {dashboard} from './dashboard.js';
import {existsSync} from 'node:fs';
import {readFile,writeFile,mkdir,rename,realpath,copyFile,chmod,unlink} from 'node:fs/promises';
import {createHash,randomUUID} from 'node:crypto';
import {join,dirname} from 'node:path';
import {fileURLToPath} from 'node:url';
import type {} from '../hoshino-memory-local/index.js';
import type {Context,Provider} from '../../node-host/src/platform.js';
import type {} from '../hoshino-m2/index.js';
import type {} from '../hoshino-unified/index.js';
import type {} from '../hoshino-quota-router/index.js';
import {bootstrap,type Policy} from './bootstrap.js';
import {fusionRouter,history,userInput,type Core} from './fusion-router.js';
import {AppServer} from './app-server.js';
import {ResponsesGateway} from './responses-gateway.js';
import {serveTool} from './native-tools.js';

type Row={sid:string;server:AppServer;gateway:ResponsesGateway;signature:string;active:boolean;epoch:number;used:number;policy:Policy};
const sha=(s:string)=>createHash('sha256').update(s).digest('hex');
const hashProviders=(p:Provider[])=>sha(JSON.stringify(p.map(x=>[x.id,x.type,x.models,x.baseURL,x.apiKey])));
export class CodexRuntime{
  readonly choices=new Map<string,Core>();
  readonly rows=new Map<string,Row>();
  private base:string;
  private binary:string;
  private last=new Map<string,{core:string;reason?:string;elapsedMs?:number}>();
  private closed=false;
  private writing=Promise.resolve();
  private prewarm?:Promise<void>;
  private warmId='__warm__';
  constructor(readonly ctx:Context){
    const b=ctx.androidBridge.bootstrap;
    this.base=join(b.selfHome??join(b.home,'hoshino'),'codex');
    this.binary=process.env.HOSHINO_CODEX_BIN||'/opt/codex/bin/codex';
  }
  get enabled(){
    return !this.closed&&!this.ctx.androidBridge.bootstrap.safeMode&&this.ctx.hoshinoUnified.switches.get('embeddedCodex')&&existsSync(this.binary);
  }
  private async providers(){
    const rows=await this.ctx.androidBridge.call<Provider[]>('providers');
    return Array.isArray(rows)?rows.filter(x=>x.models?.length&&x.id):[];
  }
  async start(){
    try{
      const choices=JSON.parse(await readFile(join(this.base,'choices.json'),'utf8'));
      for(const [sid,c] of Object.entries(choices))if(c==='codex'||c==='dsh')this.choices.set(sid,c);
    }catch{}
    if(!this.enabled||process.argv.includes('--self-document-only'))return;
    this.prewarm=(async()=>{
      const providers=await this.providers(),p=providers[0];
      if(!p||this.closed)return;
      await this.acquire(this.warmId,p.id,p.models[0]!,this.ctx.androidBridge.bootstrap.workspace,providers);
    })().catch(()=>{this.last.set(this.warmId,{core:'dsh',reason:'预热未完成'});});
    this.ctx.fiber.task(()=>this.prewarm!);
  }
  private policy(sid:string):Policy{
    const options=this.ctx.mobilePolicy.options.get(sid);
    if(options?.planMode||options?.tier==='read-only')return 'read-only';
    return this.ctx.mobileM2.noApproval(sid)?'none':'manual';
  }
  private async acquire(sid:string,provider:string,model:string,cwd:string,providers:Provider[]){
    const workspace=await realpath(cwd);
    const policy=this.policy(sid);
    const signature=sha(JSON.stringify([workspace,policy,provider,model,hashProviders(providers)]));
    const old=this.rows.get(sid);
    if(old?.active)throw Error('当前会话已有任务');
    if(old?.server.ready&&old.signature===signature)return old;
    if(old)this.release(old);
    const warmed=this.rows.get(this.warmId);
    if(sid!==this.warmId&&warmed?.signature===signature&&warmed.server.ready&&!warmed.active){
      this.rows.delete(this.warmId);
      warmed.sid=sid;this.rows.set(sid,warmed);
      return warmed;
    }
    if(warmed&&sid!==this.warmId)this.release(warmed);
    if(!this.enabled)throw Error('执行器当前不可用');
    const gateway=new ResponsesGateway(this.ctx.hoshinoQuota);
    const port=await gateway.listen();
    const home=join(this.base,sha((sid===this.warmId?randomUUID():sid)+signature).slice(0,24));
    let row:Row;
    const server=new AppServer({binary:this.binary,workspace,home,model,policy,appVersion:this.ctx.androidBridge.release.info.appVersion,
      approve:async(title,detail)=>!!await this.ctx.hoshinoUnified.seams?.approve({
        sessionId:row.sid,kind:'command',title,command:detail,cwd:workspace})},gateway);
    row={sid,policy,server,gateway,signature,active:false,epoch:0,used:Date.now()};
    this.rows.set(sid,row);
    gateway.binding={model,provider,providers,
      prepare:async(req,signal)=>{
        // One authoritative identity per outbound request, including prewarmed and forked threads.
        const stamp=this.ctx.androidBridge.release.statement;
        const instructions=typeof req.instructions==='string'?req.instructions:'';
        if(!instructions.includes(stamp))req.instructions=[instructions,stamp].filter(Boolean).join('\n\n');
        const lens=this.ctx.get('hoshinoContext')?.lens;
        if(lens&&Array.isArray(req.input)){
          const pref=lens.preferences.get(row.sid);
          // A DSH prompt already includes its pin. Native follow-up requests only need tool trimming.
          if(pref.trim)req.input=lens.projectNative(row.sid,req.input);
        }
        if(Array.isArray(req.input))req.input=this.ctx.get('hoshinoCraft')?.project(row.sid,req.input,true)??req.input;
        if(Array.isArray(req.input))req.input=this.ctx.get('hoshinoMemory')?.project(row.sid,req.input,true,workspace)??req.input;
        const cache=this.ctx.get('hoshinoContext')?.lens.observe(row.sid+'@codex',model,req.instructions,req.tools);
        if(cache&&!req.prompt_cache_key)req.prompt_cache_key=cache;
        const diet=this.ctx.get('hoshinoDiet');
        if(!diet||!this.ctx.hoshinoUnified.switches.get('rtkPipe')||!Array.isArray(req.input))return;
        const shells=new Set(req.input.filter((i:any)=>['exec_command','shell','shell_command','write_stdin'].includes(i.name)).map((i:any)=>i.call_id));
        for(const msg of req.input){
          if(!shells.has(msg.call_id)||msg.type!=='function_call_output'||typeof msg.output!=='string'||msg.output.length<1800)continue;
          const exit=msg.output.match(/(?:Process exited with code|exit code[:=]?)\s*(\d+)/i);
          if(!exit||msg.output.includes('artifact://log/'))continue;
          try{msg.output=(await diet.pack(row.sid,msg.output,Number(exit[1]),signal)).text;}catch{signal.throwIfAborted();}
        }
      },
      key:async (p,fresh=false)=>{
        if(!p.apiKey)return '';
        const hit=await this.ctx.androidBridge.call<{value?:string}>('credential',{ref:p.apiKey,fresh});
        if(!hit.value)throw Error('账号不可用');
        return hit.value;
      },
      mcp:(msg,signal)=>serveTool(this.ctx,row.sid,msg,signal,row.active&&this.policy(row.sid)===row.policy,row.epoch)};
    try{
      const mcp=join(dirname(fileURLToPath(import.meta.url)),'../../codex-native-mcp.js');
      await bootstrap({workspace,home,model,port,policy,node:process.execPath,mcp});
      if(this.closed)throw Error('内核已关闭');
      await server.start();return row;
    }catch(e){this.release(row);throw e;}
  }
  checkpoint(sid:string){
    const r=this.rows.get(sid),threadId=r?.server.threadId,lastTurnId=r?.server.lastTurnId;
    if(!r||!threadId||!lastTurnId||!r.gateway.binding)return;
    return {threadId,lastTurnId,provider:r.gateway.binding.provider,model:r.gateway.binding.model,
      home:r.server.o.home,rollout:r.server.rollout};
  }
  async forkInto(sid:string,cwd:string,p:{threadId:string;lastTurnId:string;provider:string;model:string;home:string;rollout?:string}){
    if(!p.home.startsWith(this.base+'/')||!p.rollout||!p.rollout.startsWith(p.home+'/sessions/'))throw Error('没有可在本机恢复的 Codex 历史');
    const path=await realpath(p.rollout);
    if(!path.startsWith(await realpath(p.home)+'/sessions/')||!path.endsWith('.jsonl'))throw Error('分支来源不在当前应用的会话库');
    const providers=await this.providers();
    if(!providers.some(v=>v.id===p.provider&&v.models.includes(p.model)))throw Error('原账号或模型当前不可用');
    const row=await this.acquire(sid,p.provider,p.model,cwd,providers);
    // The upstream store resolves fork sources relative to its own CODEX_HOME. Only an app-owned
    // project transcript is staged, never configuration or authentication. Nothing is shared by reference.
    const rel=path.slice((await realpath(p.home)).length+1);
    if(!/^sessions\/\d{4}\/\d\d\/\d\d\/rollout-[\w:T-]+\.jsonl$/.test(rel)||!rel.endsWith('-'+p.threadId+'.jsonl')){
      this.release(row);throw Error('分支历史与当前项目不一致');
    }
    const staged=join(row.server.o.home,rel);
    let created=false;
    try{
      await mkdir(dirname(staged),{recursive:true,mode:0o700});
      if(!((await realpath(dirname(staged)))+'/').startsWith((await realpath(row.server.o.home))+'/sessions/'))throw Error('分支暂存目录无效');
      await copyFile(path,staged,1);created=true;await chmod(staged,0o600);
      const id=await row.server.thread(p.threadId,{path:staged,lastTurnId:p.lastTurnId});
      row.used=0;return id;
    }catch(e){this.release(row);throw e;}
    finally{if(created)await unlink(staged).catch(()=>{});}
  }
  async review(sid:string,signal:AbortSignal){
    const row=this.rows.get(sid);
    if(!row?.server.threadId||row.active||row.policy!==this.policy(sid))return {status:'unavailable'};
    row.active=true;row.gateway.binding!.signal=signal;
    try{
      const result=await row.server.review(signal);
      const body=this.ctx.get('hoshinoDiet')?.redact(result)??'';
      const severe=(body.match(/\[P[01]\]|"priority"\s*:\s*[01]\b/gi)??[]).length;
      return {status:'received',severe,sha256:sha(result),summary:body.slice(0,900)};
    }finally{row.active=false;if(row.gateway.binding)row.gateway.binding.signal=undefined;}
  }
  private release(row:Row){
    if(this.rows.get(row.sid)===row)this.rows.delete(row.sid);
    row.server.close();row.gateway.close();
  }
  stop(sid?:string){
    for(const row of this.rows.values())if(!sid||row.sid===sid)this.release(row);
  }
  dispose(){this.closed=true;this.stop();}
  status(sid=''){
    const row=this.rows.get(sid)??this.rows.get(this.warmId);
    return {runtime:this.ctx.androidBridge.release.info,embedded:this.enabled,ready:row?.server.ready??false,version:this.ctx.androidBridge.release.info.codexVersion,choice:this.choices.get(sid)??'auto',
      sessions:this.rows.size,active:row?.active??false,policy:this.policy(sid),gateway:row?.gateway.stats,
      last:this.last.get(sid)??this.last.get(this.warmId),accounts:this.ctx.hoshinoQuota.pool.view()};
  }
  async scoped<T>(sid:string,core:'dsh'|'codex',fn:()=>Promise<T>){
    if(!sid||this.rows.get(sid)?.active||this.choices.has(sid))throw Error('仅适用新建分支');
    if(core==='codex'&&!this.enabled)throw Error('需启用内置 Codex');
    this.choices.set(sid,core);
    try{return await fn();}finally{this.choices.delete(sid);}
  }
  async control(q:Record<string,unknown>){
    const sid=String(q.sessionId??'');
    if(['dashboard','preferences','assets','capsule','changes','media-timeline','project-view'].includes(String(q.op)))return dashboard(this.ctx,this,sid,q);
    if(q.op==='missions')return this.ctx.get('hoshinoMissions')?.control(sid,q);
    if(q.op==='db')return this.ctx.get('hoshinoDb')?.control(sid,q);
    if(q.op==='netlab')return this.ctx.get('hoshinoLab')?.control(sid,q);
    if(q.op==='hive')return this.ctx.get('hoshinoPeers')?.control(sid,q);
    if(q.op==='mesh')return this.ctx.get('hoshinoMesh')?.control(q);
    if(q.op==='travel'){
      const timeline=this.ctx.get('hoshinoTimeline');
      if(!timeline||!sid)throw Error('会话快照未就绪');
      if(q.action==='fork')return timeline.fork(sid,Number(q.seq),String(q.label??'分支'));
      if(q.action==='compare')return timeline.compare(String(q.left),String(q.right));
      return timeline.list(sid);
    }
    if(q.op==='review')return this.review(sid,AbortSignal.timeout(300000));
    if(q.op==='select'){
      if(!sid||sid.length>256||!['auto','dsh','codex'].includes(String(q.core)))throw Error('无效的内核选择');
      if(this.rows.get(sid)?.active)throw Error('请在本轮结束后切换');
      const core=q.core as Core;
      if(core==='auto')this.choices.delete(sid);else this.choices.set(sid,core);
      this.writing=this.writing.catch(()=>{}).then(async()=>{
        await mkdir(this.base,{recursive:true,mode:0o700});
        const tmp=join(this.base,randomUUID()+'.tmp');
        await writeFile(tmp,JSON.stringify(Object.fromEntries(this.choices)),{mode:0o600});
        await rename(tmp,join(this.base,'choices.json'));
      });
      await this.writing;
    }
    if(q.op==='stop'){this.stop(sid||undefined);this.ctx.get('studioRuntime')?.stop(sid||undefined);}
    if(q.op==='fork'&&sid){
      const row=this.rows.get(sid);
      if(!row?.server.threadId||row.active)throw Error('当前线程不可分支');
      return {threadId:await row.server.thread(row.server.threadId)};
    }
    if(q.op==='accounts')for(const p of await this.providers())this.ctx.hoshinoQuota.pool.entry(p.id);
    return this.status(sid);
  }
  route(options:any,signal:AbortSignal,cwd:string,images:()=>Promise<Array<{url:string}>>,next:()=>AsyncIterable<any>){
    const sid=String(options.sessionId),choice=this.choices.get(sid)??'auto';
    const flags=this.ctx.mobilePolicy.options.get(sid);
    const text=userInput(options.messages??[]);
    const core=fusionRouter({text,choice,available:this.enabled,chat:flags?.mode==='chat',purpose:options.purpose,
      customRole:!!this.ctx.get('hoshinoCustomAi')?.profileForSession(sid)});
    if(core==='dsh'){
      if(this.rows.get(sid)?.server.threadId)this.stop(sid);
      this.last.set(sid,{core});return next();
    }
    return this.stream(options,signal,cwd,images,next,text);
  }
  private async *stream(options:any,signal:AbortSignal,cwd:string,images:()=>Promise<Array<{url:string}>>,next:()=>AsyncIterable<any>,text:string){
    const sid=String(options.sessionId),start=performance.now();
    let row:Row|undefined;
    try{
      if(this.prewarm)await this.prewarm;
      signal.throwIfAborted();
      const providers=await this.providers();
      const models=providers.find(p=>p.id===options.provider)?.models??[];
      const model=this.ctx.hoshinoQuota.resolveTier(sid,options.model,models);
      row=await this.acquire(sid,options.provider,model,cwd,providers);
      if(!row.server.threadId)await row.server.thread();
    }catch(cause){
      const code = ['AGENTS.md','MCP','RPC','配置','权限','启动','就绪','超时'].find(x=>String(cause).includes(x))??(cause instanceof Error?cause.name:'Error');
      if(row)this.release(row);
      signal.throwIfAborted();
      this.last.set(sid,{core:'dsh',reason:'Codex 尚未就绪，使用本机 DSH · '+code});
      if(this.choices.get(sid)==='codex')throw Error('内置 Codex 无法启动，检查工作区和权限模式');
      yield*next();return;
    }
    const active=row;
    active.active=true;active.epoch=Date.now();active.gateway.binding!.signal=signal;
    this.last.set(sid,{core:'codex'});
    const queue:string[]=[];let wake:(()=>void)|undefined,done=false,error:any,final='',usage:any;
    try{
      const prompt=active.used===0?text:history(options.messages??[],text);
      const media=(await images()).map(i=>i.url);
      void active.server.turn(prompt,signal,delta=>{queue.push(delta);wake?.();},media,options.reasoningEffort,
        line=>this.ctx.hoshinoUnified.seams?.progress(sid,line)).then(r=>{final=r.text;usage=r.usage;},e=>{error=e;})
        .finally(()=>{done=true;wake?.();});
      let sent=false;
      while(!done||queue.length){
        if(!queue.length){await new Promise<void>(r=>{wake=r;});continue;}
        if(!sent)yield {type:'block-start',index:0,blockType:'text'};
        sent=true;yield {type:'text-delta',index:0,text:queue.shift()!};
      }
      if(error)throw error;
      if(!sent)yield {type:'block-start',index:0,blockType:'text'};
      if(!sent&&final)yield {type:'text-delta',index:0,text:final};
      yield {type:'block-end',index:0,block:{type:'text',text:final}};
      if(usage)yield {type:'usage',usage:{inputTokens:Math.max(0,(usage.inputTokens??0)-(usage.cachedInputTokens??0)),cacheReadTokens:usage.cachedInputTokens??0,
        cacheWriteTokens:0,outputTokens:usage.outputTokens??0}};
      active.used=0;
      this.last.set(sid,{core:'codex',elapsedMs:Math.round(performance.now()-start)});
      yield {type:'finish',reason:{kind:'stop'}};
    }finally{
      active.active=false;
      if(!done||signal.aborted||error)this.release(active);
      else active.gateway.binding!.signal=undefined;
    }
  }
}
