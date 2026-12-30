import {spawn,type ChildProcessWithoutNullStreams} from 'node:child_process';
import {readdir,rm} from 'node:fs/promises';
import {mkdtempSync} from 'node:fs';
import {createInterface} from 'node:readline';
import {dirname,delimiter,join} from 'node:path';
import type {Policy} from './bootstrap.js';
import type {ResponsesGateway} from './responses-gateway.js';

type Pending={resolve:(v:any)=>void;reject:(e:Error)=>void;timer:NodeJS.Timeout};
export interface Settings{
  appVersion?:string;binary:string;workspace:string;home:string;policy:Policy;model:string;
  approve?:(title:string,detail:string)=>Promise<boolean>;
}
export class AppServer {
  private proc?:ChildProcessWithoutNullStreams;
  private pending=new Map<number,Pending>();
  private callbacks=new Set<(method:string,p:any)=>void>();
  private counter=0;
  private initialized=false;
  private closed=false;
  threadId?:string;
  lastTurnId?:string;
  rollout?:string;
  get ready(){return this.initialized&&!this.closed;}
  constructor(readonly o:Settings,readonly gateway:ResponsesGateway){}
  async start(){
    const env:NodeJS.ProcessEnv={
      PATH:[dirname(process.execPath),'/usr/bin',dirname(this.o.binary),'/bin','/usr/local/bin'].join(delimiter),
      HOME:this.o.home,XDG_RUNTIME_DIR:this.o.home,LANG:'C.UTF-8',CODEX_HOME:this.o.home,
      HOSHINO_INTERNAL_GATEWAY_TOKEN:this.gateway.token,HOSHINO_MCP_TOKEN:this.gateway.mcpToken,
      HOSHINO_MCP_ENDPOINT:this.gateway.base+'/mcp',OPENBLAS_NUM_THREADS:'1',DSH_TELEMETRY_DISABLED:'1'
    };
    // Codex refuses to create the arg0 helpers if its permanent home IS its temp root.
    // Isolate scratch space per child so closing a stale process cannot clean up another's files.
    if(this.closed||this.proc)throw Error('Codex 实例已启动或关闭');
    const scratch=mkdtempSync(join(this.o.home,'.run-'));
    env.TMPDIR=scratch;
    env.XDG_RUNTIME_DIR=scratch;
    const cleanup=()=>{void rm(scratch,{force:true,recursive:true,maxRetries:3}).catch(()=>{});};
    for(const k of ['LD_PRELOAD','LD_LIBRARY_PATH','SSL_CERT_FILE'])if(process.env[k])env[k]=process.env[k];
    let proc:ChildProcessWithoutNullStreams;
    try {
      proc=this.proc=spawn(this.o.binary,['app-server','--listen','stdio://'],{
        cwd:this.o.workspace,env,stdio:['pipe','pipe','pipe'],detached:true});
    } catch(e){cleanup();throw e;}
    proc.once('close',cleanup);
    proc.stderr.resume(); // Never forward unfiltered diagnostics, prompts, paths or headers.
    proc.on('error',()=>this.end('Codex 进程启动失败'));
    proc.on('close',code=>this.end('Codex 已退出 ('+code+')'));
    proc.stdin.on('error',()=>this.end('Codex 输入通道已断开'));
    createInterface({input:proc.stdout}).on('line',line=>{
      try{this.onLine(JSON.parse(line));}catch{this.end('Codex 返回无效消息');}
    });
    const init=await this.request('initialize',{clientInfo:{name:'hoshino_harness',version:this.o.appVersion??'dev'},
      capabilities:{experimentalApi:true}},20000);
    this.write({method:'initialized',params:{}});
    this.initialized=true;
    return init;
  }
  private end(message:string){
    if(this.closed)return;
    this.closed=true;
    for(const entry of this.pending.values()){clearTimeout(entry.timer);entry.reject(Error(message));}
    this.pending.clear();
    for(const cb of this.callbacks)cb('server/exit',{message});
    this.callbacks.clear();
  }
  close(){
    this.end('Codex 已停止');
    const proc=this.proc;
    if(!proc?.pid||proc.exitCode!==null)return;
    const kill=(signal:NodeJS.Signals)=>{
      if(proc.exitCode!==null||proc.signalCode!==null)return;
      try{process.kill(-proc.pid!,signal);}catch{proc.kill(signal);}
    };
    kill('SIGTERM');setTimeout(()=>kill('SIGKILL'),600).unref();
  }
  private write(message:object){
    if(this.closed||!this.proc)throw Error('Codex 未启动');
    this.proc.stdin.write(JSON.stringify(message)+'\n');
  }
  request(method:string,params:object,timeout=30000):Promise<any>{
    const id=++this.counter;
    return new Promise((resolve,reject)=>{
      const timer=setTimeout(()=>{this.pending.delete(id);reject(Error('Codex 操作超时 '+method));},timeout);
      this.pending.set(id,{resolve,reject,timer});
      try{this.write({method,params,id});}catch(e){clearTimeout(timer);this.pending.delete(id);reject(e);}
    });
  }
  private onLine(m:any){
    if(m.method&&m.id!=null){void this.reply(m).catch(()=>this.close());return;}
    if(m.method){for(const cb of this.callbacks)cb(m.method,m.params);return;}
    const job=this.pending.get(m.id);if(!job)return;
    clearTimeout(job.timer);this.pending.delete(m.id);
    if(m.error)job.reject(Error('Codex RPC '+m.error.code+': '+String(m.error.message).slice(0,440)
      .replace(/(?:Bearer\s+|sk-)[\w.\/+-]+|[a-f0-9]{48,}/gi,'[redacted]')));
    else job.resolve(m.result);
  }
  private async reply({id,method,params}:any){
    if(['item/commandExecution/requestApproval','item/fileChange/requestApproval'].includes(method)){
      const allow=this.o.policy==='none'||this.o.policy==='manual'&&
        await this.o.approve?.(method,String(params.command??params.reason??'').slice(0,1000));
      this.write({id,result:{decision:allow?'accept':'decline'}});return;
    }
    if(method==='mcpServer/elicitation/request'){
      // The trusted in-process bridge only supports tool approvals. Its calls still pass
      // through DSH's per-tool filters, tier checks, approvals and operation ledger.
      const local=params.serverName==='hoshino_native'&&['form','openai/form'].includes(params.mode);
      const allow=local && (this.o.policy==='none'||await this.o.approve?.('hoshino_native',String(params.message??'').slice(0,512)));
      this.write({id,result:{action:allow?'accept':'decline',content:allow?{}:null}});return;
    }
    if(method==='item/permissions/requestApproval'){
      this.write({id,result:{permissions:this.o.policy==='none'?params.permissions:{},scope:'turn'}});return;
    }
    this.write({id,error:{code:-32601,message:'Unsupported request'}});
  }
  async thread(fork?:string,cut?:{lastTurnId:string;path?:string}){
    const params={model:this.o.model,modelProvider:'hoshino_gateway',cwd:this.o.workspace,
      approvalPolicy:this.o.policy==='none'?'never':'on-request',
      sandbox:this.o.policy==='none'?'danger-full-access':'read-only'};
    let result;
    const method=fork?'thread/fork':'thread/start';
    const payload=fork?{...params,threadId:fork,...cut}:params;
    try{result=await this.request(method,payload);}
    catch(e){
      // In a nested read-only environment the host may not support file discovery.
      // Never suppress instructions in a project that actually contains files.
      if(this.o.policy!=='read-only'||!String(e).includes('failed to load AGENTS.md')||
          (await readdir(this.o.workspace)).length!==0)throw e;
      result=await this.request(method,{...payload,config:{project_doc_max_bytes:0}});
    }
    this.rollout=result.thread.path??undefined;
    this.lastTurnId=cut?.lastTurnId;
    this.threadId=result.thread.id;return this.threadId!;
  }
  async review(signal:AbortSignal){
    const threadId=this.threadId;
    if(!threadId)throw Error('尚未建立 Codex 线程');
    signal.throwIfAborted();
    return new Promise<string>((resolve,reject)=>{
      // Inline review can publish a separate review thread and a nested turn.
      // Track review lifecycle events instead of matching only the outer turn ID.
      const threads=new Set([threadId]);
      const early:Array<[string,any]>=[];
      let active='',started=false,closed=false;
      const finish=(error?:Error,report?:string)=>{
        if(closed)return;
        closed=true;clearTimeout(timer);signal.removeEventListener('abort',cancel);this.callbacks.delete(listen);
        if(error)reject(error);else if(report?.trim())resolve(report);else reject(Error('未收到审查结果'));
      };
      const cancel=()=>{
        if(active)void this.request('turn/interrupt',{threadId,turnId:active},2000).catch(()=>this.close());
        else this.close();
        finish(Error('审查被中止'));
      };
      const timer=setTimeout(cancel,150000);
      const listen=(method:string,p:any)=>{
        if(method==='server/exit')return finish(Error('审查执行器已停止'));
        if(closed)return;
        if(!started){if(early.length<256&&['item/completed','turn/completed'].includes(method))early.push([method,p]);return;}
        if(!threads.has(p?.threadId))return;
        if(method==='item/completed'&&p.item?.type==='exitedReviewMode')return finish(undefined,String(p.item.review??''));
        if(method==='turn/completed'&&p.turn?.id===active&&p.turn.status!=='completed')finish(Error('审查未完成'));
      };
      this.callbacks.add(listen);signal.addEventListener('abort',cancel,{once:true});
      void this.request('review/start',{threadId,target:{type:'uncommittedChanges'},delivery:'inline'})
        .then(v=>{
          active=v.turn.id;if(v.reviewThreadId)threads.add(v.reviewThreadId);
          started=true;for(const [m,p] of early)listen(m,p);
        },finish);
    });
  }
  async turn(text:string,signal:AbortSignal,delta:(s:string)=>void,images:string[]=[],effort?:string,progress?:(s:string)=>void){
    signal.throwIfAborted();
    const threadId=this.threadId??await this.thread();
    let turnId='',result='',last='',usage:any;
    const abort=()=>{
      if(turnId&&!this.closed)void this.request('turn/interrupt',{threadId,turnId},2000).catch(()=>this.close());
      else this.close();
    };
    return new Promise<{text:string;usage:any}>((resolve,reject)=>{
      const finish=(error?:Error)=>{
        clearTimeout(timer);signal.removeEventListener('abort',cancel);this.callbacks.delete(listen);
        if(error)reject(error);else resolve({text:result||last,usage});
      };
      const cancel=()=>{abort();finish(Error('本次执行已中断'));};
      const timer=setTimeout(cancel,3600000);
      const listen=(method:string,p:any)=>{
        if(method==='server/exit')return finish(Error('Codex 执行器已停止'));
        if(p?.threadId!==threadId)return;
        if(method==='turn/started')turnId=p.turn.id;
        if(p.turnId&&turnId&&p.turnId!==turnId)return;
        if(method==='turn/completed'&&p.turn.status==='completed')this.lastTurnId=p.turn.id;
        if(method==='item/agentMessage/delta'){result+=p.delta;delta(p.delta);}
        if(method==='item/completed'&&p.item?.type==='agentMessage')last=p.item.text??'';
        if(method==='thread/tokenUsage/updated')usage=p.tokenUsage?.last;
        if(method==='item/started'&&p.item?.type!=='agentMessage')progress?.(p.item?.type??'Codex');
        if(method==='item/mcpToolCall/progress')progress?.(p.message??'MCP');
        if(method==='turn/completed'&&(!turnId||turnId===p.turn.id))
          finish(p.turn.status==='completed'?undefined:Error('Codex 执行未完成 '+p.turn.status+' '+(p.turn.error?.codexErrorInfo?.type??'')));
      };
      this.callbacks.add(listen);
      signal.addEventListener('abort',cancel,{once:true});
      if(signal.aborted){cancel();return;}
      void this.request('turn/start',{threadId,input:[{type:'text',text,text_elements:[]},...images.map(url=>({type:'image',url}))],
        ...(['none','minimal','low','medium','high','xhigh'].includes(effort??'')?{effort}:{})}).then(v=>{turnId=v.turn.id;},finish);
    });
  }
}
