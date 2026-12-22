import { createHash } from 'node:crypto';

/**
 * 288 All-Model Fast Layer (protocol-first, zero model-name lock-in, zero dsh/pi-ai fork).
 *
 * Replaces 287's GPT-name-regex trigger with route-protocol detection + response-observed
 * reasoning + per-route capability learning with automatic 400/422 strip-and-retry downgrade:
 *
 * 1. Responses / ChatGPT (`responses` | `chatgpt`):
 *    - Mechanical continuation reasoning step-down (`reasoning.effort -> low`) + strip `summary`,
 *      for ANY model alias on the protocol.
 *    - `previous_response_id` delta chaining on `responses` (with instant stateless fallback).
 *    - Vision `input_image.detail = 'low'` when same tool output has a rich native UI tree.
 * 2. Chat Completions (`chat` — OpenAI/GPT aliases, DeepSeek, Qwen, GLM, Kimi, Doubao, Gemini/Claude relays):
 *    - Mechanical continuation step-down for explicit wire fields (`reasoning_effort`, `thinking`,
 *      `enable_thinking`, `reasoning`, `chat_template_kwargs`, `thinking_budget`/`thinking_token_budget`).
 *    - Probe-based domestic/alias reasoning adaptation: observes `reasoning_content` / `reasoning` /
 *      `reasoning_tokens` from wire responses (zero name dependency) and probes `enable_thinking` /
 *      `thinking` / `reasoning_effort` on clean mechanical steps; 400/422 rejections strip & remember,
 *      while ineffective no-op probes advance to the next candidate.
 *    - Deterministic `prompt_cache_key` for ANY alias (with 400 fallback learning).
 *    - Vision `image_url.detail = 'low'` for BOTH inline `role: 'tool'` content and pi-ai's trailing
 *      `"Attached image(s) from tool result:"` carrier message (with 400 fallback learning).
 * 3. Anthropic Messages (`anthropic` — official `api.anthropic.com` and third-party relays/aliases):
 *    - Optimal <=4 `cache_control` prefix breakpoints (`tools[last]`, `system[last]`, previous-turn
 *      user anchor, `messages[last]`), with automatic 400 strip-and-learn for relays rejecting it.
 *    - Mechanical continuation thinking budget grading: preserves full budget/effort on Step 1 and
 *      recovery steps; steps down adaptive `output_config.effort -> low`, budget `budget_tokens -> 1024`
 *      (preserving signed thinking chain when current turn has thinking blocks), or `disabled` when
 *      current turn has no thinking blocks.
 * 4. Gemini Native (`gemini-native` — official Google API and custom Gemini relays/aliases):
 *    - Implicit cache prefix alignment: lifts volatile lines out of `systemInstruction` and keeps
 *      dynamic time-context parts after static parts (static-first, dynamic-last).
 *    - Mechanical continuation `thinkingBudget` / `thinkingLevel` grading (plus response-observed
 *      `thought` / `thoughtsTokenCount` probe for unnamed aliases), restoring full budget on recovery.
 *    - `generationConfig.mediaResolution = 'MEDIA_RESOLUTION_LOW'` when all live inline images are
 *      accompanied by rich native UI trees (with 400 fallback learning).
 */

export type FastProtocol = 'chatgpt' | 'responses' | 'chat' | 'anthropic' | 'gemini-native';
export type ChatReasoningControl = 'reasoning_effort' | 'enable_thinking' | 'thinking';

export interface ModelFastConfig {
  enabled: boolean;
  stepEffort: 'low' | 'medium';
  responsesChain: boolean;
  lowDetailWithTree: boolean;
  chatCacheKey: boolean;
  anthropicCache: boolean;
  anthropicThinking: boolean;
  geminiThinking: boolean;
  geminiCacheAlign: boolean;
  domesticProbe: boolean;
}

export type GptFastConfig = ModelFastConfig;

export const DEFAULT_MODEL_FAST: ModelFastConfig = {
  enabled: true,
  stepEffort: 'low',
  responsesChain: true,
  lowDetailWithTree: true,
  chatCacheKey: true,
  anthropicCache: true,
  anthropicThinking: true,
  geminiThinking: true,
  geminiCacheAlign: true,
  domesticProbe: true,
};

export const DEFAULT_GPT_FAST: ModelFastConfig = DEFAULT_MODEL_FAST;

export interface ModelFastStats {
  // 287 fields (preserved verbatim for stability/UI compatibility)
  reasoningDowngraded: number;
  summaryStripped: number;
  hostedSearchSkipped: number;
  imageDetailLow: number;
  chainApplied: number;
  chainSavedBytes: number;
  chainFallbacks: number;
  chatCacheKeyAdded: number;
  chatCacheKeyFallbacks: number;
  // 288 all-model fields
  anthropicCacheApplied: number;
  anthropicCacheFallbacks: number;
  anthropicThinkingDowngraded: number;
  anthropicThinkingDisabled: number;
  geminiThinkingDowngraded: number;
  geminiCacheAligned: number;
  geminiMediaLow: number;
  geminiFallbacks: number;
  chatThinkingDowngraded: number;
  chatReasoningProbed: number;
  chatReasoningConfirmed: number;
  chatReasoningFallbacks: number;
  imageDetailFallbacks: number;
  samplingStripped: number;
  observedReasoningRoutes: number;
}

export type GptFastStats = ModelFastStats;

function emptyStats(): ModelFastStats {
  return {
    reasoningDowngraded: 0,
    summaryStripped: 0,
    hostedSearchSkipped: 0,
    imageDetailLow: 0,
    chainApplied: 0,
    chainSavedBytes: 0,
    chainFallbacks: 0,
    chatCacheKeyAdded: 0,
    chatCacheKeyFallbacks: 0,
    anthropicCacheApplied: 0,
    anthropicCacheFallbacks: 0,
    anthropicThinkingDowngraded: 0,
    anthropicThinkingDisabled: 0,
    geminiThinkingDowngraded: 0,
    geminiCacheAligned: 0,
    geminiMediaLow: 0,
    geminiFallbacks: 0,
    chatThinkingDowngraded: 0,
    chatReasoningProbed: 0,
    chatReasoningConfirmed: 0,
    chatReasoningFallbacks: 0,
    imageDetailFallbacks: 0,
    samplingStripped: 0,
    observedReasoningRoutes: 0,
  };
}

export const modelFastStats: ModelFastStats = emptyStats();
export const gptFastStats: ModelFastStats = modelFastStats;

let config: ModelFastConfig = { ...DEFAULT_MODEL_FAST };

export function getModelFastConfig(): ModelFastConfig {
  return { ...config };
}
export const getGptFastConfig = getModelFastConfig;

export function setModelFastConfig(patch: Partial<ModelFastConfig>): ModelFastConfig {
  if (typeof patch.enabled === 'boolean') config.enabled = patch.enabled;
  if (patch.stepEffort === 'low' || patch.stepEffort === 'medium') config.stepEffort = patch.stepEffort;
  if (typeof patch.responsesChain === 'boolean') config.responsesChain = patch.responsesChain;
  if (typeof patch.lowDetailWithTree === 'boolean') config.lowDetailWithTree = patch.lowDetailWithTree;
  if (typeof patch.chatCacheKey === 'boolean') config.chatCacheKey = patch.chatCacheKey;
  if (typeof patch.anthropicCache === 'boolean') config.anthropicCache = patch.anthropicCache;
  if (typeof patch.anthropicThinking === 'boolean') config.anthropicThinking = patch.anthropicThinking;
  if (typeof patch.geminiThinking === 'boolean') config.geminiThinking = patch.geminiThinking;
  if (typeof patch.geminiCacheAlign === 'boolean') config.geminiCacheAlign = patch.geminiCacheAlign;
  if (typeof patch.domesticProbe === 'boolean') config.domesticProbe = patch.domesticProbe;
  return getModelFastConfig();
}
export const setGptFastConfig = setModelFastConfig;

const digest = (value: string) => createHash('sha256').update(value).digest('hex');

const EFFORT_RANK: Record<string, number> = {
  off: 0,
  none: 0,
  minimal: 1,
  low: 2,
  medium: 3,
  high: 4,
  xhigh: 5,
  max: 6,
};

export const ACTIVE_PHONE_STEP_TOOLS = new Set([
  'phone_observe',
  'phone_view',
  'phone_screenshot',
  'phone_launch_app',
  'phone_do_steps',
  'phone_tap',
  'phone_long_press',
  'phone_type_text',
  'phone_clear_text',
  'phone_scroll',
  'phone_swipe',
  'phone_back',
  'phone_press_key',
  'phone_wait',
  'phone_query',
  'phone_extract',
  'phone_find',
  'phone_collect',
  'phone_list_apps',
  'phone_annotate',
]);

const MAX_FAST_STREAK = 12;
const CAP_MAX_ENTRIES = 128;

// ============================================================================
// Route-scoped capability learning store (in-memory LRU, zero secret persistence)
// ============================================================================

export interface RouteCapability {
  noChain?: boolean;
  noCacheKey?: boolean;
  noAnthropicCache?: boolean;
  noImageDetail?: boolean;
  noMediaResolution?: boolean;
  noSamplingParams?: boolean;
  noReasoningDowngrade?: boolean;
  minGeminiBudget?: number;
  rejectedFields: Set<string>;
  observedReasoning?: boolean;
  observedReasoningField?: string;
  confirmedControl?: ChatReasoningControl | 'none';
  probedNoOp: Set<ChatReasoningControl>;
}

const routeCaps = new Map<string, RouteCapability>();

