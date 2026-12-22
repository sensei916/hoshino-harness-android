// m3.4 稳定性修订版：纯函数（无 I/O），供 index.ts 与 node 单测使用。
//  - 会话完整性守卫：孤儿 tool_call 补结果、孤儿 tool_result 移除/归位、合并连续同角色、剥离空块与坏多模态引用、按消息 id 排除（删除/撤回/编辑/重试）
//  - 跨厂商 Schema 消毒：工具名合法化（≤64，可逆映射）、剔除不兼容关键字、补 type/properties、联合类型降级、$ref 内联
//  - Provider 能力档案：不支持 temperature 的模型剥参数；纯文本模型图片转占位；历史截图滑动窗口
//  - 残缺 tool-call JSON 修复与按 Schema 的字段类型纠正、近似工具名纠正
//  - 错误分类（诊断用）与脱敏
import { createHash } from 'node:crypto';

export type StabilitySettings = {
  guard: { enabled: boolean; mergeSameRole: 'auto' | 'always' | 'never' };
  schema: { enabled: boolean };
  profile: { enabled: boolean; textOnlyModels: string[]; noTemperatureModels: string[] };
  images: { keepRecent: number };
  output: { enabled: boolean; maxChars: number; headChars: number; tailChars: number };
  watchdog: { enabled: boolean; rules: { pattern: string; ms: number }[] };
  breaker: { enabled: boolean; failures: number; cooldownMs: number };
  repair: { enabled: boolean };
  completion: { repairWithModel: boolean };
  gptFast: {
    enabled: boolean;
    stepEffort: 'low' | 'medium';
    responsesChain: boolean;
    lowDetailWithTree: boolean;
    chatCacheKey: boolean;
    foldPhoneHistory: boolean;
    anthropicCache: boolean;
    anthropicThinking: boolean;
    geminiThinking: boolean;
    geminiCacheAlign: boolean;
    domesticProbe: boolean;
  };
};
export const DEFAULT_STABILITY: StabilitySettings = {
  // 合并连续同角色只在要求严格交替的厂商（auto = Gemini 系或被 400 学习到）上做：其余厂商原样接受，合并会改变前缀缓存。
  guard: { enabled: true, mergeSameRole: 'auto' },
  schema: { enabled: true },
  profile: {
    enabled: true,
    // 只放确定不收图片的家族；其余由「首次被拒后自动学习」覆盖。
    textOnlyModels: ['^deepseek-(chat|reasoner|coder|v3|r1)', '^o1-mini', '^o3-mini', '^gpt-3\\.5', '^qwq', '^qwen(?!.*(vl|omni|vision))', '^glm-(?!.*v)', '^kimi-k2(?!.*vision)'],
    noTemperatureModels: ['^gpt-5', '^gpt-6', '^o[1-9]'],
  },
  images: { keepRecent: 2 },
  output: { enabled: true, maxChars: 40_000, headChars: 8_000, tailChars: 4_000 },
  watchdog: {
    enabled: true,
    rules: [
      { pattern: '^(get_device_info|context_status|reasoning_level|stability)$', ms: 10_000 },
      { pattern: '^phone_(status|device_status|list_apps|apps|notifications|app_note_get|app_note_save)$', ms: 10_000 },
      { pattern: '^phone_(tap|swipe|scroll|press|press_key|back|type|type_text|launch|launch_app|observe|screenshot|view|query|extract)$', ms: 15_000 },
      { pattern: '^connector_', ms: 30_000 },
      { pattern: '^mcp__', ms: 90_000 },
    ],
  },
  breaker: { enabled: true, failures: 3, cooldownMs: 120_000 },
  repair: { enabled: true },
  completion: { repairWithModel: false },
  gptFast: {
    enabled: true,
    stepEffort: 'low',
    responsesChain: true,
    lowDetailWithTree: true,
    chatCacheKey: true,
    foldPhoneHistory: true,
    anthropicCache: true,
    anthropicThinking: true,
    geminiThinking: true,
    geminiCacheAlign: true,
    domesticProbe: true,
  },
};

