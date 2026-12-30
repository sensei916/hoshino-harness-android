import { type ChatReasoningControl, routeCaps, modelFastStats, type ModelFastConfig, config, EFFORT_RANK } from './fast-settings.js';
import { isPiAiToolImageCarrier } from './fast-phone-signals.js';
import { hintDomesticControlOrder, hintsDefaultThinkingModel } from './fast-models.js';
import { isRouteFeatureDisabled, getRouteCapability } from './fast-routes.js';
import { isCleanPhoneContinuation } from './fast-continuation.js';
import { anthropicCurrentTurnHasThinking } from './fast-cache.js';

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
