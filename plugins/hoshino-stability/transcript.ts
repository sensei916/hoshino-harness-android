// ============================================================================ 会话完整性守卫
export const INTERRUPTED_TEXT = '上次执行已中断，没有得到结果（Hoshino 自动补齐）。如仍需要，请重新调用。';
export type GuardReport = { orphanCalls: number; orphanResults: number; merged: number; emptyDropped: number; brokenBlocks: number; excluded: number; reordered: number; leadingUser: number };
export const emptyReport = (): GuardReport => ({ orphanCalls: 0, orphanResults: 0, merged: 0, emptyDropped: 0, brokenBlocks: 0, excluded: 0, reordered: 0, leadingUser: 0 });
type Msg = { role: string; content: readonly any[]; id?: string; toolCallId?: string; isError?: boolean; [k: string]: unknown };

const isBrokenBlock = (b: any): boolean => {
  if (!b || typeof b !== 'object' || typeof b.type !== 'string') return true;
  if (b.type === 'text') return typeof b.text !== 'string';
  if (b.type === 'image') return !b.attachment || typeof b.attachment !== 'object';
  if (b.type === 'file') return !b.attachment || typeof b.attachment !== 'object';
  if (b.type === 'tool-call') return typeof b.id !== 'string' || !b.id || typeof b.name !== 'string';
  return false;
};
const isEmptyText = (b: any) => b?.type === 'text' && !String(b.text ?? '').trim();
const callsOf = (m: Msg) => m.role === 'assistant' ? m.content.filter((b: any) => b?.type === 'tool-call').map((b: any) => String(b.id)) : [];

/**
 * 修复发给模型的消息序列（只改请求视图，不改会话日志）。
 * @param exclude 要从请求里排除的消息 id（删除 / 撤回 / 编辑 / 重试截断的那部分）。
 */
export function guardTranscript<T extends Msg>(input: readonly T[], exclude: ReadonlySet<string> = new Set(), opts: { mergeSameRole?: boolean; preserveUserTextBoundary?: boolean } = {}): { messages: T[]; report: GuardReport } {
  const report = emptyReport();
  // 1) 排除 + 剥离空块/坏块
  const cleaned: T[] = [];
  for (const m of input) {
    if (!m || typeof m !== 'object') { report.brokenBlocks++; continue; }
    if (m.id && exclude.has(String(m.id)) && (m.role === 'user' || m.role === 'assistant' || m.role === 'tool')) { report.excluded++; continue; }
    if (m.role === 'system' || m.role === 'developer') { cleaned.push(m); continue; }
    const content: any[] = [];
    for (const b of Array.isArray(m.content) ? m.content : []) {
      if (isBrokenBlock(b)) { report.brokenBlocks++; if (b?.type === 'image' || b?.type === 'file') content.push({ type: 'text', text: '[附件引用已损坏，已省略]' }); continue; }
      if (isEmptyText(b)) { if (m.role !== 'tool') { report.brokenBlocks++; continue; } }
      content.push(b);
    }
    if (m.role === 'tool' && !content.length) content.push({ type: 'text', text: '(空结果)' });
    if ((m.role === 'user' || m.role === 'assistant') && !content.length) { report.emptyDropped++; continue; }
    cleaned.push(content.length === m.content?.length && content.every((b, i) => b === m.content[i]) ? m : { ...m, content } as T);
  }
  // 2) 工具调用配对：每个 tool-call 后紧跟它的结果；缺的补「已中断」，多的（孤儿结果）移除，被隔开的结果挪回来。
  // 同一个 id 可能在不同轮次重复出现（部分中转站固定返回 call_0 之类），所以按位置找「这条调用之后第一条未用过的同 id 结果」。
  // Index pairing once. Older conversations often reuse call_0; searching the
  // full transcript for each tool call made request assembly quadratic on a phone.
  const resultsOf = new Map<string, { at: number[]; cursor: number }>();
  const nextAssistant = new Int32Array(cleaned.length);
  let boundary = cleaned.length;
  for (let i = cleaned.length - 1; i >= 0; i--) {
    nextAssistant[i] = boundary;
    if (cleaned[i]!.role === 'assistant') boundary = i;
  }
  cleaned.forEach((m, i) => {
    if (m.role !== 'tool' || !m.toolCallId) return;
    let queue = resultsOf.get(m.toolCallId);
    if (!queue) resultsOf.set(m.toolCallId, queue = { at: [], cursor: 0 });
    queue.at.push(i);
  });
  const used = new Set<number>();
  const nextResult = (id: string, after: number): number | undefined => {
    const queue = resultsOf.get(id);
    if (!queue) return;
    while (queue.cursor < queue.at.length && queue.at[queue.cursor]! <= after) queue.cursor++;
    const at = queue.at[queue.cursor];
    // Do not steal a later batch's result when a relay repeats the same call id.
    if (at === undefined || at >= nextAssistant[after]!) return;
    queue.cursor++;
    return at;
  };
  const out: T[] = [];
  for (let i = 0; i < cleaned.length; i++) {
    const m = cleaned[i]!;
    if (m.role === 'tool') {
      if (used.has(i)) continue;
      report.orphanResults++; continue; // 不属于紧邻的上一条 assistant 调用 = 孤儿
    }
    out.push(m);
    const calls = callsOf(m);
    if (!calls.length) continue;
    const seen = new Set<string>(); let expect = i + 1;
    for (const id of calls) {
      if (seen.has(id)) continue; seen.add(id);
      // 结果必须在下一条 assistant 之前（否则属于后面那次同 id 的调用）
      const at = nextResult(id, i);
      if (at !== undefined) {
        // 结果在后面：若中间隔了别的消息就算挪回
        if (at !== expect) report.reordered++;
        expect = at + 1; used.add(at); out.push(cleaned[at]!);
      } else {
        report.orphanCalls++;
        out.push({ role: 'tool', toolCallId: id, isError: true, content: [{ type: 'text', text: INTERRUPTED_TEXT }], source: { kind: 'tool', callId: id, toolName: '' } } as unknown as T);
      }
    }
  }
  // 3) 合并连续同角色（user+user；无工具调用的 assistant+assistant）
  let merged: T[] = out;
  if (opts.mergeSameRole !== false) {
    merged = [];
    for (const m of out) {
      const prev = merged[merged.length - 1];
      if (prev && prev.role === m.role && (m.role === 'user' || (m.role === 'assistant' && !callsOf(prev).length && !callsOf(m).length && !m.content.some((b: any) => b?.type === 'reasoning') && !prev.content.some((b: any) => b?.type === 'reasoning')))) {
        // The native Gemini adapter flattens text-only blocks with no delimiter.
        // Keep the two original payloads intact and separate, especially user input from runtime context.
        const gap = opts.preserveUserTextBoundary && m.role === 'user' &&
          prev.content.at(-1)?.type === 'text' && m.content[0]?.type === 'text'
          ? [{ type: 'text', text: '\n\n' }] : [];
        merged[merged.length - 1] = { ...prev, content: [...prev.content, ...gap, ...m.content] } as T; report.merged++; continue;
      }
      merged.push(m);
    }
  }
  // 4) 第一条非系统消息必须是 user（部分厂商要求）
  const first = merged.findIndex(m => m.role !== 'system' && m.role !== 'developer');
  if (first >= 0 && merged[first]!.role !== 'user') {
    merged.splice(first, 0, { role: 'user', content: [{ type: 'text', text: '（继续之前的对话）' }] } as unknown as T); report.leadingUser++;
  }
  return { messages: merged, report };
}
export const reportTotal = (r: GuardReport) => r.orphanCalls + r.orphanResults + r.merged + r.emptyDropped + r.brokenBlocks + r.reordered + r.leadingUser;

