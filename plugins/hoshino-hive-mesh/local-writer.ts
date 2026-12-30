import type {Context} from '../../node-host/src/platform.js';
import type {SessionId} from '@deepseek-ai/dsh-session';
import {createUserMessage} from '@deepseek-ai/dsh-llm';
import type {} from '../hoshino-codex-native/index.js';
import type {} from '../hoshino-unified/timeline.js';
import type {} from '../android-policy/index.js';
import type {} from '@deepseek-ai/dsh-working-directory';
import type {Assignment} from './coordinator.js';

/** A writer is always a fresh DSH child. Lock its selected core only for this isolated turn. */
export async function localWriter(ctx:Context,q:Assignment,signal:AbortSignal){
  let phase='scope';
  try{
  const root=ctx.hoshinoSwarm.wt.forSession(q.sid),owner=q.owner as SessionId;
  if(!root||root.path!==q.root||root.frozen||root.merged||root.baseHead!==q.base)throw Error('缺少工作副本');
  const current=ctx.agents.get(owner)?.model.current();
  if(!current)throw Error('没有活动的模型');
  const same=(c:{model?:string;provider?:string;reasoningEffort?:string})=>!q.pinned||(
    c.provider===q.pinned.provider&&c.model===q.pinned.model&&(c.reasoningEffort??null)===(q.pinned.reasoningEffort??null));
  if(!same(current))throw Error('当前模型或推理档位已变更');
  const id=q.sid as SessionId,options=ctx.mobilePolicy.options;
  const policy=options.get(owner);
  if(policy)options.set(id,{...policy});
  try{
    phase='create';
    const handle=await ctx.agents.create({sessionId:id,signal,meta:{cwd:q.root,parentSession:owner}});
    phase='listen';
    const a=handle.agent;
    const abort=()=>a.cancel({kind:'user'});
    let calls=0,usage=0,last='',model='',failed=false;
    const off=ctx.on('agent/request-finish',async(p,next)=>{
      if(p.agent.id===id){
        const u=p.usage;
        usage+=u?.totalTokens??((u?.inputTokens??0)+(u?.outputTokens??0)+(u?.cacheReadTokens??0)+(u?.cacheWriteTokens??0));
        calls++;last=p.reason.kind;model=p.config.model;
        if(!same(p.config)){failed=true;a.cancel({kind:'user'});}
      }
      return next();
    },{prepend:true});
    const onError=ctx.on('agent/error',({agent})=>{if(agent.id===id)failed=true;});
    signal.addEventListener('abort',abort,{once:true});
    try{
      if(policy)options.set(id,{...policy});
      phase='model';
      a.model.select({...current,model:q.model??current.model});
      phase='cwd';
      await ctx.workingDirectory.set(a,q.root,signal);
      const text=['请在当前隔离副本实现这一分支。不得启动其他协作任务或发布文件。',
        '写入范围 '+JSON.stringify(q.owned)+'。只读契约 '+JSON.stringify(q.contracts)+'。',q.goal].join('\n');
      phase='core';
      await ctx.hoshinoCodex.scoped(id,q.core,async()=>{
        signal.throwIfAborted();
        phase='turn';
        a.followup(createUserMessage({content:[{type:'text',text}],source:{kind:'user'}}));
        await a.whenIdle();signal.throwIfAborted();
      });
      phase=calls?'result':'no-calls';
      if(failed||last!=='stop'||!calls||model!==(q.model??current.model))throw Error('模型执行未完成或路由与指定配置不符');
      phase='selection';
      const route=ctx.hoshinoCodex.status(id).last;
      if(route?.core&&route.core!==q.core||q.core==='codex'&&route?.core!=='codex')throw Error('内核选择与请求不符');
      return {model,core:q.core,calls,tokens:usage};
    }finally{signal.removeEventListener('abort',abort);off();onError();await handle.dispose();}
  }finally{options.delete(id);}
  }catch(e){throw Object.assign(Error('本机分支在 '+phase+' 阶段未完成',{cause:e}),{phase});}
}