function touchCap(routeKey: string): RouteCapability {
  const existing = routeCaps.get(routeKey);
  if (existing) {
    routeCaps.delete(routeKey);
    routeCaps.set(routeKey, existing);
    return existing;
  }
  const fresh: RouteCapability = { rejectedFields: new Set(), probedNoOp: new Set() };
  routeCaps.set(routeKey, fresh);
  while (routeCaps.size > CAP_MAX_ENTRIES) {
    routeCaps.delete(routeCaps.keys().next().value!);
  }
  return fresh;
}

export function getRouteCapability(routeKey: string | undefined): RouteCapability | undefined {
  return routeKey ? routeCaps.get(routeKey) : undefined;
}

export function observeRouteReasoning(routeKey: string | undefined, field: string): void {
  if (!routeKey || !field) return;
  const cap = touchCap(routeKey);
  if (!cap.observedReasoning) {
    cap.observedReasoning = true;
    modelFastStats.observedReasoningRoutes++;
  }
  cap.observedReasoningField ??= field;
}

export function markRouteFieldRejected(routeKey: string | undefined, field: string): void {
  if (!routeKey || !field) return;
  touchCap(routeKey).rejectedFields.add(field);
}

export function isRouteFieldRejected(routeKey: string | undefined, field: string): boolean {
  return Boolean(routeKey && routeCaps.get(routeKey)?.rejectedFields.has(field));
}

export function markRouteFeatureDisabled(
  routeKey: string | undefined,
  feature: 'noChain' | 'noCacheKey' | 'noAnthropicCache' | 'noImageDetail' | 'noMediaResolution' | 'noSamplingParams' | 'noReasoningDowngrade',
): void {
  if (!routeKey) return;
  touchCap(routeKey)[feature] = true;
}

export function isRouteFeatureDisabled(
  routeKey: string | undefined,
  feature: 'noChain' | 'noCacheKey' | 'noAnthropicCache' | 'noImageDetail' | 'noMediaResolution' | 'noSamplingParams' | 'noReasoningDowngrade',
): boolean {
  return Boolean(routeKey && routeCaps.get(routeKey)?.[feature]);
}

/**
 * Record whether an optimistic chat reasoning-control probe actually reduced/suppressed thinking.
 * If HTTP 200 returned with little/no reasoning output (<= 280 chars and <= 96 reasoning tokens),
 * lock the control in for future mechanical steps. If heavy reasoning persisted (> 400 chars or > 150 tokens),
 * mark this control as a silent no-op so the next mechanical step tries the next candidate.
 */
export function recordChatProbeOutcome(
  routeKey: string | undefined,
  control: ChatReasoningControl | undefined,
  reasoningChars: number,
  reasoningTokens: number,
): void {
  if (!routeKey || !control) return;
  const cap = touchCap(routeKey);
  if (cap.confirmedControl === control) return;
  if (reasoningChars > 400 || reasoningTokens > 150) {
    cap.probedNoOp.add(control);
    const all: ChatReasoningControl[] = ['reasoning_effort', 'enable_thinking', 'thinking'];
    if (all.every(c => cap.rejectedFields.has(c) || cap.probedNoOp.has(c))) {
      cap.confirmedControl = 'none';
    }
  } else {
    cap.confirmedControl = control;
    modelFastStats.chatReasoningConfirmed++;
  }
}

export function learnedCapabilityCounts(): {
  routes: number;
  observedReasoning: number;
  confirmedControls: Record<string, number>;
  disabledFeatures: Record<string, number>;
} {
  const confirmedControls: Record<string, number> = {};
  const disabledFeatures: Record<string, number> = {};
  let observedReasoning = 0;
  for (const cap of routeCaps.values()) {
    if (cap.observedReasoning) observedReasoning++;
    if (cap.confirmedControl) confirmedControls[cap.confirmedControl] = (confirmedControls[cap.confirmedControl] ?? 0) + 1;
    for (const flag of ['noChain', 'noCacheKey', 'noAnthropicCache', 'noImageDetail', 'noMediaResolution', 'noSamplingParams', 'noReasoningDowngrade'] as const) {
      if (cap[flag]) disabledFeatures[flag] = (disabledFeatures[flag] ?? 0) + 1;
    }
  }
  return { routes: routeCaps.size, observedReasoning, confirmedControls, disabledFeatures };
}

// Name hints ONLY for initial probe ordering / optional initial stripping — NEVER a sole gate for the fast layer!
export function isGptModel(model: unknown): boolean {
  const id = String(model ?? '').split('/').at(-1)?.toLowerCase() ?? '';
  return /^(?:gpt-|o[1-9](?:[.-]|$))/.test(id);
}

export function isGptReasoningModel(model: unknown): boolean {
  const id = String(model ?? '').split('/').at(-1)?.toLowerCase() ?? '';
  return /^(?:gpt-[5-9]|o[1-9])(?:[.-]|$)/.test(id);
}

function modelLeaf(model: unknown): string {
  return String(model ?? '').split('/').at(-1)?.toLowerCase() ?? '';
}

function hintDomesticControlOrder(routeKey: string | undefined, model: unknown): ChatReasoningControl[] {
  const id = modelLeaf(model);
  const key = String(routeKey ?? '').toLowerCase();
  if (/^(?:qwen|qwq)/.test(id) || /dashscope|modelscope/.test(key)) {
    return ['enable_thinking', 'thinking', 'reasoning_effort'];
  }
  if (/^(?:deepseek|glm|doubao|seed)/.test(id) || /deepseek|bigmodel|z\.ai|zhipu|volces|ark\.cn/.test(key)) {
    return ['thinking', 'reasoning_effort', 'enable_thinking'];
  }
  if (/^(?:gpt-|o[1-9]|gemini|claude)/.test(id)) {
    return ['reasoning_effort', 'thinking', 'enable_thinking'];
  }
  const cap = routeKey ? routeCaps.get(routeKey) : undefined;
  if (cap?.observedReasoningField === 'reasoning_content') {
    return ['thinking', 'enable_thinking', 'reasoning_effort'];
  }
  return ['reasoning_effort', 'enable_thinking', 'thinking'];
}

function hintsDefaultThinkingModel(routeKey: string | undefined, model: unknown): boolean {
  const id = modelLeaf(model);
  return /^(?:deepseek-(?:r1|reasoner|v3[.-][2-9])|qwen3|qwq|glm-(?:4[.-][5-9]|[5-9]))(?:[-.:]|$)/.test(id)
    || /deepseek\.com|dashscope\.aliyuncs\.com|bigmodel\.cn|api\.z\.ai/i.test(String(routeKey ?? ''));
}

// ============================================================================
// Tool & screen-state classification (protocol-agnostic across all 5 wires)
// ============================================================================

export function toolNameOf(tool: any): string {
  return String(tool?.name ?? tool?.function?.name ?? '');
}

export function isPhoneToolName(name: string): boolean {
  return name.startsWith('phone_');
}

function declaredToolNames(tools: unknown): string[] {
  if (!Array.isArray(tools)) return [];
  const names: string[] = [];
  for (const t of tools) {
    if (Array.isArray(t?.functionDeclarations)) {
      for (const fn of t.functionDeclarations) {
        if (typeof fn?.name === 'string' && fn.name) names.push(fn.name);
      }
      continue;
    }
    const name = toolNameOf(t);
    if (name) names.push(name);
  }
  return names;
}

export function isPhoneToolbox(tools: unknown): boolean {
  return declaredToolNames(tools).some(isPhoneToolName);
}

/** True when the model's declared tool list is a phone task surface that intentionally omitted Hoshino's web_search. */
export function isPhoneOnlyToolbox(tools: unknown): boolean {
  const names = declaredToolNames(tools);
  return names.length > 0 && names.some(isPhoneToolName) && !names.includes('web_search');
}

