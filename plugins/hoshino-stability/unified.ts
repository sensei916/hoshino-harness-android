import type { ModelProfile } from '../android-api/model-profile.js';
import type { RequestMessage, StreamChunk, ToolSchema } from '@deepseek-ai/dsh-llm';

const shared = ['discover_tools','read','reasoning_level','subagent_batch','context_status','todo_write','ask_user','end_not_done'];
const groups = {
  general: [...shared,'write','edit','file_fingerprint','apply_patch','bash','web_search','web_fetch','deliver_file'],
  development: [...shared,'ls','grep','glob','bash','write','edit','file_fingerprint','apply_patch','deliver_file','inspect_render'],
  design: [...shared,'ls','write','edit','file_fingerprint','apply_patch','inspect_render','read_image','deliver_file'],
  browser: [...shared,'web_search','web_fetch','browser_session','web_render','read_image','deliver_file'],
  device: [...shared,'phone_status','phone_observe','phone_do_steps','phone_launch_app','phone_view','phone_tap','m3_workflow_run','m3_workflows','phone_query','phone_handoff','mcp_servers'],
} as const;
export type TaskMode = keyof typeof groups;
export function taskMode(text: string): TaskMode {
  if (/虚拟屏|玩机|手机|应用权限|自动化|工作流|\b(?:phone|android|mcp|automate|workflow)\b/i.test(text)) return 'device';
  if (/svg|html|前端|绘图|图形|\b(?:css|render|canvas)\b/i.test(text)) return 'design';
  if (/仓库|代码|测试|重构|构建|修复|\b(?:repository|build|debug|patch|tests?|refactor)\b/i.test(text)) return 'development';
  if (/网页|网站|搜索|浏览器|\b(?:search|browser|browse|website)\b/i.test(text)) return 'browser';
  return 'general';
}
export function userText(messages: readonly RequestMessage[]): string {
  const human = [...messages].reverse().find(m=>m.role==='user' && (!m.source || m.source.kind==='user'));
  return human?.content.flatMap(b=>b.type==='text'?[b.text]:[]).join('\n').slice(0,8000) ?? '';
}
export function toolSnapshot(catalog: ToolSchema[], mode: TaskMode, selected: Set<string>): ToolSchema[] {
  const byName = new Map(catalog.map(tool=>[tool.name,tool]));
  const preferred: string[] = [...groups[mode]];
  if (!byName.has('discover_tools')) return catalog;
  const selectedNames = [...selected].filter(name=>byName.has(name)).sort().slice(0,8);
  const core = preferred.filter(name=>byName.has(name) && !selectedNames.includes(name));
  return [...new Set([...core.slice(0,15-selectedNames.length),...selectedNames])].map(name=>byName.get(name)!);
}
export function receiptSummary(messages: readonly RequestMessage[]): string | undefined {
  const turn: RequestMessage[]=[];
  for (const message of [...messages].reverse()) {
    if (message.role==='user' && (!message.source || message.source.kind==='user')) break;
    turn.push(message);
  }
  const receipts=turn.filter(m=>m.role==='tool');
  if (!receipts.length) return;
  const calls=new Map(turn.flatMap(m=>m.role==='assistant' ? m.content.flatMap(b=>b.type==='tool-call'?[[b.id,b] as const]:[]) : []));
  let success=0,failed=0,uncertain=0;
  const files=new Set<string>();
  for (const receipt of receipts) {
    const text=receipt.content.flatMap(b=>b.type==='text'?[b.text]:[]).join('\n');
    const call=calls.get(receipt.toolCallId);
    let result: {ok?:boolean;success?:boolean;exitCode?:number;completed?:boolean} = {};
    try { const parsed=JSON.parse(text); if(parsed && typeof parsed==='object') result=parsed; } catch {}
    const exit=Number(/\[exit code:\s*(-?\d+)\]/i.exec(text)?.[1] ?? result.exitCode ?? 0);
    if(receipt.isError || result.ok===false || result.success===false || exit!==0) { failed++; continue; }
    if(result.completed===false || !text.trim() || /未确认|未执行|已中断|取消|interrupted|cancelled|^\s*Error:/im.test(text)) { uncertain++; continue; }
    success++;
    if (call && ['apply_patch','write','edit'].includes(call.name)) {
      try {
        const args=JSON.parse(call.arguments);
        const file=String(args.path??args.file_path??'').split(/[\\/]/).at(-1);
        if(file && /^[\p{L}\p{N}._ -]{1,80}$/u.test(file)) files.add(file);
      } catch {}
    }
  }
  const english=/[A-Za-z]{3}/.test(userText(messages))&&!/[\p{Script=Han}]/u.test(userText(messages));
  const names=[...files].slice(0,4).map(file=>'\x60'+file+'\x60').join(english?', ':'、');
  if(english) return [success ? `${success} tool step(s) returned successfully.` : 'No tool step confirmed success.', failed ? `${failed} failed.` : '', uncertain ? `${uncertain} could not be confirmed.` : '', names ? `Files updated: ${names}.` : ''].filter(Boolean).join(' ');
  return [success?`已有 ${success} 个工具步骤返回成功。`:'没有工具步骤确认成功。',failed?`${failed} 步失败。`:'',uncertain?`${uncertain} 步尚未确认。`:'',names?`工具回执确认更新了 ${names}。`:''].filter(Boolean).join('');
}

