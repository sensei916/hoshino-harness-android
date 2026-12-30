// m3.4 稳定性修订版：纯函数（无 I/O），供 index.ts 与 node 单测使用。
//  - 会话完整性守卫：孤儿 tool_call 补结果、孤儿 tool_result 移除/归位、合并连续同角色、剥离空块与坏多模态引用、按消息 id 排除（删除/撤回/编辑/重试）
//  - 跨厂商 Schema 消毒：工具名合法化（≤64，可逆映射）、剔除不兼容关键字、补 type/properties、联合类型降级、$ref 内联
//  - Provider 能力档案：不支持 temperature 的模型剥参数；纯文本模型图片转占位；历史截图滑动窗口
//  - 残缺 tool-call JSON 修复与按 Schema 的字段类型纠正、近似工具名纠正
//  - 错误分类（诊断用）与脱敏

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
export { INTERRUPTED_TEXT, type GuardReport, emptyReport, guardTranscript, reportTotal, IMAGE_TEXT_ONLY,
  IMAGE_EVICTED, shapeImages, shapeImagesCacheAligned, PHONE_HISTORY_FOLDED, compactPhoneHistory } from './transcript.js';
export { safeToolName, type SchemaReport, emptySchemaReport, sanitizeSchema, type ToolLike,
  sanitizeTools, repairJson, dropEmptyOptionals, normalizeToolArguments, coerceArgs, nearestToolName } from './tool-normalization.js';
