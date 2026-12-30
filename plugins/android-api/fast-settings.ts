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

export let config: ModelFastConfig = { ...DEFAULT_MODEL_FAST };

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

export const digest = (value: string) => createHash('sha256').update(value).digest('hex');

export const EFFORT_RANK: Record<string, number> = {
  off: 0,
  none: 0,
  minimal: 1,
  low: 2,
  medium: 3,
  high: 4,
  xhigh: 5,
  max: 6,
};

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

export const routeCaps = new Map<string, RouteCapability>();

interface ChainEntry {
  responseId: string;
  headerHash: string;
  sentInputCount: number;
  sentInputHash: string;
  outputCallIds: string[];
  at: number;
}

export const chainStore = new Map<string, ChainEntry>();

export function resetModelFastState(): void {
  chainStore.clear();
  routeCaps.clear();
  config = { ...DEFAULT_MODEL_FAST };
  Object.assign(modelFastStats, emptyStats());
}
export const resetGptFastState = resetModelFastState;