/** Whether a single phone tool output represents a clean, progressing screen state (safe for fast low-reasoning next step). */
export function isCleanPhoneToolResult(text: string): boolean {
  const trimmed = text.trim();
  if (!trimmed) return false;
  if (/^Error:/i.test(trimmed)) return false;
  const firstLine = trimmed.split('\n', 1)[0] ?? '';
  if (firstLine.startsWith('{')) {
    try {
      const header = JSON.parse(firstLine) as Record<string, unknown>;
      if (header.ok === false || header.completed === false || header.found === false) return false;
      if (header.stopped_at !== undefined && header.stopped_at !== null) return false;
      if (header.effect === 'no_effect' || header.tree_blind === true || header.secure === true) return false;
      if (header.needs_user || header.chooser || header.pending || header.user_takeover || header.limit_reached || header.cursor_lost) return false;
      if (typeof header.unchanged_actions === 'number' && header.unchanged_actions >= 1) return false;
      if (header.error) return false;
    } catch {
      // Non-JSON text line; fall through to pattern checks.
    }
  }
  // Note: normal ScreenDiff updates contain ", 12 unchanged (refs still valid)" — only match a truly unchanged screen header.
  if (/^screen\s+\S+\s+unchanged\s*\(/im.test(trimmed)) return false;
  if (/\b(?:no_focus|point_not_typed|needs_ime|blocked_by_system|app_not_in_front|user_takeover|approval_required|watchdog)\b/i.test(trimmed)) {
    return false;
  }
  return true;
}

/** True when a tool result's text already carries a rich native UI tree (image is auxiliary context, not sole input). */
export function hasRichPhoneTree(text: string): boolean {
  if (!text) return false;
  if (/"kind"\s*:\s*"crop"/.test(text)) return false;
  const firstLine = text.split('\n', 1)[0] ?? '';
  if (firstLine.startsWith('{')) {
    try {
      const h = JSON.parse(firstLine) as Record<string, unknown>;
      if (h.ocr === true || h.tree_blind === true || h.secure === true) return false;
      if (typeof h.actionable_nodes === 'number') return h.actionable_nodes >= 3;
    } catch {
      // fall through
    }
  }
  const elementLines = text.match(/^(?:[+~]\s+)?\s*e\d+\s+(?:btn|input|text|list|scroll|tab|switch|check|radio|web|view)\b/gm);
  return (elementLines?.length ?? 0) >= 4;
}

function responsesOutputText(output: unknown): string {
  if (typeof output === 'string') return output;
  if (!Array.isArray(output)) return '';
  return output
    .filter((b: any) => b?.type === 'input_text' && typeof b.text === 'string')
    .map((b: any) => b.text)
    .join('\n');
}

function responsesOutputHasImage(output: unknown): boolean {
  return Array.isArray(output) && output.some((b: any) => b?.type === 'input_image');
}

function chatMessageText(content: unknown): string {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return '';
  return content
    .filter((b: any) => b?.type === 'text' && typeof b.text === 'string')
    .map((b: any) => b.text)
    .join('\n');
}

function chatContentHasImage(content: unknown): boolean {
  return Array.isArray(content) && content.some((b: any) => b?.type === 'image_url');
}

/** True for pi-ai's synthetic user carrier carrying tool-result images in Chat Completions. */
function isPiAiToolImageCarrier(msg: any): boolean {
  if (!msg || msg.role !== 'user' || !Array.isArray(msg.content) || msg.content.length < 2) return false;
  const first = msg.content[0];
  return first?.type === 'text' && first.text === 'Attached image(s) from tool result:'
    && msg.content.slice(1).every((b: any) => b?.type === 'image_url');
}

function isPiAiAssistantBridge(msg: any): boolean {
  return Boolean(msg && msg.role === 'assistant' && msg.content === 'I have processed the tool results.' && !msg.tool_calls);
}

function anthropicToolResultText(content: unknown): string {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return '';
  return content
    .filter((b: any) => b?.type === 'text' && typeof b.text === 'string')
    .map((b: any) => b.text)
    .join('\n');
}

function anthropicToolResultHasImage(content: unknown): boolean {
  return Array.isArray(content) && content.some((b: any) => b?.type === 'image');
}

function isGeminiToolImageCarrier(turn: any): boolean {
  if (!turn || turn.role !== 'user' || !Array.isArray(turn.parts) || turn.parts.length < 2) return false;
  return turn.parts[0]?.text === 'Tool result image:' && turn.parts.slice(1).every((p: any) => Boolean(p?.inlineData));
}

/**
 * Determine whether this request is a clean, mechanical continuation step in an active phone loop
 * across ALL 5 supported wire protocols (`chatgpt`, `responses`, `chat`, `anthropic`, `gemini-native`):
 * - Step 1 right after a user message is a planning step (false -> keep full effort/budget).
 * - Any error / stall / unchanged / blind / chooser / needs_user / sparse visual fallback is a recovery step (false).
 * - After MAX_FAST_STREAK consecutive phone tool rounds, escalate back to full effort to prevent tunnel vision.
 */
export function isCleanPhoneContinuation(kind: FastProtocol, body: any): boolean {
  if (!body || typeof body !== 'object' || !isPhoneToolbox(body.tools)) return false;

  if (kind === 'responses' || kind === 'chatgpt') {
    const input = Array.isArray(body.input) ? body.input : [];
    if (input.length < 2) return false;
    let i = input.length - 1;
    const outputs: Array<{ callId: string; text: string; hasImage: boolean }> = [];
    while (i >= 0 && (input[i]?.type === 'function_call_output' || input[i]?.type === 'custom_tool_call_output')) {
      outputs.push({
        callId: String(input[i].call_id ?? ''),
        text: responsesOutputText(input[i].output),
        hasImage: responsesOutputHasImage(input[i].output),
      });
      i--;
    }
    if (!outputs.length) return false;
    const calls = new Map<string, string>();
    let sawAssistantCall = false;
    while (i >= 0) {
      const item = input[i];
      if (item?.type === 'function_call' || item?.type === 'custom_tool_call') {
        sawAssistantCall = true;
        calls.set(String(item.call_id ?? ''), String(item.name ?? ''));
        i--;
        continue;
      }
      if (item?.type === 'reasoning' || (item?.type === 'message' && item?.role === 'assistant')) {
        i--;
        continue;
      }
      break;
    }
    if (!sawAssistantCall || calls.size === 0) return false;
    for (const name of calls.values()) {
      if (!ACTIVE_PHONE_STEP_TOOLS.has(name)) return false;
    }
    for (const out of outputs) {
      if (!calls.has(out.callId) || !isCleanPhoneToolResult(out.text)) return false;
      if (out.hasImage && !hasRichPhoneTree(out.text)) return false;
    }
    let rounds = 0;
    let inOutputBlock = false;
    for (let j = input.length - 1; j >= 0; j--) {
      const item = input[j];
      if (item?.role === 'user') break;
      const isOut = item?.type === 'function_call_output' || item?.type === 'custom_tool_call_output';
      if (isOut && !inOutputBlock) { rounds++; inOutputBlock = true; }
      else if (!isOut) inOutputBlock = false;
    }
    return rounds >= 1 && rounds < MAX_FAST_STREAK;
  }

  if (kind === 'anthropic') {
    const messages = Array.isArray(body.messages) ? body.messages : [];
    if (messages.length < 2) return false;
    const last = messages[messages.length - 1];
    const prev = messages[messages.length - 2];
    if (last?.role !== 'user' || !Array.isArray(last.content) || prev?.role !== 'assistant' || !Array.isArray(prev.content)) {
      return false;
    }
    const results = last.content.filter((b: any) => b?.type === 'tool_result');
    if (!results.length) return false;
    // Reject if a real human text message sits alongside tool_result blocks.
    if (last.content.some((b: any) => b?.type !== 'tool_result')) return false;
    const calls = new Map<string, string>();
    for (const b of prev.content) {
      if (b?.type === 'tool_use') {
        const name = String(b.name ?? '');
        if (!ACTIVE_PHONE_STEP_TOOLS.has(name)) return false;
        calls.set(String(b.id ?? ''), name);
      }
    }
    if (!calls.size) return false;
    for (const r of results) {
      if (r.is_error === true) return false;
      const text = anthropicToolResultText(r.content);
      if (!calls.has(String(r.tool_use_id ?? '')) || !isCleanPhoneToolResult(text)) return false;
      if (anthropicToolResultHasImage(r.content) && !hasRichPhoneTree(text)) return false;
    }
    let rounds = 0;
    for (let j = messages.length - 1; j >= 0; j--) {
      const m = messages[j];
      if (m?.role === 'user') {
        const isToolTurn = Array.isArray(m.content) && m.content.length > 0 && m.content.every((b: any) => b?.type === 'tool_result');
        if (!isToolTurn) break;
      } else if (m?.role === 'assistant' && Array.isArray(m.content) && m.content.some((b: any) => b?.type === 'tool_use')) {
        rounds++;
      }
    }
    return rounds >= 1 && rounds < MAX_FAST_STREAK;
  }

  if (kind === 'gemini-native') {
    const contents = Array.isArray(body.contents) ? body.contents : [];
    if (contents.length < 2) return false;
    let i = contents.length - 1;
    let trailingImageCarrier = false;
    if (isGeminiToolImageCarrier(contents[i])) {
      trailingImageCarrier = true;
      i--;
    }
    if (i < 1) return false;
    const respTurn = contents[i];
    const callTurn = contents[i - 1];
    if (respTurn?.role !== 'user' || !Array.isArray(respTurn.parts) || callTurn?.role !== 'model' || !Array.isArray(callTurn.parts)) {
      return false;
    }
    const responses = respTurn.parts.filter((p: any) => p?.functionResponse);
    if (!responses.length || responses.length !== respTurn.parts.length) return false;
    const callNames = new Set<string>();
    for (const p of callTurn.parts) {
      if (p?.functionCall) {
        const name = String(p.functionCall.name ?? '');
        if (!ACTIVE_PHONE_STEP_TOOLS.has(name)) return false;
        callNames.add(name);
      }
    }
    if (!callNames.size) return false;
    let anyRichTree = false;
    for (const p of responses) {
      const fr = p.functionResponse;
      if (!callNames.has(String(fr.name ?? ''))) return false;
      if (fr.response?.error !== undefined) return false;
      const outText = typeof fr.response?.output === 'string' ? fr.response.output : JSON.stringify(fr.response ?? '');
      if (!isCleanPhoneToolResult(outText)) return false;
      const rich = hasRichPhoneTree(outText);
      if (rich) anyRichTree = true;
      const hasInlineImage = Array.isArray(fr.parts) && fr.parts.some((sub: any) => Boolean(sub?.inlineData));
      if (hasInlineImage && !rich) return false;
    }
    if (trailingImageCarrier && !anyRichTree) return false;
    let rounds = 0;
    for (let j = contents.length - 1; j >= 0; j--) {
      const turn = contents[j];
      if (turn?.role === 'user') {
        if (isGeminiToolImageCarrier(turn)) continue;
        const isFuncResp = Array.isArray(turn.parts) && turn.parts.length > 0 && turn.parts.every((p: any) => Boolean(p?.functionResponse));
        if (!isFuncResp) break;
      } else if (turn?.role === 'model' && Array.isArray(turn.parts) && turn.parts.some((p: any) => Boolean(p?.functionCall))) {
        rounds++;
      }
    }
    return rounds >= 1 && rounds < MAX_FAST_STREAK;
  }

  // Chat Completions format (`chat`).
  const messages = Array.isArray(body.messages) ? body.messages : [];
  if (messages.length < 2) return false;
  let i = messages.length - 1;
  let trailingImageCarrier = false;
  if (isPiAiToolImageCarrier(messages[i])) {
    trailingImageCarrier = true;
    i--;
    if (i >= 0 && isPiAiAssistantBridge(messages[i])) i--;
  }
  const outputs: Array<{ callId: string; text: string; hasImage: boolean }> = [];
  while (i >= 0 && messages[i]?.role === 'tool') {
    outputs.push({
      callId: String(messages[i].tool_call_id ?? ''),
      text: chatMessageText(messages[i].content),
      hasImage: chatContentHasImage(messages[i].content),
    });
    i--;
  }
  if (!outputs.length || i < 0 || messages[i]?.role !== 'assistant') return false;
  const toolCalls = Array.isArray(messages[i].tool_calls) ? messages[i].tool_calls : [];
  if (!toolCalls.length) return false;
  const calls = new Map<string, string>();
  for (const tc of toolCalls) {
    const name = String(tc?.function?.name ?? tc?.custom?.name ?? '');
    if (!ACTIVE_PHONE_STEP_TOOLS.has(name)) return false;
    calls.set(String(tc?.id ?? ''), name);
  }
  let anyRichTree = false;
  for (const out of outputs) {
    if (!calls.has(out.callId) || !isCleanPhoneToolResult(out.text)) return false;
    const rich = hasRichPhoneTree(out.text);
    if (rich) anyRichTree = true;
    if (out.hasImage && !rich) return false;
  }
  if (trailingImageCarrier && !anyRichTree) return false;
  let rounds = 0;
  for (let j = messages.length - 1; j >= 0; j--) {
    const m = messages[j];
    if (m?.role === 'user') {
      if (isPiAiToolImageCarrier(m)) continue;
      break;
    }
    if (m?.role === 'assistant' && Array.isArray(m.tool_calls) && m.tool_calls.length > 0) rounds++;
  }
  return rounds >= 1 && rounds < MAX_FAST_STREAK;
}

// ============================================================================
// Reasoning / thinking adaptation across ALL protocols (zero name lock-in)
// ============================================================================

export interface ReasoningMutation {
  changed: boolean;
  probedControl?: ChatReasoningControl;
  modifiedFields: string[];
  snapshot: Record<string, unknown>;
}

const REASONING_KEYS = [
  'reasoning',
  'reasoning_effort',
  'thinking',
  'enable_thinking',
  'chat_template_kwargs',
  'thinking_budget',
  'thinking_token_budget',
  'output_config',
] as const;

function snapshotReasoningFields(body: any): Record<string, unknown> {
  const snap: Record<string, unknown> = {};
  for (const key of REASONING_KEYS) {
    if (Object.hasOwn(body, key)) snap[key] = structuredClone(body[key]);
  }
  return snap;
}

export function restoreReasoningSnapshot(body: any, snapshot: Record<string, unknown>): void {
  for (const key of REASONING_KEYS) {
    if (Object.hasOwn(snapshot, key)) body[key] = structuredClone(snapshot[key]);
    else delete body[key];
  }
}

/** Pre-strip wire parameters that this exact route previously rejected with 400/422. */
export function stripLearnedRejectedFields(routeKey: string | undefined, body: any): boolean {
  if (!routeKey || !body || typeof body !== 'object') return false;
  const cap = routeCaps.get(routeKey);
  if (!cap) return false;
  let stripped = false;
  if (cap.noSamplingParams) {
    for (const f of ['temperature', 'top_p', 'logprobs', 'top_logprobs']) {
      if (f in body) { delete body[f]; stripped = true; modelFastStats.samplingStripped++; }
    }
  }
  for (const field of cap.rejectedFields) {
    if (field === 'thinking_disable') continue; // only prevents disabling, never strips user's thinking
    if (Object.hasOwn(body, field)) {
      delete body[field];
      stripped = true;
    }
  }
  return stripped;
}

// Disabling thinking mid-turn can produce a tool call with no reasoning to replay
// when a later recovery step re-enables it. Image carriers are still part of that turn.
function hasThinkingToolChain(messages: any[]): boolean {
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i];
    if (m?.role === 'user' && !isPiAiToolImageCarrier(m)) break;
    if (m?.role === 'assistant' && m.tool_calls?.length && (
      typeof m.reasoning_content === 'string' || typeof m.reasoning === 'string'
      || typeof m.thinking === 'string' || m.reasoning_details?.length
    )) return true;
  }
  return false;
}

