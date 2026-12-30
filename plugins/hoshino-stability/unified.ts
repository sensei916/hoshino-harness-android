import { FileFacts } from './file-facts.js';
import type { ModelProfile } from '../android-api/model-profile.js';
import type { RequestMessage, StreamChunk, ToolSchema } from '@deepseek-ai/dsh-llm';

const shared = ['discover_tools','read','reasoning_level','subagent_batch','context_status','todo_write','ask_user','end_not_done'];
const builder = ['write','edit','apply_patch','bash','artifact','inspect_render','read_image','deliver_file','file_fingerprint'] as const;
const groups = {
  general: [...shared,...builder,'web_search','web_fetch'],
  development: [...shared,...builder,'ls','grep','glob'],
  design: [...shared,...builder,'ls'],
  browser: [...shared,'web_search','web_fetch','browser_session','web_render','read_image','deliver_file'],
  // 287: include complete phone read/finish set in initial snapshot so GPT never wastes a discover_tools round-trip + cache bust mid-task.
  device: [...shared,'phone_status','phone_list_apps','phone_launch_app','phone_observe','phone_view','phone_do_steps','phone_tap','phone_query','phone_extract','phone_find','phone_collect','phone_annotate','phone_handoff','phone_finish','m3_workflow_run','m3_workflows','mcp_servers'],
} as const;
export type TaskMode = keyof typeof groups;
/** Deliberately narrow: request to make/edit a visual web deliverable, not just mention HTML. */
export function visualBuild(text: string): boolean {
  const t = text.trim();
  if (!t || /^(?:为什么|什么是|解释|介绍|比较|分析|why\b|what\b|explain\b|compare\b|analy[sz]e\b)/i.test(t)) return false;
  if (/只(?:要|给|输出)(?:一段)?(?:代码|源码|文本)|不用(?:工具|预览)|不(?:要|用|准)截图|(?:code|source) only|(?:no|without) (?:tools|preview|screenshots)/i.test(t)) return false;
  return /创建|生成|画|写|制作|做|设计|修改|改进|重做|实现|优化|\b(?:create|generate|build|write|draw|design|make|implement|improve|refine|redesign|edit)\b/i.test(t)
    && /html|svg|前端|网页|页面|画布|\bcanvas\b/i.test(t)
    && /html|svg|前端|动[画效]|插画|可视化|视觉|布局|\b(?:canvas|animation|illustration|layout|visual|render)\b/i.test(t);
}
export const VISUAL_BUILD_NOTE = 'For this visual web deliverable: create a coherent, complete first version, then use inspect_render on the actual workspace file at phone and desktop widths (responsive=true, vision=true if the model supports images, deliver_preview=false). Look at the rendered composition, not only structural success: subject silhouette, proportions, visual hierarchy, legibility, contrast and page fit. Address concrete issues before delivering the final file. For motion also check timing and playback separately if implemented; the offline snapshot disables scripts and is not a playback test. For detailed assets use a local Python or Node build script where permitted, or write and validate sections with artifact. Resume from the saved draft rather than simplifying the design to fit one response. Do not claim a preview or runtime check you did not complete. Respect user constraints and existing permissions.';
/** Real-world Android app/UI operation cues (Chinese & English) without hijacking web/repo/file prompts. */
const PHONE_TASK_RE = /虚拟屏|玩机|手机|应用权限|自动化|工作流|\b(?:phone|android|mcp|automate|workflow)\b|(?:打开|启动|切到|切换到|进入|去|用|在)\s*(?:微信|QQ|抖音|淘宝|支付宝|小红书|微博|B站|哔哩哔哩|美团|饿了么|京东|拼多多|钉钉|飞书|高德|百度地图|网易云|知乎|快手|豆瓣|咸鱼|闲鱼|携程|12306|设置|相册|短信|电话|日历|闹钟|时钟|通讯录|应用|App\b)|(?:发微信|发短信|发消息|回消息|打电话|点外卖|刷视频|截屏|截图|点一下|点击屏幕|滑动屏幕|打开\s*[A-Za-z0-9\u4e00-\u9fa5]{1,12}\s*(?:app|应用))|\b(?:open|launch)\s+(?:wechat|tiktok|douyin|taobao|alipay|settings|app)\b/i;