// ============================================================================ 能力档案：图片
export const IMAGE_TEXT_ONLY = '[图片：当前模型不支持看图，已改为文字占位；原图仍保存在本机]';
export const IMAGE_EVICTED = '[较早的截图已从本次请求中省略以节省上下文；原图仍保存在本机]';
/** 纯文本模型：所有图片→占位；否则只保留最近 keep 张（已被内核 offload 的不计）。 */
export function shapeImages<T extends Msg>(messages: readonly T[], textOnly: boolean, keep: number): { messages: T[]; replaced: number } {
  let replaced = 0; let kept = 0;
  const out = [...messages];
  for (let i = out.length - 1; i >= 0; i--) {
    const m = out[i]!;
    if (!Array.isArray(m.content) || !m.content.some((b: any) => b?.type === 'image' && !b.offloaded)) continue;
    const content = [...m.content].reverse().map((b: any) => {
      if (b?.type !== 'image' || b.offloaded) return b;
      if (!textOnly && (keep <= 0 || kept < keep)) { kept++; return b; }
      replaced++; return { type: 'text', text: textOnly ? IMAGE_TEXT_ONLY : IMAGE_EVICTED };
    }).reverse();
    out[i] = { ...m, content } as T;
  }
  // keep<=0 表示不限
  return { messages: out, replaced };
}

/**
 * Cache-aligned (epoch-strided) image window for prompt-cached providers (OpenAI / Anthropic):
 * instead of sliding by 1 on every visual step (which mutates an earlier message and invalidates the KV cache
 * every step after `keep`), evicts older images in fixed strides `s = min(keep, 3)` while never exceeding `keep`
 * live images. Keeps average live images lower AND raises prefix cache hit rate from ~14% to 57%-71%.
 */