function historyShowsChatReasoning(messages: unknown): boolean {
  if (!Array.isArray(messages)) return false;
  return messages.some((m: any) =>
    m?.role === 'assistant' && (
      (typeof m.reasoning_content === 'string' && m.reasoning_content.length > 0) ||
      (typeof m.reasoning === 'string' && m.reasoning.length > 0) ||
      (typeof m.thinking === 'string' && m.thinking.length > 0) ||
      (Array.isArray(m.reasoning_details) && m.reasoning_details.length > 0)
    ),
  );
}

function applyChatProbeControl(body: any, control: ChatReasoningControl, stepEffort: 'low' | 'medium'): string {
  if (control === 'enable_thinking') {
    body.enable_thinking = false;
    return 'enable_thinking';
  }
  if (control === 'thinking') {
    body.thinking = { type: 'disabled' };
    return 'thinking';
  }
  body.reasoning_effort = stepEffort;
  return 'reasoning_effort';
}

export function nextChatProbeCandidate(routeKey: string | undefined, model: unknown): ChatReasoningControl | undefined {
  const cap = routeKey ? routeCaps.get(routeKey) : undefined;
  if (cap?.confirmedControl === 'none') return undefined;
  if (cap?.confirmedControl && !cap.rejectedFields.has(cap.confirmedControl)) return cap.confirmedControl;
  for (const candidate of hintDomesticControlOrder(routeKey, model)) {
    if (cap?.rejectedFields.has(candidate)) continue;
    if (candidate === 'thinking' && cap?.rejectedFields.has('thinking_disable')) continue;
    if (cap?.probedNoOp.has(candidate)) continue;
    return candidate;
  }
  return undefined;
}

/**
 * Protocol-first reasoning adaptation for `chatgpt`, `responses`, `chat`, and `anthropic`.
 * NEVER requires a GPT model-name regex: triggers from protocol + wire fields + observed/learned capability.
 */