/** Recover completed blocks from deltas when an adapter supplies a finish without closing them. */
export async function* completeStream(source: AsyncIterable<StreamChunk>, signal: AbortSignal | undefined, fallback: () => Promise<string|undefined>): AsyncGenerator<StreamChunk> {
  const open = new Map<number,string>();
  let hasText=false,hasTool=false,last=-1;
  for await(const chunk of source) {
    if(chunk.type==='block-start') { last=Math.max(last,chunk.index); if(chunk.blockType==='text')open.set(chunk.index,''); }
    if(chunk.type==='text-delta') {
      last=Math.max(last,chunk.index);
      open.set(chunk.index,(open.get(chunk.index)??'')+chunk.text);
    }
    if(chunk.type==='block-end') {
      last=Math.max(last,chunk.index);
      if(chunk.block.type==='tool-call')hasTool=true;
      if(chunk.block.type==='text') {
        const text=chunk.block.text || open.get(chunk.index) || '';
        hasText ||= Boolean(text.trim());
        open.delete(chunk.index);
        yield text===chunk.block.text?chunk:{...chunk,block:{...chunk.block,text}};
        continue;
      }
    }
    const emptyResponse = chunk.type === 'finish' && chunk.reason.kind === 'error' && chunk.reason.failure?.code === 'EMPTY_RESPONSE';
    if(chunk.type==='finish' && !signal?.aborted && (emptyResponse || ['stop','max-tokens','tool-calls'].includes(chunk.reason.kind))) {
      for(const [index,text] of open) if(text.trim()) {
        hasText=true;
        yield {type:'block-end',index,block:{type:'text',text}};
      }
      if(!hasText && !hasTool && chunk.reason.kind !== 'tool-calls') {
        const text=await fallback();
        if(text && !signal?.aborted) {
          const index=last+1;
          yield {type:'block-start',index,blockType:'text'};
          yield {type:'text-delta',index,text};
          yield {type:'block-end',index,block:{type:'text',text}};
          yield emptyResponse ? {...chunk,reason:{kind:'stop'}} : chunk;
          return;
        }
      }
    }
    yield chunk;
  }
}

export type TaskPhase = 'chat' | 'action' | 'artifact';

export function taskPhase(text: string): TaskPhase {
  if (/完整(代码|文件)|重构|项目|精细|图形|交付|前端|\b(?:svg|html|refactor|repository|artifact|responsive|implementation)\b/i.test(text)) return 'artifact';
  if (/操作|执行|搜索|读取|修复|打开|构建|\b(?:browse|run|diagnose|test|search|build|fix)\b/i.test(text)) return 'action';
  return 'chat';
}

export function outputBudget(profile: ModelProfile | undefined, phase: TaskPhase, reasoning: boolean, configured?: number): number | undefined {
  const max = profile?.maxOutput;
  if (profile?.protocol === 'chatgpt' || max === undefined || !Number.isFinite(max) || max < 1) return configured;
  const target = phase === 'artifact' ? 16000 : phase === 'action' ? 4096 : 2048;
  const estimate = target + (reasoning ? (phase === 'artifact' ? 8000 : 2048) : 0);
  return Math.floor(Math.max(1, Math.min(max, configured ?? estimate)));
}