/** 深合并（只认默认值里有的键，类型不符回落默认），并夹紧数值。 */
export function mergeSettings(target: any, source: any, defaults: any = DEFAULT_STABILITY): void {
  for (const key of Object.keys(defaults)) {
    const value = source?.[key]; const def = defaults[key];
    if (def && typeof def === 'object' && !Array.isArray(def)) { if (typeof target[key] !== 'object' || !target[key]) target[key] = structuredClone(def); mergeSettings(target[key], value, def); }
    else if (value !== undefined && typeof value === typeof def && Array.isArray(value) === Array.isArray(def)) target[key] = structuredClone(value);
    else if (target[key] === undefined || typeof target[key] !== typeof def) target[key] = structuredClone(def);
  }
}
export function clampSettings(s: StabilitySettings): StabilitySettings {
  if (!['auto', 'always', 'never'].includes(s.guard.mergeSameRole)) s.guard.mergeSameRole = 'auto';
  s.images.keepRecent = Math.max(0, Math.min(20, Math.round(s.images.keepRecent)));
  s.output.maxChars = Math.max(4_000, Math.min(2_000_000, Math.round(s.output.maxChars)));
  s.output.headChars = Math.max(500, Math.min(s.output.maxChars, Math.round(s.output.headChars)));
  s.output.tailChars = Math.max(0, Math.min(s.output.maxChars, Math.round(s.output.tailChars)));
  s.breaker.failures = Math.max(1, Math.min(50, Math.round(s.breaker.failures)));
  s.breaker.cooldownMs = Math.max(5_000, Math.min(3_600_000, Math.round(s.breaker.cooldownMs)));
  s.watchdog.rules = s.watchdog.rules.filter(r => r && typeof r.pattern === 'string' && safeRegex(r.pattern) && Number.isFinite(r.ms)).map(r => ({ pattern: r.pattern, ms: Math.max(1_000, Math.min(3_600_000, Math.round(r.ms))) }));
  s.profile.textOnlyModels = s.profile.textOnlyModels.filter(p => typeof p === 'string' && safeRegex(p));
  s.profile.noTemperatureModels = s.profile.noTemperatureModels.filter(p => typeof p === 'string' && safeRegex(p));
  if (s.gptFast.stepEffort !== 'low' && s.gptFast.stepEffort !== 'medium') s.gptFast.stepEffort = 'low';
  return s;
}
export function safeRegex(p: string): RegExp | null { try { return new RegExp(p, 'i'); } catch { return null; } }
export const matchesAny = (value: string, patterns: readonly string[]) => patterns.some(p => safeRegex(p)?.test(value));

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

// ============================================================================ Schema 消毒
const NAME_OK = /^[a-zA-Z0-9_-]{1,64}$/;
const DROP_KEYS = new Set(['$schema', '$id', '$comment', 'examples', 'example', '$anchor', '$dynamicAnchor', '$vocabulary', 'deprecated', 'readOnly', 'writeOnly', 'contentMediaType', 'contentEncoding', 'unevaluatedProperties', 'unevaluatedItems', 'patternProperties', 'propertyNames', 'dependentSchemas', 'dependentRequired', 'if', 'then', 'else', 'not', 'const']);
export function safeToolName(name: string, taken: Set<string>): string {
  if (NAME_OK.test(name) && !taken.has(name)) return name;
  let base = String(name).replace(/[^a-zA-Z0-9_-]/g, '_').replace(/_+/g, '_') || 'tool';
  const hash = createHash('sha256').update(name).digest('hex').slice(0, 8);
  if (base.length > 64 || !NAME_OK.test(base) || taken.has(base)) base = `${base.slice(0, 55)}_${hash}`;
  let candidate = base; let n = 2;
  while (taken.has(candidate)) candidate = `${base.slice(0, 60)}_${n++}`;
  return candidate;
}
export type SchemaReport = { renamed: number; duplicates: number; keysDropped: number; unions: number; fixedObjects: number; refs: number };
export const emptySchemaReport = (): SchemaReport => ({ renamed: 0, duplicates: 0, keysDropped: 0, unions: 0, fixedObjects: 0, refs: 0 });
const isObj = (v: unknown): v is Record<string, any> => !!v && typeof v === 'object' && !Array.isArray(v);