export function shapeImagesCacheAligned<T extends Msg>(messages: readonly T[], textOnly: boolean, keep: number): { messages: T[]; replaced: number } {
  if (textOnly || keep <= 1) return shapeImages(messages, textOnly, keep);
  const positions: Array<{ msgIdx: number; blockIdx: number }> = [];
  for (let i = 0; i < messages.length; i++) {
    const content = messages[i]?.content;
    if (!Array.isArray(content)) continue;
    for (let j = 0; j < content.length; j++) {
      const b = content[j];
      if (b?.type === 'image' && !b.offloaded) positions.push({ msgIdx: i, blockIdx: j });
    }
  }
  const total = positions.length;
  if (total <= keep) return { messages: [...messages], replaced: 0 };
  const stride = Math.min(keep, 3);
  const evictCount = Math.floor((total - (keep - stride + 1)) / stride) * stride;
  if (evictCount <= 0) return { messages: [...messages], replaced: 0 };
  const evictByMsg = new Map<number, Set<number>>();
  for (let k = 0; k < evictCount; k++) {
    const pos = positions[k]!;
    let set = evictByMsg.get(pos.msgIdx);
    if (!set) evictByMsg.set(pos.msgIdx, set = new Set());
    set.add(pos.blockIdx);
  }
  const out = messages.map((m, i) => {
    const set = evictByMsg.get(i);
    if (!set) return m;
    return {
      ...m,
      content: m.content.map((b: any, j: number) => set.has(j) ? { type: 'text', text: IMAGE_EVICTED } : b),
    } as T;
  });
  return { messages: out, replaced: evictCount };
}

export const PHONE_HISTORY_FOLDED = '[较早的屏幕元素树已折叠以节省上下文；最新界面见后续观察]';

/**
 * Epoch-aligned folding for superseded phone UI tree snapshots in long phone loops.
 * Only folds older `phone_observe`/`phone_view`/`phone_do_steps` screen trees (never errors, never data extraction
 * outputs from phone_collect/phone_extract/phone_query/phone_find/phone_list_apps) in fixed 4-step epochs so
 * prompt cache prefixes remain byte-stable across steps inside each epoch.
 */
export function compactPhoneHistory<T extends Msg>(
  messages: readonly T[],
  opts: { keepRecent?: number; stride?: number; minChars?: number } = {},
): { messages: T[]; folded: number; savedChars: number } {
  const keepRecent = Math.max(2, opts.keepRecent ?? 4);
  const stride = Math.max(2, Math.min(keepRecent, opts.stride ?? 4));
  const minChars = opts.minChars ?? 400;
  const candidates: Array<{ msgIdx: number; blockIdx: number; compact: string; saved: number }> = [];
  for (let i = 0; i < messages.length; i++) {
    const m = messages[i];
    if (!m || m.role !== 'tool' || m.isError || !Array.isArray(m.content)) continue;
    for (let j = 0; j < m.content.length; j++) {
      const b = m.content[j];
      if (b?.type !== 'text' || typeof b.text !== 'string' || b.text.length < minChars) continue;
      const text = b.text;
      if (text.includes(PHONE_HISTORY_FOLDED)) continue;
      const nl = text.indexOf('\n');
      if (nl <= 0) continue;
      const header = text.slice(0, nl);
      if (!header.startsWith('{') || !header.endsWith('}')) continue;
      const body = text.slice(nl + 1);
      if (!body.startsWith('screen ')) continue;
      let parsed: Record<string, unknown>;
      try { parsed = JSON.parse(header); } catch { continue; }
      // Never fold data-extraction outputs or failures: only superseded UI tree snapshots.
      if (parsed.ok === false || 'mode' in parsed || 'items' in parsed || 'total' in parsed || 'apps' in parsed) continue;
      const bodyNl = body.indexOf('\n');
      if (bodyNl < 0) continue;
      const screenHead = body.slice(0, bodyNl);
      const compact = `${header}\n${screenHead}\n${PHONE_HISTORY_FOLDED}`;
      if (compact.length + 120 >= text.length) continue;
      candidates.push({ msgIdx: i, blockIdx: j, compact, saved: text.length - compact.length });
    }
  }
  const total = candidates.length;
  if (total <= keepRecent) return { messages: [...messages], folded: 0, savedChars: 0 };
  const foldCount = Math.floor((total - (keepRecent - stride + 1)) / stride) * stride;
  if (foldCount <= 0) return { messages: [...messages], folded: 0, savedChars: 0 };
  const byMsg = new Map<number, Map<number, string>>();
  let savedChars = 0;
  for (let k = 0; k < foldCount; k++) {
    const c = candidates[k]!;
    savedChars += c.saved;
    let map = byMsg.get(c.msgIdx);
    if (!map) byMsg.set(c.msgIdx, map = new Map());
    map.set(c.blockIdx, c.compact);
  }
  const out = messages.map((m, i) => {
    const map = byMsg.get(i);
    if (!map) return m;
    return {
      ...m,
      content: m.content.map((b: any, j: number) => map.has(j) ? { ...b, text: map.get(j) } : b),
    } as T;
  });
  return { messages: out, folded: foldCount, savedChars };
}
