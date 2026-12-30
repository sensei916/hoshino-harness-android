import { digest, chainStore, type ModelFastConfig, config, modelFastStats } from './fast-settings.js';
import { isRouteFeatureDisabled, markRouteFeatureDisabled } from './fast-routes.js';
import { isPhoneToolbox } from './fast-phone-signals.js';

// ============================================================================
// OpenAI Responses previous_response_id delta chaining (with relay degradation)
// ============================================================================

const CHAIN_TTL_MS = 5 * 60 * 1000;
const CHAIN_MAX_ENTRIES = 64;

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
