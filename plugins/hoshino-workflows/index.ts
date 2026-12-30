import {defineTool,type ToolStep} from '@deepseek-ai/dsh-tools';
import type {ToolCallId,UserMessage} from '@deepseek-ai/dsh-llm';
import type {Agent} from '@deepseek-ai/dsh-agent';
import type {SessionId} from '@deepseek-ai/dsh-session';
import {createHash,randomUUID} from 'node:crypto';
import {mkdirSync,readFileSync,renameSync,writeFileSync} from 'node:fs';
import {join} from 'node:path';
import {parseDocument,stringify as yamlStringify} from 'yaml';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/index.js';
import {AsyncLocalStorage} from 'node:async_hooks';
import {performance} from 'node:perf_hooks';
import {capabilityGroups,executeWorkflow,knownTarget,record,validateWorkflow,type Args,type Workflow} from './plan.js';

export const name='hoshino-workflows';
export const inject=['androidBridge','tools','agents','hoshinoUnified'];
declare module '@deepseek-ai/cordis' {
  interface Context {
    hoshinoWorkflows: {
      manage(op: string, request: Record<string,unknown>): unknown;
      currentStep(agentId: string | undefined, tool: string, callId: ToolCallId): { outerCallId?: ToolCallId } | undefined;
    };
  }
}
type Audit = {
  id: string; revision?: string; started: number; run: string; state: string;
  steps: {id:string;tool:string;ok:boolean}[]; elapsedMs?:number;
};

const revision = (workflow: Workflow) => createHash('sha256').update(JSON.stringify(workflow)).digest('hex');