export function sanitizeSchema(schema: unknown, opts: { strictGemini?: boolean } = {}, report = emptySchemaReport()): Record<string, any> {
  const root = isObj(schema) ? schema : {};
  const defs = { ...(isObj(root.$defs) ? root.$defs : {}), ...(isObj(root.definitions) ? root.definitions : {}) };
  const walk = (node: unknown, depth: number): any => {
    if (!isObj(node)) return node === true || node === undefined ? {} : node;
    if (depth > 12) { report.keysDropped++; return { type: 'string', description: '(结构过深，已简化)' }; }
    let n: Record<string, any> = { ...node };
    if (typeof n.$ref === 'string') {
      const m = /^#\/(\$defs|definitions)\/(.+)$/.exec(n.$ref); report.refs++;
      const target = m ? defs[decodeURIComponent(m[2]!)] : undefined;
      const { $ref: _r, ...rest } = n; n = { ...(isObj(target) && depth < 8 ? target : { type: 'object', properties: {} }), ...rest };
    }
    for (const k of Object.keys(n)) if (DROP_KEYS.has(k) || k === '$defs' || k === 'definitions' || (k.startsWith('x-'))) { delete n[k]; report.keysDropped++; }
    if (opts.strictGemini) { for (const k of ['additionalProperties', 'minProperties', 'maxProperties', 'default', 'title']) if (k in n) { delete n[k]; report.keysDropped++; } }
    else if ('additionalProperties' in n && typeof n.additionalProperties !== 'boolean') { delete n.additionalProperties; report.keysDropped++; }
    // allOf → 合并
    if (Array.isArray(n.allOf)) { const parts = n.allOf.map((p: any) => walk(p, depth + 1)); delete n.allOf; report.unions++; for (const p of parts) if (isObj(p)) { n = { ...p, ...n, properties: { ...(p.properties ?? {}), ...(n.properties ?? {}) }, required: [...new Set([...(p.required ?? []), ...(n.required ?? [])])] }; } }
    // anyOf / oneOf → 降级为单一 schema
    for (const key of ['anyOf', 'oneOf'] as const) {
      if (!Array.isArray(n[key])) continue;
      const branches = n[key].map((p: any) => walk(p, depth + 1)).filter((p: any) => !(isObj(p) && p.type === 'null'));
      delete n[key]; report.unions++;
      if (!branches.length) { n.type ??= 'string'; continue; }
      const objects = branches.filter((b: any) => isObj(b) && (b.type === 'object' || b.properties));
      let pick: any;
      if (objects.length === branches.length && objects.length > 1) pick = { type: 'object', properties: Object.assign({}, ...objects.map((o: any) => o.properties ?? {})) };
      else pick = branches[0];
      const others = branches.slice(1).map((b: any) => b?.type).filter(Boolean);
      n = { ...pick, ...Object.fromEntries(Object.entries(n).filter(([k]) => k !== 'type')) };
      if (others.length && objects.length !== branches.length) n.description = `${n.description ? n.description + ' ' : ''}(也可接受: ${[...new Set(others)].join('/')})`.trim();
    }
    if (Array.isArray(n.type)) { const t = n.type.filter((x: unknown) => x !== 'null'); n.type = t[0] ?? 'string'; report.unions++; }
    if (n.type === undefined && isObj(n.properties)) { n.type = 'object'; report.fixedObjects++; }
    if (n.type === 'object') {
      if (!isObj(n.properties)) { n.properties = {}; report.fixedObjects++; }
      n.properties = Object.fromEntries(Object.entries(n.properties).map(([k, v]) => [k, walk(v, depth + 1)]));
      if (Array.isArray(n.required)) { const req = n.required.filter((r: unknown) => typeof r === 'string' && r in n.properties); if (req.length !== n.required.length) report.fixedObjects++; if (req.length) n.required = [...new Set(req)]; else delete n.required; }
      else if ('required' in n) { delete n.required; report.fixedObjects++; }
    }
    if (n.type === 'array') {
      if (Array.isArray(n.items)) { n.items = n.items[0] ?? {}; report.unions++; }
      n.items = isObj(n.items) ? walk(n.items, depth + 1) : (opts.strictGemini ? { type: 'string' } : {});
    }
    if (Array.isArray(n.enum)) { n.enum = n.enum.filter((v: unknown) => v !== null); if (opts.strictGemini) n.enum = n.enum.map(String); if (!n.enum.length) delete n.enum; }
    return n;
  };
  const out = walk(root, 0);
  if (out.type !== 'object') { report.fixedObjects++; return { type: 'object', properties: { value: { ...out, description: out.description ?? 'value' } } }; }
  return out;
}