export function adaptModelReasoning(
  kind: 'chatgpt' | 'responses' | 'chat' | 'anthropic',
  body: any,
  routeKey?: string,
  cfg: ModelFastConfig = config,
): ReasoningMutation {
  const snapshot = snapshotReasoningFields(body ?? {});
  const noop: ReasoningMutation = { changed: false, modifiedFields: [], snapshot };
  if (!cfg.enabled || !body || typeof body !== 'object') return noop;
  if (isRouteFeatureDisabled(routeKey, 'noReasoningDowngrade')) return noop;
  const cap = getRouteCapability(routeKey);
  const target = cfg.stepEffort;
  const targetRank = EFFORT_RANK[target] ?? 2;

  // --- OpenAI Responses & ChatGPT plan protocol (works for ANY model alias!) ---
  if (kind === 'responses' || kind === 'chatgpt') {
    const current = String(body?.reasoning?.effort ?? '').toLowerCase();
    const currentRank = EFFORT_RANK[current] ?? -1;
    if (currentRank <= 0) return noop;
    const canDowngrade = currentRank > targetRank;
    const hasSummary = Boolean(body?.reasoning && typeof body.reasoning === 'object' && body.reasoning.summary);
    if (!canDowngrade && !hasSummary) return noop;
    if (!isCleanPhoneContinuation(kind, body)) return noop;
    body.reasoning = { effort: canDowngrade ? target : current };
    if (canDowngrade) modelFastStats.reasoningDowngraded++;
    if (hasSummary) modelFastStats.summaryStripped++;
    return { changed: true, modifiedFields: ['reasoning'], snapshot };
  }

  // --- Anthropic Messages protocol (official + third-party relays + ANY alias!) ---
  if (kind === 'anthropic') {
    if (!cfg.anthropicThinking) return noop;
    const thinking = body.thinking;
    if (!thinking || typeof thinking !== 'object' || thinking.type === 'disabled') return noop;
    if (!isCleanPhoneContinuation('anthropic', body)) return noop;
    const modified: string[] = [];

    if (thinking.type === 'adaptive') {
      const current = String(body.output_config?.effort ?? 'high').toLowerCase();
      const currentRank = EFFORT_RANK[current] ?? 4;
      if (currentRank <= targetRank) return noop;
      body.output_config = { ...(body.output_config && typeof body.output_config === 'object' ? body.output_config : {}), effort: target };
      modified.push('output_config');
      modelFastStats.anthropicThinkingDowngraded++;
      modelFastStats.reasoningDowngraded++;
      return { changed: true, modifiedFields: modified, snapshot };
    }

    if (thinking.type === 'enabled') {
      const hasTurnThinking = anthropicCurrentTurnHasThinking(body.messages);
      const currentBudget = Number(thinking.budget_tokens) || 0;
      const minValidBudget = target === 'medium' ? 1536 : 1024;
      if (hasTurnThinking) {
        // Keep a valid >=1024 thinking budget when the current turn already has signed thinking blocks
        // so a later recovery step NEVER hits Anthropic's "Expected thinking or redacted_thinking" 400!
        if (currentBudget > minValidBudget) {
          body.thinking = { ...thinking, budget_tokens: minValidBudget };
          modified.push('thinking');
          modelFastStats.anthropicThinkingDowngraded++;
          modelFastStats.reasoningDowngraded++;
          return { changed: true, modifiedFields: modified, snapshot };
        }
        return noop;
      }
      // Current turn has NO signed thinking blocks yet -> safe to disable thinking on clean mechanical step!
      if (!cap?.rejectedFields.has('thinking_disable')) {
        body.thinking = { type: 'disabled' };
        modified.push('thinking');
        modelFastStats.anthropicThinkingDisabled++;
        modelFastStats.reasoningDowngraded++;
        return { changed: true, modifiedFields: modified, snapshot };
      }
      if (currentBudget > minValidBudget) {
        body.thinking = { ...thinking, budget_tokens: minValidBudget };
        modified.push('thinking');
        modelFastStats.anthropicThinkingDowngraded++;
        modelFastStats.reasoningDowngraded++;
        return { changed: true, modifiedFields: modified, snapshot };
      }
    }
    return noop;
  }

  // --- Chat Completions protocol (GPT aliases, DeepSeek, Qwen, GLM, Kimi, OpenRouter, custom relays) ---
  if (!isCleanPhoneContinuation('chat', body)) return noop;

  const keepThinking = hasThinkingToolChain(body.messages);
  const modified: string[] = [];
  let downgradedExplicit = false;

  // 1) Explicit `reasoning_effort` (OpenAI, DeepSeek compat, OpenRouter, Gemini-chat, aliases with reasoning:true)
  if (typeof body.reasoning_effort === 'string' && !cap?.rejectedFields.has('reasoning_effort')) {
    const currentRank = EFFORT_RANK[body.reasoning_effort.toLowerCase()] ?? -1;
    if (currentRank > targetRank) {
      body.reasoning_effort = target;
      modified.push('reasoning_effort');
      downgradedExplicit = true;
    }
  }

  // 2) Explicit nested `reasoning` object (OpenRouter / Together / Ant-Ling)
  if (body.reasoning && typeof body.reasoning === 'object' && !cap?.rejectedFields.has('reasoning')) {
    if (typeof body.reasoning.effort === 'string') {
      const currentRank = EFFORT_RANK[body.reasoning.effort.toLowerCase()] ?? -1;
      const hasSummary = Boolean(body.reasoning.summary);
      if (currentRank > targetRank || hasSummary) {
        const nextEffort = currentRank > targetRank ? target : body.reasoning.effort;
        const { summary: _s, ...rest } = body.reasoning;
        body.reasoning = { ...rest, effort: nextEffort };
        modified.push('reasoning');
        if (hasSummary) modelFastStats.summaryStripped++;
        if (currentRank > targetRank) downgradedExplicit = true;
      }
    } else if (!keepThinking && body.reasoning.enabled === true) {
      body.reasoning = { ...body.reasoning, enabled: false };
      modified.push('reasoning');
      downgradedExplicit = true;
    }
  }

  // 3) Explicit `thinking` (DeepSeek V3.2+, GLM/Z.ai, Doubao, Anthropic-on-Chat proxies)
  if (body.thinking && typeof body.thinking === 'object' && !cap?.rejectedFields.has('thinking')) {
    if (body.thinking.type === 'enabled') {
      if (typeof body.thinking.budget_tokens === 'number' && body.thinking.budget_tokens > 1024) {
        body.thinking = { ...body.thinking, budget_tokens: 1024 };
        modified.push('thinking');
        downgradedExplicit = true;
        modelFastStats.chatThinkingDowngraded++;
      } else if (!keepThinking && !cap?.rejectedFields.has('thinking_disable')) {
        body.thinking = { type: 'disabled' };
        modified.push('thinking');
        downgradedExplicit = true;
        modelFastStats.chatThinkingDowngraded++;
      }
    }
  } else if (typeof body.thinking === 'string' && !cap?.rejectedFields.has('thinking')) {
    const currentRank = EFFORT_RANK[body.thinking.toLowerCase()] ?? -1;
    if (currentRank > targetRank) {
      body.thinking = target;
      modified.push('thinking');
      downgradedExplicit = true;
      modelFastStats.chatThinkingDowngraded++;
    }
  }

  // 4) Explicit `enable_thinking: true` (Qwen / DashScope / SiliconFlow / vLLM / SGLang)
  if (!keepThinking && body.enable_thinking === true && !cap?.rejectedFields.has('enable_thinking')) {
    body.enable_thinking = false;
    modified.push('enable_thinking');
    downgradedExplicit = true;
    modelFastStats.chatThinkingDowngraded++;
  }

  // 5) Explicit `chat_template_kwargs.enable_thinking: true` (vLLM / SGLang chat-template)
  if (!keepThinking && body.chat_template_kwargs && typeof body.chat_template_kwargs === 'object'
      && body.chat_template_kwargs.enable_thinking === true && !cap?.rejectedFields.has('chat_template_kwargs')) {
    body.chat_template_kwargs = { ...body.chat_template_kwargs, enable_thinking: false };
    modified.push('chat_template_kwargs');
    downgradedExplicit = true;
    modelFastStats.chatThinkingDowngraded++;
  }

  // 6) Explicit numeric thinking budget caps
  for (const bField of ['thinking_budget', 'thinking_token_budget'] as const) {
    if (typeof body[bField] === 'number' && body[bField] > 512 && !cap?.rejectedFields.has(bField)) {
      body[bField] = 512;
      modified.push(bField);
      downgradedExplicit = true;
      modelFastStats.chatThinkingDowngraded++;
    }
  }

  if (modified.length > 0) {
    if (downgradedExplicit) modelFastStats.reasoningDowngraded++;
    return { changed: true, modifiedFields: modified, snapshot };
  }

  // 7) Probe-based domestic / alias reasoning adaptation:
  //    When NO reasoning field was emitted by pi-ai (e.g., arbitrary relay alias without metadata),
  //    trigger optimistic probe if:
  //      (a) prior response on this route emitted reasoning/thinking (`observedReasoning`), OR
  //      (b) conversation history already carries `reasoning_content`/`reasoning`/`thinking`, OR
  //      (c) route/model hints a default-thinking domestic model (initial hint only).
  const hasExplicitReasoningField = Object.hasOwn(body, 'reasoning_effort') || Object.hasOwn(body, 'thinking')
    || Object.hasOwn(body, 'enable_thinking') || Object.hasOwn(body, 'reasoning');
  if (
    cfg.domesticProbe && !keepThinking && !hasExplicitReasoningField
    && (cap?.observedReasoning || historyShowsChatReasoning(body.messages) || hintsDefaultThinkingModel(routeKey, body.model))
  ) {
    const candidate = nextChatProbeCandidate(routeKey, body.model);
    if (candidate) {
      const field = applyChatProbeControl(body, candidate, target);
      modelFastStats.chatReasoningProbed++;
      modelFastStats.reasoningDowngraded++;
      return { changed: true, probedControl: candidate, modifiedFields: [field], snapshot };
    }
  }

  return noop;
}

/** Backwards-compatible wrapper for 287 callers and tests. */
export function adaptGptReasoning(
  kind: 'chatgpt' | 'responses' | 'chat',
  body: any,
  cfg: ModelFastConfig = config,
  routeKey?: string,
): boolean {
  return adaptModelReasoning(kind, body, routeKey, cfg).changed;
}

function anthropicCurrentTurnHasThinking(messages: unknown): boolean {
  if (!Array.isArray(messages)) return false;
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i];
    if (m?.role === 'user') {
      const isToolTurn = Array.isArray(m.content) && m.content.length > 0 && m.content.every((b: any) => b?.type === 'tool_result');
      if (!isToolTurn) break;
    } else if (m?.role === 'assistant' && Array.isArray(m.content)) {
      if (m.content.some((b: any) => b?.type === 'thinking' || b?.type === 'redacted_thinking')) return true;
    }
  }
  return false;
}

// ============================================================================
// Anthropic Prompt Caching (<=4 optimal breakpoints + third-party relay learning)
// ============================================================================

export function stripAnthropicCacheControl(body: any): boolean {
  if (!body || typeof body !== 'object') return false;
  let removed = false;
  if (Array.isArray(body.tools)) {
    for (const t of body.tools) {
      if (t && typeof t === 'object' && 'cache_control' in t) { delete t.cache_control; removed = true; }
    }
  }
  if (Array.isArray(body.system)) {
    for (const b of body.system) {
      if (b && typeof b === 'object' && 'cache_control' in b) { delete b.cache_control; removed = true; }
    }
  }
  if (Array.isArray(body.messages)) {
    for (const m of body.messages) {
      if (Array.isArray(m?.content)) {
        for (const b of m.content) {
          if (b && typeof b === 'object' && 'cache_control' in b) { delete b.cache_control; removed = true; }
        }
      }
    }
  }
  return removed;
}

function lastCacheableBlock(content: unknown): any {
  if (!Array.isArray(content)) return undefined;
  for (let i = content.length - 1; i >= 0; i--) {
    const b = content[i];
    if (b && typeof b === 'object' && (
      b.type === 'text' || b.type === 'image' || b.type === 'tool_result' || b.type === 'document'
    )) {
      return b;
    }
  }
  return undefined;
}