export function taskMode(text: string, previous?: TaskMode): TaskMode {
  if (visualBuild(text)) return 'design';
  if (PHONE_TASK_RE.test(text)) return 'device';
  if (/svg|html|前端|绘图|图形|\b(?:css|render|canvas)\b/i.test(text)) return 'design';
  if (/仓库|代码|测试|重构|构建|修复|\b(?:repository|build|debug|patch|tests?|refactor)\b/i.test(text)) return 'development';
  // 287: in an active device/phone session, short follow-ups ("搜索张三", "点第二个", "发给他") stay in device mode
  // so tool declarations stay cache-stable and hosted web_search stays bypassed unless the user explicitly pivots to web.
  if (previous === 'device' && !/网页|网站|浏览器|\b(?:browser|browse|website|url|https?:)\b/i.test(text)) return 'device';
  if (/网页|网站|搜索|浏览器|\b(?:search|browser|browse|website)\b/i.test(text)) return 'browser';
  return 'general';
}
export function userText(messages: readonly RequestMessage[]): string {
  const human = [...messages].reverse().find(m=>m.role==='user' && (!m.source || m.source.kind==='user'));
  return human?.content.flatMap(b=>b.type==='text'?[b.text]:[]).join('\n').slice(0,8000) ?? '';
}
export function toolSnapshot(catalog: ToolSchema[], mode: TaskMode, selected: Set<string>, previous: readonly string[] = []): ToolSchema[] {
  const byName = new Map(catalog.map(tool=>[tool.name,tool]));
  if (!byName.has('discover_tools')) return catalog;
  // Keep earlier declarations in order; re-check the authorized catalog every time.
  // Only discovery is capped (8 new tools/turn); it never evicts a core tool.
  const core = [...new Set(groups[mode])];
  const added = [...selected].filter(name => byName.has(name) && !core.includes(name as never)).slice(0, 8);
  const names = [...new Set([...previous, ...core, ...added])].filter(name => byName.has(name));
  // Avoid unbounded tool accumulation across long sessions, while retaining the build chain.
  const essential = new Set([...core, ...added]);
  const limit = 32, reserved = names.filter(name => essential.has(name)).length;
  let elective = Math.max(0, limit - reserved);
  return names.filter(name => essential.has(name) || elective-- > 0).map(name => byName.get(name)!);
}
// DSH supplies this optional hint when a transient delegate becomes available.
// Keep the durable prefix unchanged, but preserve the hint on the affected request.
const HINT_PREFIX = 'Start independent delegations with `fork_agent` or `subagent` together in one assistant message and continue useful work while they run. ';
const HINT_WAIT = 'When only waiting for their results remains, end your turn instead of sleeping or polling; the next result starts a new turn.';
const HINT_COLLECT = ' Collect the subagent results required to complete the task before giving the user a final answer.';

function transientHint(text: string): boolean {
  if (!text.startsWith(HINT_PREFIX)) return false;
  // Upstream 0.4 adds an adjustable count and a completion sentence.
  const rest = text.slice(HINT_PREFIX.length).replace(/^The concurrency limit of all the subagents is \d+\. /, '');
  return rest === HINT_WAIT || rest === HINT_WAIT + HINT_COLLECT;
}
export function splitVolatileSystemHint(system: string): { durable: string; hint?: string } {
  const durable: string[] = [], hint: string[] = [];
  for (const block of system.split('\n\n')) (transientHint(block) ? hint : durable).push(block);
  if (!hint.length) return { durable: system };
  return { durable: durable.join('\n\n'), hint: hint.join('\n\n') };
}

function prefersEnglish(messages: readonly RequestMessage[]): boolean {
  const request = userText(messages);
  return /[A-Za-z]{3}/.test(request) && !/[\p{Script=Han}]/u.test(request);
}

export function emptyReply(messages: readonly RequestMessage[], reason: string): string {
  if (prefersEnglish(messages)) return reason === 'max-tokens'
    ? 'The model reached its output limit before giving an answer. No completed answer was returned. For a large deliverable, retry from any saved work rather than simplifying it.'
    : 'The model ended this turn without an answer. You can retry this message.';
  return reason === 'max-tokens'
    ? '模型达到输出上限，还没给出正文。如果已有保存的进度，可从那里继续，不必缩减原任务。'
    : '模型结束了这一轮，但没有给出正文。可以重试这条消息。';
}