export type ToolLike = { name: string; description: string; parameters: Record<string, unknown>; [k: string]: unknown };
/** 消毒一组工具；返回 forward(原名→发送名) 与 reverse(发送名→原名)。 */
export function sanitizeTools<T extends ToolLike>(tools: readonly T[], opts: { strictGemini?: boolean } = {}) {
  const report = emptySchemaReport();
  const taken = new Set<string>(); const forward = new Map<string, string>(); const reverse = new Map<string, string>();
  const out: T[] = [];
  for (const t of tools) {
    if (!t || typeof t.name !== 'string') { report.duplicates++; continue; }
    if (forward.has(t.name)) { report.duplicates++; continue; }
    const name = safeToolName(t.name, taken); taken.add(name);
    if (name !== t.name) report.renamed++;
    forward.set(t.name, name); reverse.set(name, t.name);
    out.push({ ...t, name, description: String(t.description ?? '').slice(0, 4000) || t.name, parameters: sanitizeSchema(t.parameters, opts, report) });
  }
  return { tools: out, forward, reverse, report };
}

// ============================================================================ 残缺 JSON 修复与字段纠正
export function repairJson(raw: string): { text: string; repaired: boolean } | null {
  try { JSON.parse(raw); return { text: raw, repaired: false }; } catch { /* repair */ }
  let s = String(raw ?? '').trim();
  const fence = /```(?:json)?\s*([\s\S]*?)(?:```|$)/i.exec(s); if (fence) s = fence[1]!.trim();
  if (!s) return { text: '{}', repaired: true };
  const start = s.search(/[{[]/); if (start < 0) return null; s = s.slice(start);
  // 截掉最后一个完整值之后的垃圾（多包代码块等）
  const tryParse = (t: string) => { try { JSON.parse(t); return true; } catch { return false; } };
  // 补齐：未闭合字符串、括号；去尾逗号
  const stack: string[] = []; let inStr = false; let esc = false; let end = s.length;
  for (let i = 0; i < s.length; i++) {
    const c = s[i]!;
    if (inStr) { if (esc) esc = false; else if (c === '\\') esc = true; else if (c === '"') inStr = false; continue; }
    if (c === '"') inStr = true; else if (c === '{' || c === '[') stack.push(c === '{' ? '}' : ']');
    else if (c === '}' || c === ']') { stack.pop(); if (!stack.length) { end = i + 1; break; } }
  }
  let t = s.slice(0, end);
  if (stack.length || inStr) {
    if (inStr) t += '"';
    t = t.replace(/[,:]\s*$/, '');
    t = t.replace(/,\s*"[^"]*"\s*$/, ''); // 半个键
    t += stack.reverse().join('');
  }
  t = t.replace(/,\s*([}\]])/g, '$1');
  if (tryParse(t)) return { text: t, repaired: true };
  const single = t.replace(/'([^'\\]*)'/g, '"$1"'); if (tryParse(single)) return { text: single, repaired: true };
  return null;
}
/**
 * 可选参数的「空」= 未提供（m3.5-beta.3）。不少模型（尤其按 strict 习惯给出全量参数的 GPT 系）会把每个声明过的可选参数都填上
 * `""`、`null` 或 `[]`；工具里「多选一 / 有就用」的判断看到的是「提供了」，于是 phone_do_steps 报「Supply one of steps,
 * script or goal」、空 resource_id 被当成目标。这里按工具自己的 JSON Schema，把**不在 required 里**的属性值为 `""`、`null`、
 * `[]` 的键删掉；对象与「元素为对象的数组」逐层递归（元素 schema 的 required 照样生效）。required 参数一律原样保留——
 * 空串对必填参数可能有意义（如 edit 的 new_string），也由工具自己报错。
 */