function existingAnthropicTtl(body: any): string | undefined {
  const scan = (arr: unknown): string | undefined => {
    if (!Array.isArray(arr)) return undefined;
    for (const item of arr) {
      if (typeof item?.cache_control?.ttl === 'string') return item.cache_control.ttl;
    }
    return undefined;
  };
  return scan(body?.system) ?? scan(body?.tools);
}

/**
 * Normalize and optimize Anthropic `cache_control` breakpoints (strictly <=4, matching Anthropic's
 * tools -> system -> messages cache hierarchy) across BOTH official api.anthropic.com and third-party
 * Anthropic-compatible relays:
 *   BP1: tools[last] (caches ~5,500-token tool schemas)
 *   BP2: system[last] (caches static system instructions)
 *   BP3: previous user/tool_result turn end (guarantees exact prefix HIT even across >20 blocks!)
 *   BP4: current messages[last] (writes checkpoint for next step)
 * Third-party relays omit `ttl` (plain `{ type: 'ephemeral' }`). Relays that previously rejected
 * `cache_control` with 400/422 have all `cache_control` markers stripped cleanly before sending.
 */
export function applyAnthropicCacheBreakpoints(
  body: any,
  routeKey: string | undefined,
  isOfficialAnthropic: boolean,
  cfg: ModelFastConfig = config,
): { applied: boolean; breakpoints: number } {
  if (!body || typeof body !== 'object') return { applied: false, breakpoints: 0 };
  if (isRouteFeatureDisabled(routeKey, 'noAnthropicCache')) {
    stripAnthropicCacheControl(body);
    return { applied: false, breakpoints: 0 };
  }
  if (!cfg.enabled || !cfg.anthropicCache) return { applied: false, breakpoints: 0 };

  const ttl = isOfficialAnthropic ? existingAnthropicTtl(body) : undefined;
  const marker = ttl ? { type: 'ephemeral', ttl } : { type: 'ephemeral' };

  // Clear stale/scattered breakpoints first so total NEVER exceeds Anthropic's hard limit of 4.
  stripAnthropicCacheControl(body);
  let breakpoints = 0;

  // BP1: last tool definition
  if (Array.isArray(body.tools) && body.tools.length > 0) {
    const lastTool = body.tools[body.tools.length - 1];
    if (lastTool && typeof lastTool === 'object') {
      lastTool.cache_control = { ...marker };
      breakpoints++;
    }
  }

  // BP2: last system block
  if (typeof body.system === 'string' && body.system.length > 0) {
    body.system = [{ type: 'text', text: body.system }];
  }
  if (Array.isArray(body.system) && body.system.length > 0) {
    const lastSys = body.system[body.system.length - 1];
    if (lastSys && typeof lastSys === 'object' && lastSys.type === 'text') {
      lastSys.cache_control = { ...marker };
      breakpoints++;
    }
  }

  // BP3 + BP4: penultimate user message (stable prior-turn hit anchor) + last user message (current write checkpoint)
  if (Array.isArray(body.messages) && body.messages.length > 0) {
    const userIndices: number[] = [];
    for (let i = 0; i < body.messages.length; i++) {
      if (body.messages[i]?.role === 'user') userIndices.push(i);
    }
    const targetIndices: number[] = [];
    if (userIndices.length >= 2 && breakpoints + 2 <= 4) {
      targetIndices.push(userIndices[userIndices.length - 2]!, userIndices[userIndices.length - 1]!);
    } else if (userIndices.length >= 1 && breakpoints + 1 <= 4) {
      targetIndices.push(userIndices[userIndices.length - 1]!);
    }
    for (const idx of targetIndices) {
      const m = body.messages[idx];
      if (typeof m.content === 'string' && m.content.length > 0) {
        m.content = [{ type: 'text', text: m.content, cache_control: { ...marker } }];
        breakpoints++;
      } else {
        const block = lastCacheableBlock(m.content);
        if (block) {
          block.cache_control = { ...marker };
          breakpoints++;
        }
      }
    }
  }

  if (breakpoints > 0) modelFastStats.anthropicCacheApplied++;
  return { applied: breakpoints > 0, breakpoints };
}

// ============================================================================
// Gemini Native fast layer (implicit cache prefix alignment, thinkingBudget, mediaResolution)
// ============================================================================

const VOLATILE_SYSTEM_PATTERNS = [
  /^Start independent delegations with `fork_agent` or `subagent` together in one assistant message\b/,
  /^Time sampled while preparing turn \d+, step \d+:/,
];

function isVolatileParagraph(text: string): boolean {
  const t = text.trim();
  return VOLATILE_SYSTEM_PATTERNS.some(re => re.test(t));
}

function isTimeSnapshotText(text: string): boolean {
  return /^Time sampled while preparing turn \d+, step \d+:/.test(text.trim());
}

/**
 * Align Gemini Native request payload for implicit prompt caching (static-first, dynamic-last):
 * 1. Lifts any volatile paragraphs (delegation hints / timestamps) out of `systemInstruction` into
 *    the tail user turn (never breaking `systemInstruction` + `tools` byte identity).
 * 2. Within multi-part `user` turns in `contents`, places dynamic `Time sampled while preparing...`
 *    parts after static context parts so the leading prefix stays maximally byte-stable.
 */
export function alignGeminiImplicitCachePrefix(body: any, cfg: ModelFastConfig = config): boolean {
  if (!cfg.enabled || !cfg.geminiCacheAlign || !body || typeof body !== 'object') return false;
  let changed = false;

  // 1) Keep systemInstruction 100% static.
  const lifted: string[] = [];
  const sys = body.systemInstruction;
  if (typeof sys === 'string') {
    const paragraphs = sys.split('\n\n');
    const kept: string[] = [];
    for (const p of paragraphs) {
      if (isVolatileParagraph(p)) lifted.push(p);
      else kept.push(p);
    }
    if (lifted.length) {
      body.systemInstruction = kept.join('\n\n');
      changed = true;
    }
  } else if (sys && typeof sys === 'object' && Array.isArray(sys.parts)) {
    const nextParts: any[] = [];
    for (const part of sys.parts) {
      if (typeof part?.text !== 'string') { nextParts.push(part); continue; }
      const paragraphs = part.text.split('\n\n');
      const kept: string[] = [];
      for (const p of paragraphs) {
        if (isVolatileParagraph(p)) lifted.push(p);
        else kept.push(p);
      }
      if (kept.length !== paragraphs.length) {
        changed = true;
        const joined = kept.join('\n\n');
        if (joined) nextParts.push({ ...part, text: joined });
      } else {
        nextParts.push(part);
      }
    }
    if (changed) body.systemInstruction = { ...sys, parts: nextParts };
  }

  // Append lifted volatile lines to the latest human user turn (never after a functionResponse turn).
  if (lifted.length && Array.isArray(body.contents) && body.contents.length > 0) {
    const volatileText = lifted.join('\n\n');
    let targetUser: any;
    for (let i = body.contents.length - 1; i >= 0; i--) {
      const turn = body.contents[i];
      if (turn?.role === 'user' && Array.isArray(turn.parts)
          && !turn.parts.some((p: any) => Boolean(p?.functionResponse))
          && !isGeminiToolImageCarrier(turn)) {
        targetUser = turn;
        break;
      }
    }
    if (targetUser) {
      targetUser.parts = [...targetUser.parts, { text: volatileText }];
    }
  }

  // 2) Inside any multi-part user turn (excluding functionResponse/image carriers), move dynamic time parts last.
  if (Array.isArray(body.contents)) {
    for (const turn of body.contents) {
      if (turn?.role !== 'user' || !Array.isArray(turn.parts) || turn.parts.length < 2) continue;
      if (turn.parts.some((p: any) => Boolean(p?.functionResponse))) continue;
      const staticParts: any[] = [];
      const dynamicParts: any[] = [];
      for (const p of turn.parts) {
        if (typeof p?.text === 'string' && isTimeSnapshotText(p.text)) dynamicParts.push(p);
        else staticParts.push(p);
      }
      if (dynamicParts.length > 0 && staticParts.length > 0) {
        const reordered = [...staticParts, ...dynamicParts];
        const moved = reordered.some((p, idx) => p !== turn.parts[idx]);
        if (moved) {
          turn.parts = reordered;
          changed = true;
        }
      }
    }
  }

  if (changed) modelFastStats.geminiCacheAligned++;
  return changed;
}

export interface GeminiThinkingMutation {
  changed: boolean;
  probed: boolean;
  originalThinkingConfig: unknown;
  hadThinkingConfig: boolean;
  appliedBudget?: number;
}

/**
 * Gemini Native thinkingBudget / thinkingLevel grading on clean mechanical phone continuation steps.
 * Triggered purely by protocol (`gemini-native`) + wire `thinkingConfig` (or response-observed `thought`),
 * never gated on model name regex.
 */