export function receiptSummary(messages: readonly RequestMessage[]): string | undefined {
  const turn: RequestMessage[] = [];
  for (let i = messages.length - 1; i >= 0; i--) {
    const message = messages[i]!;
    if (message.role === 'user' && (!message.source || message.source.kind === 'user')) break;
    turn.push(message);
  }
  type Call = Extract<Extract<RequestMessage, { role: 'assistant' }>['content'][number], { type: 'tool-call' }>;
  type Result = Extract<RequestMessage, { role: 'tool' }>;
  type Step = { call: Call; receipt?: Result; ambiguous?: boolean };
  const steps: Step[] = [];
  let batch = new Map<string, Step>();
  for (const message of turn.reverse()) {
    if (message.role === 'assistant') {
      // Some adapters repeat IDs (e.g. call_0) in later requests. Scope to this batch.
      batch = new Map();
      for (const call of message.content) {
        if (call.type !== 'tool-call') continue;
        const previous = batch.get(call.id);
        const step: Step = { call };
        if (previous) previous.ambiguous = step.ambiguous = true;
        else batch.set(call.id, step);
        steps.push(step);
      }
    } else if (message.role === 'tool') {
      const step = batch.get(message.toolCallId);
      if (!step) continue;
      if (step.receipt) step.ambiguous = true;
      else step.receipt = message;
    }
  }
  if (!steps.length) return;
  let success = 0, failed = 0, uncertain = 0;
  const files = new Set<string>();
  const facts = new FileFacts();
  for (const { call, receipt, ambiguous } of steps) {
    if (!receipt || ambiguous) { uncertain++; continue; }
    const blocks = receipt.content.flatMap(b => b.type === 'text' ? [b.text] : []);
    const text = blocks.join('\n');
    let value: Record<string, unknown> = {};
    try {
      const parsed = JSON.parse(text);
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) value = parsed;
    } catch { /* ordinary tool text */ }
    const exits = [...text.matchAll(/^\s*\[exit code:\s*(-?\d+)\]\s*$/gim)].map(m => Number(m[1]));
    if (typeof value.exitCode === 'number') exits.push(value.exitCode);
    // CommandReceipt is a separate final block added by the local bash wrapper.
    const commandBlock = blocks.at(-1);
    let unknownCommand = false;
    if (call.name === 'bash' && blocks.length > 1 && commandBlock?.startsWith('CommandReceipt: ')) {
      try {
        const runs: unknown = JSON.parse(commandBlock.slice('CommandReceipt: '.length));
        if (Array.isArray(runs) && runs.length) for (const run of runs) {
          if (run?.signal || (typeof run?.exitCode === 'number' && run.exitCode !== 0)) exits.push(1);
          else if (run?.exitCode !== 0) unknownCommand = true;
        } else unknownCommand = true;
      } catch { unknownCommand = true; }
    }
    if (receipt.isError || value.ok === false || value.success === false || exits.some(code => code !== 0) ||
        (call.name === 'artifact' && value.published === false) || (call.name === 'deliver_file' && value.delivered === false)) { failed++; continue; }
    if (unknownCommand || value.completed === false || !text.trim() || /未确认|未执行|已中断|取消|interrupted|cancelled|^\s*Error:/im.test(text)) { uncertain++; continue; }
    success++;
    facts.observe(call.name, call.arguments, value);
    // Don't infer a file change from model-written arguments or from a dry run.
    if ((call.name === 'apply_patch' || call.name === 'ast_edit') && value.ok === true && typeof value.sha256 === 'string' && /^[a-f0-9]{64}$/i.test(value.sha256)
        && typeof value.file_path === 'string') {
      try {
        if (JSON.parse(call.arguments)?.file_path !== value.file_path) continue;
        const file = value.file_path.split(/[\\/]/).at(-1);
        if (file && /^[\p{L}\p{N}._ -]{1,80}$/u.test(file)) files.add(file);
      } catch { /* invalid arguments aren't evidence */ }
    }
  }
  const english = prefersEnglish(messages);
  const names = [...files].slice(0, 4).map(file => '\x60' + file + '\x60').join(english ? ', ' : '、');
  const specific = facts.lines(english);
  if (names) specific.push(english ? `Files updated: ${names}.` : `已修改 ${names}。`);
  // Lead with what the person can actually use. Only fall back to step counts
  // when there is no concrete file evidence. Error and uncertain counts stay visible.
  if (english) return [...specific,
    !specific.length && success ? `${success} ${success === 1 ? 'step returned' : 'steps returned'} without an error.` : '',
    failed ? `${failed} failed.` : '', uncertain ? `${uncertain} could not be confirmed.` : '',
    'The model stopped without a final answer; this does not confirm that the overall task is complete.'].filter(Boolean).join(' ');
  return [...specific, !specific.length && success ? `有 ${success} 步没报错。` : '', failed ? `${failed} 步失败。` : '',
    uncertain ? `${uncertain} 步尚未确认。` : '', '模型没给最后的答复，不能据此说整件事已经做完了。'].filter(Boolean).join('');

}

