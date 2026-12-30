import { type ModelFastConfig, config, modelFastStats } from './fast-settings.js';
import { isRouteFeatureDisabled, getRouteCapability } from './fast-routes.js';
import { isCleanPhoneContinuation } from './fast-continuation.js';
import { modelLeaf } from './fast-models.js';
import { hasRichPhoneTree, isGeminiToolImageCarrier, responsesOutputText, chatMessageText,
  isPiAiToolImageCarrier, isPiAiAssistantBridge } from './fast-phone-signals.js';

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