export function adaptGeminiThinking(
  routeKey: string | undefined,
  body: any,
  modelId: string | undefined,
  cfg: ModelFastConfig = config,
): GeminiThinkingMutation {
  const genCfg = body?.generationConfig;
  const hadThinkingConfig = Boolean(genCfg && typeof genCfg === 'object' && Object.hasOwn(genCfg, 'thinkingConfig'));
  const originalThinkingConfig = hadThinkingConfig ? structuredClone(genCfg.thinkingConfig) : undefined;
  const noop: GeminiThinkingMutation = { changed: false, probed: false, originalThinkingConfig, hadThinkingConfig };

  if (!cfg.enabled || !cfg.geminiThinking || !body || typeof body !== 'object') return noop;
  if (isRouteFeatureDisabled(routeKey, 'noReasoningDowngrade')) return noop;
  if (!isCleanPhoneContinuation('gemini-native', body)) return noop;

  const cap = getRouteCapability(routeKey);
  const leaf = modelLeaf(modelId);
  // Safe universal floor is 512 (valid on 2.5 Pro, 2.5 Flash, 2.5 Flash-Lite & unknown aliases).
  // Explicit non-lite 2.5 Pro / 2.5 Flash accept >=128, so use 256 for stepEffort='low' unless a higher floor was learned.
  const explicitNonLite = /^gemini-2\.5-(?:pro|flash)(?:[-.]|$)/.test(leaf) && !leaf.includes('lite');
  const baseTarget = cfg.stepEffort === 'medium' ? 1024 : (explicitNonLite ? 256 : 512);
  const targetBudget = Math.max(baseTarget, cap?.minGeminiBudget ?? 0);

  const tc = genCfg?.thinkingConfig;
  if (tc && typeof tc === 'object') {
    if (typeof tc.thinkingBudget === 'number') {
      const cur = tc.thinkingBudget;
      if (cur === -1 || cur > targetBudget) {
        body.generationConfig = { ...genCfg, thinkingConfig: { ...tc, thinkingBudget: targetBudget } };
        modelFastStats.geminiThinkingDowngraded++;
        modelFastStats.reasoningDowngraded++;
        return { changed: true, probed: false, originalThinkingConfig, hadThinkingConfig, appliedBudget: targetBudget };
      }
      return noop;
    }
    if (typeof tc.thinkingLevel === 'string') {
      const cur = tc.thinkingLevel.toUpperCase();
      const targetLevel = cfg.stepEffort === 'medium' ? 'MEDIUM' : 'LOW';
      const rankMap: Record<string, number> = { MINIMAL: 1, LOW: 2, MEDIUM: 3, HIGH: 4 };
      if ((rankMap[cur] ?? 0) > (rankMap[targetLevel] ?? 2)) {
        body.generationConfig = { ...genCfg, thinkingConfig: { ...tc, thinkingLevel: targetLevel } };
        modelFastStats.geminiThinkingDowngraded++;
        modelFastStats.reasoningDowngraded++;
        return { changed: true, probed: false, originalThinkingConfig, hadThinkingConfig };
      }
      return noop;
    }
  }

  // Alias without explicit thinkingConfig that was observed emitting `thought` / `thoughtsTokenCount > 0` on Step 1:
  if (!hadThinkingConfig && cap?.observedReasoning && !cap.rejectedFields.has('thinkingConfig')) {
    body.generationConfig = {
      ...(genCfg && typeof genCfg === 'object' ? genCfg : {}),
      thinkingConfig: { thinkingBudget: targetBudget },
    };
    modelFastStats.geminiThinkingDowngraded++;
    modelFastStats.reasoningDowngraded++;
    return { changed: true, probed: true, originalThinkingConfig, hadThinkingConfig, appliedBudget: targetBudget };
  }

  return noop;
}

/**
 * Set `generationConfig.mediaResolution = 'MEDIA_RESOLUTION_LOW'` on Gemini Native ONLY when the request
 * contains live `inlineData` images AND EVERY ONE of them is accompanied by a rich native UI tree.
 */
export function gradeGeminiMediaResolution(
  routeKey: string | undefined,
  body: any,
  cfg: ModelFastConfig = config,
): boolean {
  if (!cfg.enabled || !cfg.lowDetailWithTree || !body || typeof body !== 'object') return false;
  if (isRouteFeatureDisabled(routeKey, 'noMediaResolution')) return false;
  if (body.generationConfig?.mediaResolution) return false;
  const contents = Array.isArray(body.contents) ? body.contents : [];
  let imageTurns = 0;
  for (let i = 0; i < contents.length; i++) {
    const turn = contents[i];
    if (!turn || !Array.isArray(turn.parts)) continue;
    // Inline images inside functionResponse.parts (Gemini 3+)
    for (const p of turn.parts) {
      if (p?.functionResponse && Array.isArray(p.functionResponse.parts)) {
        const hasImg = p.functionResponse.parts.some((sub: any) => Boolean(sub?.inlineData));
        if (hasImg) {
          const outText = typeof p.functionResponse.response?.output === 'string' ? p.functionResponse.response.output : '';
          if (!hasRichPhoneTree(outText)) return false;
          imageTurns++;
        }
      }
    }
    // Standalone image carrier turn right after functionResponse (Gemini <3)
    if (isGeminiToolImageCarrier(turn)) {
      const prev = contents[i - 1];
      const prevRich = prev?.role === 'user' && Array.isArray(prev.parts) && prev.parts.some((p: any) => {
        const outText = typeof p?.functionResponse?.response?.output === 'string' ? p.functionResponse.response.output : '';
        return hasRichPhoneTree(outText);
      });
      if (!prevRich) return false;
      imageTurns++;
      continue;
    }
    // Any other user image (e.g., user-uploaded photo or standalone screenshot): keep default resolution!
    if (turn.parts.some((p: any) => Boolean(p?.inlineData))) return false;
  }
  if (imageTurns === 0) return false;
  body.generationConfig = {
    ...(body.generationConfig && typeof body.generationConfig === 'object' ? body.generationConfig : {}),
    mediaResolution: 'MEDIA_RESOLUTION_LOW',
  };
  modelFastStats.geminiMediaLow++;
  return true;
}

// ============================================================================
// Vision detail grading for Responses / ChatGPT / Chat (protocol-first, zero name lock-in)
// ============================================================================

export interface ImageDetailMutation {
  changed: number;
  restore: () => void;
}

/**
 * Deterministic, cache-safe vision detail grading across ALL models on `chatgpt` / `responses` / `chat`:
 * sets `detail: "low"` (85 tokens on OpenAI / lowered token budget on compatible relays) ONLY on images
 * whose OWN tool output already carries a rich native UI tree.
 * Handles BOTH inline `role: "tool"` arrays AND pi-ai's real Chat Completions layout where `image_url`
 * sits in the immediately-following `role: "user"` `"Attached image(s) from tool result:"` carrier message.
 */
export function gradeImageDetailWithUndo(
  kind: 'chatgpt' | 'responses' | 'chat',
  body: any,
  routeKey?: string,
  cfg: ModelFastConfig = config,
): ImageDetailMutation {
  const undo: Array<() => void> = [];
  if (!cfg.enabled || !cfg.lowDetailWithTree || isRouteFeatureDisabled(routeKey, 'noImageDetail')) {
    return { changed: 0, restore: () => {} };
  }
  if (kind === 'responses' || kind === 'chatgpt') {
    for (const item of Array.isArray(body?.input) ? body.input : []) {
      if (item?.type !== 'function_call_output' || !Array.isArray(item.output)) continue;
      const text = responsesOutputText(item.output);
      if (!hasRichPhoneTree(text)) continue;
      for (const block of item.output) {
        if (block?.type === 'input_image' && block.detail !== 'low') {
          const prev = block.detail;
          const had = Object.hasOwn(block, 'detail');
          block.detail = 'low';
          undo.push(() => { if (had) block.detail = prev; else delete block.detail; });
        }
      }
    }
  } else if (kind === 'chat') {
    const messages = Array.isArray(body?.messages) ? body.messages : [];
    for (let i = 0; i < messages.length; i++) {
      const msg = messages[i];
      // Case A: inline `role: 'tool'` array content
      if (msg?.role === 'tool' && Array.isArray(msg.content)) {
        const text = chatMessageText(msg.content);
        if (hasRichPhoneTree(text)) {
          for (const block of msg.content) {
            if (block?.type === 'image_url' && block.image_url && block.image_url.detail !== 'low') {
              const targetObj = block.image_url;
              const prev = targetObj.detail;
              const had = Object.hasOwn(targetObj, 'detail');
              targetObj.detail = 'low';
              undo.push(() => { if (had) targetObj.detail = prev; else delete targetObj.detail; });
            }
          }
        }
        continue;
      }
      // Case B: pi-ai's real wire format: preceding tool message(s) + optional assistant bridge + carrier user message
      if (isPiAiToolImageCarrier(msg)) {
        let j = i - 1;
        if (j >= 0 && isPiAiAssistantBridge(messages[j])) j--;
        let rich = false;
        while (j >= 0 && messages[j]?.role === 'tool') {
          if (hasRichPhoneTree(chatMessageText(messages[j].content))) { rich = true; break; }
          j--;
        }
        if (rich) {
          for (const block of msg.content) {
            if (block?.type === 'image_url' && block.image_url && block.image_url.detail !== 'low') {
              const targetObj = block.image_url;
              const prev = targetObj.detail;
              const had = Object.hasOwn(targetObj, 'detail');
              targetObj.detail = 'low';
              undo.push(() => { if (had) targetObj.detail = prev; else delete targetObj.detail; });
            }
          }
        }
      }
    }
  }
  modelFastStats.imageDetailLow += undo.length;
  return {
    changed: undo.length,
    restore: () => { for (const fn of undo) fn(); },
  };
}

export function gradeImageDetail(
  kind: 'chatgpt' | 'responses' | 'chat',
  body: any,
  cfg: ModelFastConfig = config,
  routeKey?: string,
): number {
  return gradeImageDetailWithUndo(kind, body, routeKey, cfg).changed;
}

// ============================================================================
// OpenAI Responses previous_response_id delta chaining (with relay degradation)
// ============================================================================