type Finish = Extract<StreamChunk, { type: 'finish' }>;
/** Close visible text without changing the outcome of transport errors, cancellation or unfinished tool calls. */
export async function* completeStream(source: AsyncIterable<StreamChunk>, signal: AbortSignal | undefined, fallback: (reason: Finish['reason']['kind']) => Promise<string | undefined>): AsyncGenerator<StreamChunk> {
  const open = new Map<number, string>();
  const pendingTools = new Set<number>();
  let hasText = false, hasTool = false, last = -1;
  for await (const chunk of source) {
    if (chunk.type === 'block-start') {
      last = Math.max(last, chunk.index);
      if (chunk.blockType === 'text') open.set(chunk.index, open.get(chunk.index) ?? '');
      if (chunk.blockType === 'tool-call') pendingTools.add(chunk.index);
    }
    if (chunk.type === 'tool-call-delta') { last = Math.max(last, chunk.index); pendingTools.add(chunk.index); }
    if (chunk.type === 'text-delta') {
      last = Math.max(last, chunk.index);
      open.set(chunk.index, (open.get(chunk.index) ?? '') + chunk.text);
    }
    if (chunk.type === 'block-end') {
      last = Math.max(last, chunk.index);
      if (chunk.block.type === 'tool-call') { hasTool = true; pendingTools.delete(chunk.index); }
      if (chunk.block.type === 'text') {
        const text = chunk.block.text.trim() ? chunk.block.text : open.get(chunk.index) ?? chunk.block.text;
        hasText ||= Boolean(text.trim());
        open.delete(chunk.index);
        yield text === chunk.block.text ? chunk : { ...chunk, block: { ...chunk.block, text } };
        continue;
      }
    }
    if (chunk.type === 'finish' && !signal?.aborted) {
      const reason = chunk.reason.kind;
      const empty = reason === 'error' && chunk.reason.failure?.code === 'EMPTY_RESPONSE';
      if (empty || reason === 'stop' || reason === 'max-tokens' || reason === 'tool-calls') {
        for (const [index, text] of open) if (text.trim()) {
          hasText = true;
          yield { type: 'block-end', index, block: { type: 'text', text } };
        }
        // Never convert an unfinished tool turn into a successful assistant answer.
        if (!hasTool && !pendingTools.size && reason !== 'tool-calls') {
          if (!hasText) {
            const text = await fallback(reason);
            if (text?.trim() && !signal?.aborted) {
              const index = last + 1;
              yield { type: 'block-start', index, blockType: 'text' };
              yield { type: 'text-delta', index, text };
              yield { type: 'block-end', index, block: { type: 'text', text } };
              hasText = true;
            }
          }
          if (empty && hasText && !signal?.aborted) {
            yield { ...chunk, reason: { kind: 'stop' } };
            return;
          }
        }
      }
    }
    yield chunk;
    if (chunk.type === 'finish') return;
  }
}

export type TaskPhase = 'chat' | 'action' | 'artifact';

export function taskPhase(text: string): TaskPhase {
  if (/完整(代码|文件)|重构|项目|精细|图形|交付|前端|\b(?:svg|html|refactor|repository|artifact|responsive|implementation)\b/i.test(text)) return 'artifact';
  if (/操作|执行|搜索|读取|修复|打开|构建|\b(?:browse|run|diagnose|test|search|build|fix)\b/i.test(text)) return 'action';
  return 'chat';
}

export function outputBudget(profile: ModelProfile | undefined, _phase: TaskPhase, _reasoning: boolean, configured?: number): number | undefined {
  const max = profile?.maxOutput;
  if (profile?.protocol === 'chatgpt' || max === undefined || !Number.isFinite(max) || max < 1) return configured;
  // A request override may be narrower (e.g. an auxiliary request). Never infer a
  // lower cap from the wording of the task or use reasoning effort as a quota.
  return configured && configured > 0 ? Math.min(max, configured) : max;
}