export function dropEmptyOptionals(args: unknown, schema: any, depth = 0): { value: unknown; dropped: number } {
  let dropped = 0;
  if (!isObj(args) || !isObj(schema) || depth > 6) return { value: args, dropped };
  const props = isObj(schema.properties) ? schema.properties as Record<string, any> : {};
  const required = new Set(Array.isArray(schema.required) ? schema.required.filter((k: unknown) => typeof k === 'string') : []);
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(args)) {
    const def = props[k];
    if (!required.has(k) && (v === null || v === '' || (Array.isArray(v) && v.length === 0))) { dropped++; continue; }
    if (isObj(v) && isObj(def)) { const r = dropEmptyOptionals(v, def, depth + 1); dropped += r.dropped; out[k] = r.value; continue; }
    if (Array.isArray(v) && isObj(def) && isObj(def.items)) {
      out[k] = v.map(item => { if (!isObj(item)) return item; const r = dropEmptyOptionals(item, def.items, depth + 1); dropped += r.dropped; return r.value; });
      continue;
    }
    out[k] = v;
  }
  return { value: out, dropped };
}
/** 工具调用参数文本 → 规范化后的文本；没有可删的空可选参数（或不是 JSON 对象 / 没有 schema）时返回 undefined，原文不动。 */
export function normalizeToolArguments(raw: string, schema: unknown): string | undefined {
  if (!isObj(schema)) return undefined;
  let parsed: unknown; try { parsed = JSON.parse(raw); } catch { return undefined; }
  if (!isObj(parsed)) return undefined;
  const r = dropEmptyOptionals(parsed, schema);
  return r.dropped ? JSON.stringify(r.value) : undefined;
}
/** 按 schema 把字符串数字/布尔/JSON 纠正成声明的类型（只顶层与一层嵌套）。 */
export function coerceArgs(args: unknown, schema: any, depth = 0): { value: unknown; changed: number } {
  let changed = 0;
  if (!isObj(args) || !isObj(schema) || !isObj(schema.properties) || depth > 2) return { value: args, changed };
  const out: Record<string, unknown> = { ...args };
  for (const [k, def] of Object.entries(schema.properties as Record<string, any>)) {
    const v = out[k]; if (v === undefined || !isObj(def)) continue;
    const type = Array.isArray(def.type) ? def.type.find((x: string) => x !== 'null') : def.type;
    if ((type === 'number' || type === 'integer') && typeof v === 'string' && /^\s*-?\d+(\.\d+)?\s*$/.test(v)) { out[k] = Number(v); changed++; }
    else if (type === 'boolean' && typeof v === 'string' && /^(true|false)$/i.test(v.trim())) { out[k] = v.trim().toLowerCase() === 'true'; changed++; }
    else if ((type === 'array' || type === 'object') && typeof v === 'string' && /^\s*[[{]/.test(v)) { try { const p = JSON.parse(v); if (type === 'array' ? Array.isArray(p) : isObj(p)) { out[k] = p; changed++; } } catch { /* keep */ } }
    else if (type === 'string' && (typeof v === 'number' || typeof v === 'boolean')) { out[k] = String(v); changed++; }
    else if (type === 'object' && isObj(v)) { const r = coerceArgs(v, def, depth + 1); if (r.changed) { out[k] = r.value; changed += r.changed; } }
  }
  return { value: out, changed };
}
/** 模型编造/写错大小写的工具名：唯一近似匹配才纠正。 */
export function nearestToolName(name: string, known: readonly string[]): string | null {
  if (known.includes(name)) return name;
  const norm = (s: string) => s.toLowerCase().replace(/[-_.\s]/g, '');
  const hits = known.filter(k => norm(k) === norm(name) || k.endsWith('__' + name));
  return hits.length === 1 ? hits[0]! : null;
}

// ============================================================================ 错误分类（诊断/人话）
export type ErrorClass = 'transient' | 'config' | 'context' | 'capability' | 'content' | 'unknown';
export function classifyError(f: { code?: string; status?: number; message?: string }): { cls: ErrorClass; kind: string } {
  const msg = String(f.message ?? '').toLowerCase(); const code = String(f.code ?? '').toUpperCase();
  const s = f.status ?? (/^\s*([1-5]\d\d)\b/.exec(String(f.message ?? '')) ? Number(/^\s*([1-5]\d\d)\b/.exec(String(f.message ?? ''))![1]) : undefined);
  if (code === 'CONTEXT_WINDOW_EXCEEDED' || s === 413 || /context.?length|context window|too many tokens|prompt is too long|payload too large|上下文/.test(msg)) return { cls: 'context', kind: 'context_too_long' };
  if (/image|vision|multimodal|image_url/.test(msg) && /not support|unsupported|invalid|不支持/.test(msg)) return { cls: 'capability', kind: 'image_unsupported' };
  if (/(unsupported|not supported|unknown|unrecognized).{0,40}(parameter|argument|field)|(temperature|top_p|logprobs).{0,40}(not supported|unsupported|only the default)/.test(msg)) return { cls: 'capability', kind: 'param_unsupported' };
  if (/tool|function/.test(msg) && /schema|invalid_function|function.?name|tools\[/.test(msg)) return { cls: 'capability', kind: 'tool_schema' };
  if (/(roles? must alternate|consecutive (user|assistant)|alternat(e|ing) between user and (assistant|model)|first message must be (a )?user)/.test(msg)) return { cls: 'capability', kind: 'role_order' };
  if (s === 401 || code === 'AUTH' || code === 'INVALID_CREDENTIAL') return { cls: 'config', kind: 'auth' };
  if (s === 402 || code === 'QUOTA' || /insufficient_quota|余额|balance/.test(msg)) return { cls: 'config', kind: 'quota' };
  if (s === 403) return { cls: 'config', kind: 'forbidden' };
  if ((s === 404 || s === 405 || s === 501) && /\/responses/.test(msg) && /endpoint|route|cannot post|not implemented|unsupported/.test(msg))
    return { cls: 'config', kind: 'protocol_unsupported' };
  if (s === 404 || /model.{0,20}(not found|does not exist)/.test(msg)) return { cls: 'config', kind: 'model_not_found' };
  if (s === 429 || code === 'RATE_LIMIT') return { cls: 'transient', kind: 'rate_limited' };
  if (s === 408 || code === 'TIMEOUT') return { cls: 'transient', kind: 'timeout' };
  if ((s !== undefined && s >= 500) || code === 'SERVER') return { cls: 'transient', kind: 'server' };
  if (code === 'EMPTY_RESPONSE') return { cls: 'transient', kind: 'empty' };
  if (code === 'TRANSPORT' || /fetch failed|econnreset|socket|terminated|network|etimedout|enotfound|eai_again|tls/.test(msg)) return { cls: 'transient', kind: 'network' };
  if (/content_filter|safety|敏感|违规/.test(msg)) return { cls: 'content', kind: 'refused' };
  if (s === 400) return { cls: 'unknown', kind: 'bad_request' };
  return { cls: 'unknown', kind: 'unknown' };
}
export const HUMAN: Record<string, { reason: string; action: string }> = {
  context_too_long: { reason: '当前对话太长，超过了模型一次能读的字数', action: 'compact' },
  image_unsupported: { reason: '这个模型不支持直接看图', action: 'drop_images' },
  param_unsupported: { reason: '这个模型不接受某个请求参数', action: 'retry' },
  tool_schema: { reason: '某个工具的定义这个服务商不认', action: 'retry' },
  role_order: { reason: '这个服务商要求对话角色严格交替', action: 'retry' },
  auth: { reason: 'API Key 无效或没有权限', action: 'settings' },
  quota: { reason: '模型账户余额或额度用完了', action: 'settings' },
  forbidden: { reason: '服务商拒绝访问（权限不足）', action: 'settings' },
  protocol_unsupported: { reason: '当前供应商未提供 Responses 接口，请核对地址或在供应商设置切回 OpenAI 兼容', action: 'settings' },
  model_not_found: { reason: '模型名填错了，服务商那里没有这个模型', action: 'settings' },
  rate_limited: { reason: '服务商现在访问太挤，触发了限流', action: 'retry' },
  timeout: { reason: '模型服务响应超时', action: 'retry' },
  server: { reason: '模型服务暂时出错', action: 'retry' },
  empty: { reason: '模型返回了空回复', action: 'retry' },
  network: { reason: '网络连接中断了', action: 'retry' },
  refused: { reason: '模型拒绝处理这段内容', action: 'edit' },
  bad_request: { reason: '请求格式不被服务商接受', action: 'retry' },
  unknown: { reason: '请求没有完成', action: 'retry' },
};

// ============================================================================ 脱敏
export function redact(text: string): string {
  return String(text ?? '')
    .replace(/\b(sk|rk|pk|ak)-[A-Za-z0-9_-]{8,}/g, '$1-***')
    .replace(/\bBearer\s+[A-Za-z0-9._~+/=-]+/gi, 'Bearer ***')
    .replace(/("?(?:api[_-]?key|x-api-key|authorization|cookie|set-cookie|token|access_token|refresh_token|secret|password|passwd)"?\s*[:=]\s*)("[^"]*"|[^\s,;}&]+)/gi, '$1"***"')
    .replace(/([?&](?:key|token|access_token|sig|signature)=)[^&\s"]+/gi, '$1***')
    .replace(/\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}\b/g, '***@***')
    .replace(/(?<!\d)1[3-9]\d{9}(?!\d)/g, '1**********')
    .replace(/\b[A-Fa-f0-9]{40,}\b/g, '***hex***')
    .replace(/\b[A-Za-z0-9+/]{48,}={0,2}/g, '***b64***');
}

// ============================================================================ 大输出摘要
export function summarizeOutput(text: string, head: number, tail: number, path: string): string {
  const lines = text.split('\n').length;
  const h = text.slice(0, head); const t = tail > 0 ? text.slice(-tail) : '';
  return `${h}\n\n…… [输出过大，已截断：共 ${lines} 行 / ${text.length} 字符。完整内容已存到本机 ${path} ，需要细节时用 read 工具按 offset/limit 分段读取] ……\n\n${t}`;
}

// ============================================================================ 熔断器
export type BreakerState = { failures: number; openUntil: number; lastError: string };
export function breakerKey(tool: string): string | null {
  const mcp = /^mcp__([^_].*?)__/.exec(tool); if (mcp) return `mcp:${mcp[1]}`;
  if (/^connector_/.test(tool)) return 'connectors';
  return null;
}