const CHAIN_TTL_MS = 5 * 60 * 1000;
const CHAIN_MAX_ENTRIES = 64;

interface ChainEntry {
  responseId: string;
  headerHash: string;
  sentInputCount: number;
  sentInputHash: string;
  outputCallIds: string[];
  at: number;
}

const chainStore = new Map<string, ChainEntry>();

export function resetModelFastState(): void {
  chainStore.clear();
  routeCaps.clear();
  config = { ...DEFAULT_MODEL_FAST };
  Object.assign(modelFastStats, emptyStats());
}
export const resetGptFastState = resetModelFastState;

export function responsesChainHeaderHash(body: any): string {
  return digest(JSON.stringify([body?.model ?? '', body?.instructions ?? null, body?.tools ?? null]));
}

export function isChainDisabled(routeKey: string): boolean {
  return isRouteFeatureDisabled(routeKey, 'noChain');
}

export function disableChainForRoute(routeKey: string): void {
  markRouteFeatureDisabled(routeKey, 'noChain');
}

export function isChatCacheKeyDisabled(routeKey: string): boolean {
  return isRouteFeatureDisabled(routeKey, 'noCacheKey');
}

export function disableChatCacheKeyForRoute(routeKey: string): void {
  markRouteFeatureDisabled(routeKey, 'noCacheKey');
}

export function clearChainScope(scopeKey: string): void {
  chainStore.delete(scopeKey);
}

/**
 * Prepare a Responses API request for optional delta chaining (works for ANY model alias on `responses`!).
 */
export function prepareResponsesChain(
  routeKind: 'chatgpt' | 'responses' | 'chat' | 'anthropic',
  routeKey: string,
  scopeKey: string | undefined,
  body: any,
  cfg: ModelFastConfig = config,
  now = Date.now(),
): { body: any; fullBody: any; chained: boolean; enabledStore: boolean } {
  if (
    !cfg.enabled || !cfg.responsesChain || routeKind !== 'responses' || !scopeKey
    || isRouteFeatureDisabled(routeKey, 'noChain') || !isPhoneToolbox(body?.tools) || !Array.isArray(body?.input)
  ) {
    return { body, fullBody: body, chained: false, enabledStore: false };
  }
  const fullBody = body;
  const headerHash = responsesChainHeaderHash(body);
  const prev = chainStore.get(scopeKey);
  if (
    prev && now - prev.at <= CHAIN_TTL_MS && prev.headerHash === headerHash
    && prev.outputCallIds.length > 0 && body.input.length > prev.sentInputCount
  ) {
    const prefixHash = digest(JSON.stringify(body.input.slice(0, prev.sentInputCount)));
    if (prefixHash === prev.sentInputHash) {
      let tailStart = prev.sentInputCount;
      while (tailStart < body.input.length) {
        const item = body.input[tailStart];
        if (item?.type === 'reasoning' || item?.type === 'function_call' || item?.type === 'custom_tool_call' || (item?.type === 'message' && item?.role === 'assistant')) {
          tailStart++;
          continue;
        }
        break;
      }
      const deltaInput = body.input.slice(tailStart);
      const providedIds = new Set(
        deltaInput
          .filter((item: any) => item?.type === 'function_call_output' || item?.type === 'custom_tool_call_output')
          .map((item: any) => String(item.call_id ?? '')),
      );
      const allCallsAnswered = deltaInput.length > 0 && prev.outputCallIds.every(id => providedIds.has(id));
      if (allCallsAnswered) {
        const chainedBody = {
          ...body,
          store: true,
          previous_response_id: prev.responseId,
          input: deltaInput,
        };
        const fullBytes = Buffer.byteLength(JSON.stringify(fullBody));
        const deltaBytes = Buffer.byteLength(JSON.stringify(chainedBody));
        if (deltaBytes < fullBytes) {
          modelFastStats.chainApplied++;
          modelFastStats.chainSavedBytes += fullBytes - deltaBytes;
          return { body: chainedBody, fullBody, chained: true, enabledStore: true };
        }
      }
    }
  }
  return {
    body: { ...body, store: true },
    fullBody,
    chained: false,
    enabledStore: true,
  };
}

export function recordResponsesChainResult(
  scopeKey: string | undefined,
  fullBody: any,
  responseId: string | undefined,
  outputItems: readonly any[],
  now = Date.now(),
): void {
  if (!scopeKey) return;
  const callIds = outputItems
    .filter(item => (item?.type === 'function_call' || item?.type === 'custom_tool_call') && typeof item.call_id === 'string' && item.call_id)
    .map(item => String(item.call_id));
  if (!responseId || !callIds.length || !Array.isArray(fullBody?.input)) {
    chainStore.delete(scopeKey);
    return;
  }
  chainStore.delete(scopeKey);
  chainStore.set(scopeKey, {
    responseId,
    headerHash: responsesChainHeaderHash(fullBody),
    sentInputCount: fullBody.input.length,
    sentInputHash: digest(JSON.stringify(fullBody.input)),
    outputCallIds: callIds,
    at: now,
  });
  while (chainStore.size > CHAIN_MAX_ENTRIES) {
    chainStore.delete(chainStore.keys().next().value!);
  }
}

/**
 * Attach deterministic `prompt_cache_key` on ANY OpenAI-compatible `chat` route (zero model-name dependency!),
 * with automatic 400/422 strip-and-learn for relays that reject unknown parameters.
 */
export function applyChatCacheKey(
  routeKind: 'chatgpt' | 'responses' | 'chat' | 'anthropic',
  routeKey: string,
  sessionScope: string | undefined,
  body: any,
  cfg: ModelFastConfig = config,
): boolean {
  if (
    !cfg.enabled || !cfg.chatCacheKey || routeKind !== 'chat' || !sessionScope
    || isRouteFeatureDisabled(routeKey, 'noCacheKey') || body?.prompt_cache_key
  ) {
    return false;
  }
  body.prompt_cache_key = 'hh_' + digest(sessionScope).slice(0, 48);
  modelFastStats.chatCacheKeyAdded++;
  return true;
}

// ============================================================================
// Rejection classifiers (400/422 learning downgrade, never stealing auth/quota/context)
// ============================================================================

const NEVER_STEAL_RE = /\breasoning_content\b|context.?length|too many tokens|prompt is too long|quota|insufficient_quota|rate_limit|credit|balance|unauthorized|invalid.?api.?key/i;

export function isChainRejection(status: number, text: string): boolean {
  if (status === 404) return true;
  if (status !== 400 && status !== 422 && status !== 500 && status !== 501) return false;
  if (/web_search|reasoning\.encrypted_content|prompt_cache_key/i.test(text) || NEVER_STEAL_RE.test(text)) return false;
  return /previous_response_id|response.*not found|not_found|stateless|store|unsupported|unknown.*param|unrecognized|not allowed|invalid_request|不支持|找不到/i.test(text) || !text.trim();
}

export function isStoreRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  return /"store"|\bstore\b|stateless/i.test(text);
}

export function isCacheKeyRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  if (/\b(?:reasoning_effort|enable_thinking|thinking|reasoning|chat_template_kwargs|detail|temperature|top_p)\b/i.test(text) && !/prompt_cache_key/i.test(text)) {
    return false;
  }
  return /prompt_cache_key|unrecognized|unknown.*(?:param|field|arg)|additional properties|extra_forbidden|extra inputs are not permitted/i.test(text);
}

export function isAnthropicCacheRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  if (/\b(?:thinking|budget_tokens|output_config|effort)\b/i.test(text) && !/cache_control|ephemeral/i.test(text)) {
    return false;
  }
  return /cache_control|ephemeral|prompt.?caching|extra_forbidden|additional properties|unrecognized|unknown.*(?:param|field)|not permitted/i.test(text);
}

export function isReasoningRejection(status: number, text: string, modifiedFields: readonly string[]): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  if (/web_search|prompt_cache_key|cache_control|reasoning\.encrypted_content|max_(?:output_|completion_)?tokens/i.test(text)) return false;
  const mentionsField = modifiedFields.some(f => new RegExp(`\\b${f.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`, 'i').test(text));
  if (mentionsField) return true;
  return /reasoning|thinking|effort|budget_tokens|output_config|enable_thinking|extra_forbidden|additional properties|unrecognized|unknown.*(?:param|field|arg)|unsupported.*(?:param|value|field)|not supported|not permitted|invalid.*(?:effort|thinking|reasoning)/i.test(text);
}

export function isExplicitReasoningFieldRejection(status: number, text: string, field: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return new RegExp(`\\b${field.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`, 'i').test(text)
    && /unsupported|not supported|unknown|unrecognized|invalid|extra_forbidden|not permitted|additional properties|不支持|未知/i.test(text);
}

export function isImageDetailRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return /\bdetail\b|image_url|input_image/i.test(text)
    && /unsupported|not supported|unknown|unrecognized|invalid|extra_forbidden|not permitted|additional properties/i.test(text);
}

export function isSamplingParamRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return /\b(?:temperature|top_p|logprobs|top_logprobs)\b/i.test(text)
    && /unsupported|not supported|only the default|does not support|invalid|not allowed|不支持/i.test(text);
}

export function isGeminiThinkingRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return /thinkingConfig|thinking_config|thinkingBudget|thinking_budget|thinkingLevel|thinking_level|budget|INVALID_ARGUMENT|unknown name/i.test(text);
}

export function isGeminiMediaResolutionRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return /mediaResolution|media_resolution|MEDIA_RESOLUTION/i.test(text);
}