export function apply(ctx: Context) {
  const unregister=ctx.hoshinoUnified.component('capability-workflows','signals','任务能力目录与可组合的本地流程',
    ['plugins/hoshino-workflows/index.ts','plugins/hoshino-workflows/plan.ts'],{status:()=>({domains:Object.keys(capabilityGroups).length})});
  ctx.effect(()=>unregister);
  const home=ctx.androidBridge.bootstrap.selfHome??join(ctx.androidBridge.bootstrap.home,'hoshino');
  const directory=join(home,'workflows');
  const file=join(directory,'workflows.json');
  const audit=join(directory,'runs.json');
  const jobs=new Map<string,AbortController>();
  const running=new Set<string>();
  function read<T>(path: string): T[] {
    try { return JSON.parse(readFileSync(path,'utf8')) as T[]; }
    catch (issue) {
      if ((issue as NodeJS.ErrnoException).code==='ENOENT') return [];
      throw Error('本机流程文件读不到，请先检查存储');
    }
  }
  function write(path: string, value: unknown) {
    mkdirSync(directory,{recursive:true,mode:0o700});
    writeFileSync(path+'.tmp',JSON.stringify(value),{mode:0o600});
    renameSync(path+'.tmp',path);
  }
  function persist(row: Audit) {
    const rows = read<Audit>(audit).filter(seen => seen.run !== row.run);
    write(audit,[row,...rows].slice(0,60));
  }
  function spawnDirect(workflow: Workflow, input: Args, run: string) {
    if (jobs.size >= 3) throw Error('正在运行的流程过多');
    const controller = new AbortController();
    const row: Audit = {id:workflow.id,revision:revision(workflow),started:Date.now(),run,state:'running',steps:[]};
    persist(row);
    jobs.set(run, controller);
    void (async () => {
      try {
        const handle = await ctx.agents.create({
          sessionId:randomUUID() as SessionId,
          meta:{cwd:ctx.androidBridge.bootstrap.workspace},
          signal:controller.signal,
        });
        try {
          await runWorkflow(workflow,input,handle.agent,controller.signal,row);
        } finally {
          await handle.dispose();
        }
      } catch {
        row.state = controller.signal.aborted ? 'cancelled' : 'stopped';
        persist(row);
      } finally { jobs.delete(run); }
    })().catch(error => ctx.logger.warn('Could not persist local workflow status', String(error)));
  }
  function manage(op: string, request: Record<string,unknown>): unknown {
    const rows=read<Workflow>(file);
    if(op==='list') return {items:rows.map(workflow => ({...workflow,revision:revision(workflow)})),
      runs:read<Audit>(audit).map(row => row.state==='running'&&!running.has(row.run)&&!jobs.has(row.run)?
        {...row,state:'interrupted'}:{...row,canCancel:jobs.has(row.run)})};
    if(op==='yaml'||op==='skill-request'){
      const workflow=rows.find(row=>row.id===request.id);
      if(!workflow)throw Error('找不到这个流程');
      if(op==='yaml')return {text:yamlStringify(workflow)};
      if(!read<Audit>(audit).some(row=>row.id===workflow.id&&row.revision===revision(workflow)&&row.state==='completed')){
        throw Error('请先成功运行一次当前版本的流程');
      }
      return {
        name:'workflow-'+workflow.id.replaceAll('_','-'),
        description:'在需要时复用已经跑通的手机与 MCP 工具流程。',
        content:[
          '## 入口','用户明确要求运行已保存的流程时使用。流程编号为 '+workflow.id+'。',
          '## 步骤','先用 `m3_workflows` 查看流程与输入。确认输入后调用一次 `m3_workflow_run`。',
          '## 容易出错的地方','工具来自当前设备和已连接的 MCP 服务器。请先确认所需工具可用。',
          '## 怎样算办成','最后一步成功并且运行记录显示已完成。',
          '## 什么时候停下交给用户','需要审批、接管或无法核对输入时暂停。部分执行过的流程先检查记录。',
        ].join('\n\n'),
      };
    }
    if(op==='run-direct'){
      const run=typeof request.run==='string'?request.run:randomUUID();
      if (!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(run)) throw Error('运行编号无效');
      if (read<Audit>(audit).some(row => row.run === run)) return {ok:true,run};
      const workflow=rows.find(row=>row.id===request.id);
      if(!workflow) throw Error('找不到这个流程');
      if(request.revision!==undefined && request.revision!==revision(workflow)) throw Error('流程已有修改，请重新确认触发规则');
      const input=record(request.input)?request.input:{};
      if (Buffer.byteLength(JSON.stringify(input))>24000) throw Error('运行输入过大');
      spawnDirect(workflow,input,run);
      return {ok:true,run};
    }
    if(op==='cancel'){
      jobs.get(String(request.run))?.abort();
      return {ok:true};
    }
    if(op==='save'){
      let input=request.workflow;
      if(typeof request.text==='string'){
        if(Buffer.byteLength(request.text)>24000)throw Error('流程文档过长');
        const document=parseDocument(request.text,{uniqueKeys:true,prettyErrors:false});
        if(document.errors.length)throw Error('请检查流程文件格式');
        input=document.toJS({maxAliasCount:0});
      }
      const workflow=validateWorkflow(input);
      if(rows.length>=40&&!rows.some(row=>row.id===workflow.id)) throw Error('最多保存 40 条流程');
      write(file,[...rows.filter(row=>row.id!==workflow.id),workflow]);
      return {ok:true,id:workflow.id};
    }
    if(op==='remove'){
      write(file,rows.filter(row=>row.id!==request.id));
      return {ok:true};
    }
    throw Error('不支持这个流程操作');
  }
  const stepContext=new AsyncLocalStorage<{agentId:string;tool:string;callId:ToolCallId;outerCallId?:ToolCallId}>();
  ctx.provide('hoshinoWorkflows',{manage,currentStep(agentId,tool,callId){
    const step=stepContext.getStore();
    return step?.agentId===agentId&&step?.tool===tool&&step?.callId===callId?step:undefined;
  }});
  ctx.effect(()=>()=>jobs.forEach(job=>job.abort()));
  async function runWorkflow(
    workflow: Workflow, input: Args, agent: Agent, signal: AbortSignal, row: Audit,
    caller?: {outerCallId:ToolCallId; toolStep?:ToolStep; reportContext:(context:UserMessage)=>void},
  ) {
    persist(row);
    const started = performance.now();
    running.add(row.run);
    try {
      const result=await executeWorkflow(workflow,input,signal,async(tool,params)=>{
        const callId=randomUUID() as ToolCallId;
        const batch=await stepContext.run({agentId:agent.id,tool,callId,outerCallId:caller?.outerCallId},
          ()=>ctx.tools.execute({
            agent,signal,toolStep:caller?.toolStep,
            calls:[{type:'tool-call',id:callId,name:tool,arguments:JSON.stringify(params)}],
          }));
        signal.throwIfAborted();
        const result=batch.results[0]?.result;
        row.steps.push({id:workflow.steps[row.steps.length]!.id,tool,ok:result?.isError===false});
        persist(row);
        if(!result||result.isError)return {ok:false};
        for(const context of batch.additionalContexts) caller?.reportContext(context);
        return {ok:true,value:result.value};
      });
      row.steps=result.steps;
      row.state=result.ok?'completed':'stopped';
      return result;
    } catch (error) {
      row.state=signal.aborted?'cancelled':'stopped';
      throw error;
    } finally { row.elapsedMs=Math.round(performance.now()-started); running.delete(row.run); persist(row); }
  }

  const text={schema:{type:'string'} as const,render:(_:unknown,value:string)=>[{type:'text' as const,text:value}]};
  ctx.tools.register(defineTool({
    name:'workflow_capabilities', description:'List tools that can be chained in local workflows. File output references use ${step.artifact.path}; responsive render uses ${step.views.phone.artifact.path} or ${step.views.desktop.artifact.path}. Device battery uses ${step.sample.percent}; local tracker writes use ${step.receipt.trackerId} for readback. An exact enabled app-package lookup offers ${step.selected.package}; use that package for app and expect.app in phone_launch_app to confirm identity. Opening an SMS, email, or calendar draft via phone_intent must be last; a draft handoff is not sent or saved. Existing tool approvals still apply.',
    parameters:{}, output:text, async execute(_args,exec){
      const registered = (exec.toolStep?.declarations ?? ctx.tools.getAll(exec.agent)).map(def=>def.name);
      const available = new Set(registered);
      const groups=Object.fromEntries(Object.entries(capabilityGroups).map(([domain,names])=>[domain,names.filter(n=>available.has(n))]));
      const external=registered.filter(n=>/^(mcp|connector)__/.test(n)&&knownTarget(n));
      return JSON.stringify({groups, external:external.slice(0,30), additionalExternal:Math.max(0,external.length-30)});
    },
  }));
  ctx.tools.register(defineTool({
    name:'m3_workflows',description:'List local workflows and run history.',
    parameters:{},output:text,async execute(){return JSON.stringify(manage('list',{}));},
  }));
  ctx.tools.register(defineTool({
    name:'m3_workflow_save',description:'Save {id,title,steps:[{id,tool,args}]} locally. Up to 8 steps. Whole-value refs: ${input.query}, ${search.text}. Never save credentials.',
    parameters:{workflow:{type:'json',required:true}},output:text,
    async execute(args){return JSON.stringify(manage('save',args));},
  }));
  ctx.tools.register(defineTool({
    name:'m3_workflow_schedule',description:'Attach a saved workflow to a local time or device event. Explicit user request only. Notification content is never forwarded.',
    parameters:{id:{type:'string',required:true},trigger:{type:'string',enum:['daily','wifi','battery','charging','notice'],required:true},
      time:{type:'string'},package:{type:'string'},keyword:{type:'string'},percent:{type:'integer'},input:{type:'json'}},output:text,
    async execute(args,exec){
      const workflow=read<Workflow>(file).find(row=>row.id===args.id);
      if(!workflow)throw Error('找不到这个流程');
      return JSON.stringify(await ctx.androidBridge.call('workflow-trigger',{
        ...args,title:workflow.title,revision:revision(workflow),
      },exec.signal));
    },
  }));
  ctx.tools.register(defineTool({
    name:'m3_workflow_run',description:'Run a saved workflow with standard approvals. Stops on the first failure. A native-draft handoff only opens a draft for the user; never claim it was sent or saved. Check history before retrying.',
    parameters:{id:{type:'string',required:true},input:{type:'json'}},output:text,
    async execute(args,exec){
      if(!exec.agent) throw Error('请在会话中运行流程');
      const workflow=read<Workflow>(file).find(row=>row.id===args.id);
      if(!workflow) throw Error('找不到这个流程');
      const row:Audit={id:workflow.id,revision:revision(workflow),started:Date.now(),run:randomUUID(),state:'running',steps:[]};
      return JSON.stringify(await runWorkflow(workflow,record(args.input)?args.input:{},exec.agent,exec.signal,row,
        {outerCallId:exec.rootCallId,toolStep:exec.toolStep,reportContext:context=>exec.deferContext(context)}));
    },
  }));
}
