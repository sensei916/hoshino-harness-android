import { currentWireScope, sendWithOutputCapacity } from './wire-capacity.js';
import { createHash } from 'node:crypto';
import { adaptModelReasoning, applyAnthropicCacheBreakpoints, applyChatCacheKey, clearChainScope,
  disableChainForRoute, disableChatCacheKeyForRoute, getModelFastConfig, gradeImageDetailWithUndo,
  isAnthropicCacheRejection, isCacheKeyRejection, isChainRejection, isExplicitReasoningFieldRejection,
  isImageDetailRejection, isPhoneOnlyToolbox, isReasoningRejection, isSamplingParamRejection,
  isStoreRejection, markRouteFeatureDisabled, markRouteFieldRejected, modelFastStats,
  nextChatProbeCandidate, observeRouteReasoning, prepareResponsesChain, recordChatProbeOutcome,
  recordResponsesChainResult, restoreReasoningSnapshot, stripAnthropicCacheControl,
  stripLearnedRejectedFields, type ChatReasoningControl, type ImageDetailMutation,
  type ReasoningMutation } from './model-fast.js';
import { type SearchRoute, routes, type SearchMode, decide, rewriteRequest, hooks, errorMentions,
  learned, planErrorMessage } from './search-routes.js';
import { type StreamOutcome, transformResponses, frame, transformAnthropic, transformChat } from './search-events.js';

let installed = false;

function streamOf(gen: AsyncGenerator<Uint8Array>): ReadableStream<Uint8Array> {
  return new ReadableStream({
    async pull(controller) { try { const { value, done } = await gen.next(); if (done) controller.close(); else controller.enqueue(value); } catch (error) { controller.error(error); } },
    async cancel() { await gen.return(undefined); },
  });
}

function findRoute(url: URL): { route: SearchRoute; path: string } | undefined {
  const raw = url.href.replace(/[?#].*$/, '');
  const selected = currentWireScope()?.provider;
  const candidates = selected ? routes.filter(route => route.route === selected) : routes;
  for (const route of candidates) {
    if (!raw.startsWith(route.base + '/')) continue;
    const path = raw.slice(route.base.length);
    const ok = route.kind === 'anthropic' ? path === '/v1/messages' : route.kind === 'chat' ? path === '/chat/completions' : path === '/responses';
    if (ok) return { route, path };
  }
  return undefined;
}

function jsonResponse(status: number, payload: unknown, headers: Headers) {
  const h = new Headers(headers); h.set('content-type', 'application/json'); h.delete('content-length'); h.delete('content-encoding');
  return new Response(JSON.stringify(payload), { status, headers: h });
}

/** Wrap one model request. Exported for tests; installHostedSearchFetch() wires it into globalThis.fetch. */
export async function hostedFetch(original: typeof fetch, input: any, init: any): Promise<Response> {
  const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input?.url;
  if (!raw || (init?.method ?? 'GET').toUpperCase() !== 'POST' || typeof init?.body !== 'string') return original(input, init);
  let url: URL; try { url = new URL(raw); } catch { return original(input, init); }
  const match = findRoute(url); if (!match) return original(input, init);
  let parsed: any; try { parsed = JSON.parse(init.body); } catch { return original(input, init); }
  const { route } = match; const model = String(parsed?.model ?? '');
  const cfg = route.models[model] ?? { mode: 'auto' as SearchMode };
  const fastCfg = getModelFastConfig();
  const skipHostedForPhone = fastCfg.enabled && cfg.mode !== 'on' && isPhoneOnlyToolbox(parsed?.tools);
  const decision = skipHostedForPhone ? {} : decide(route, model);
  if (skipHostedForPhone) modelFastStats.hostedSearchSkipped++;
  let headers = new Headers(init.headers);
  const routeKey = `${url.origin}${url.pathname}\u0000${model}`;
  const isOfficialAnthropic = url.hostname === 'api.anthropic.com';
  const wireScope = currentWireScope();
  const scopeKey = wireScope?.sessionId
    ? createHash('sha256').update(JSON.stringify([
        wireScope.sessionId, url.origin, url.pathname, model,
        headers.get('authorization'), headers.get('x-api-key'),
      ])).digest('hex')
    : undefined;
  const send = (body: any, retryLimit = false) => {
    headers.delete('content-length');
    return sendWithOutputCapacity(route.kind, raw, headers, body, init.signal,
      next => original(raw, { ...init, headers, body: JSON.stringify(next) }), retryLimit);
  };

  let attemptMethod = decision.method;
  let reasoningMut: ReasoningMutation = { changed: false, modifiedFields: [], snapshot: {} };
  let imageMut: ImageDetailMutation = { changed: 0, restore: () => {} };
  let appliedAnthropicCache = false;
  const buildBody = (method: string | undefined, probe = false) => {
    const built = rewriteRequest(route, parsed, method, probe);
    stripLearnedRejectedFields(routeKey, built.body);
    if (route.kind === 'anthropic') {
      appliedAnthropicCache = applyAnthropicCacheBreakpoints(built.body, routeKey, isOfficialAnthropic, fastCfg).applied;
      reasoningMut = adaptModelReasoning('anthropic', built.body, routeKey, fastCfg);
      imageMut = { changed: 0, restore: () => {} };
    } else {
      appliedAnthropicCache = false;
      reasoningMut = adaptModelReasoning(route.kind, built.body, routeKey, fastCfg);
      imageMut = gradeImageDetailWithUndo(route.kind, built.body, routeKey, fastCfg);
    }
    return built;
  };
  let request = buildBody(attemptMethod, decision.probe);
  let addedChatCacheKey = applyChatCacheKey(route.kind, routeKey, scopeKey, request.body, fastCfg);
  let chain = prepareResponsesChain(route.kind, routeKey, scopeKey, request.body, fastCfg);
  request = { ...request, body: chain.body };
  let response = await send(request.body, true);
  let refreshed = false; let refusedHosted = false;
  const syncBodyOnChain = (mutate: (target: any) => void) => {
    mutate(request.body);
    if (chain.fullBody && chain.fullBody !== request.body) mutate(chain.fullBody);
  };
  for (let guard = 0; guard < 7 && !response.ok; guard++) {
    const status = response.status;
    if (status === 401 && route.kind === 'chatgpt' && !refreshed && hooks.refreshCredential) {
      refreshed = true; const token = await hooks.refreshCredential(route).catch(() => undefined);
      if (!token) break;
      headers = new Headers(headers); headers.set('authorization', `Bearer ${token}`);
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    if (status < 400 || status >= 500 && !request.hosted && !chain.chained) break;
    const text = await response.clone().text().catch(() => '');
    if ((chain.chained && isChainRejection(status, text)) || (!chain.chained && chain.enabledStore && isStoreRejection(status, text))) {
      disableChainForRoute(routeKey);
      if (scopeKey) clearChainScope(scopeKey);
      modelFastStats.chainFallbacks++;
      chain = { body: chain.fullBody, fullBody: chain.fullBody, chained: false, enabledStore: false };
      request = { ...request, body: chain.fullBody };
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    if (addedChatCacheKey && isCacheKeyRejection(status, text)) {
      disableChatCacheKeyForRoute(routeKey);
      modelFastStats.chatCacheKeyFallbacks++;
      addedChatCacheKey = false;
      const body = { ...request.body }; delete body.prompt_cache_key; request = { ...request, body };
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    if (route.kind === 'anthropic' && appliedAnthropicCache && isAnthropicCacheRejection(status, text)) {
      markRouteFeatureDisabled(routeKey, 'noAnthropicCache');
      modelFastStats.anthropicCacheFallbacks++;
      appliedAnthropicCache = false;
      const body = structuredClone(request.body);
      stripAnthropicCacheControl(body);
      request = { ...request, body };
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    if (reasoningMut.changed && isReasoningRejection(status, text, reasoningMut.modifiedFields)) {
      modelFastStats.chatReasoningFallbacks++;
      if (route.kind === 'chat' && reasoningMut.probedControl) {
        markRouteFieldRejected(routeKey, reasoningMut.probedControl);
        const body = structuredClone(request.body);
        restoreReasoningSnapshot(body, reasoningMut.snapshot);
        const nextCandidate: ChatReasoningControl | undefined = nextChatProbeCandidate(routeKey, model);
        if (nextCandidate) {
          if (nextCandidate === 'enable_thinking') body.enable_thinking = false;
          else if (nextCandidate === 'thinking') body.thinking = { type: 'disabled' };
          else body.reasoning_effort = fastCfg.stepEffort;
          reasoningMut = { changed: true, probedControl: nextCandidate, modifiedFields: [nextCandidate], snapshot: reasoningMut.snapshot };
          modelFastStats.chatReasoningProbed++;
        } else {
          reasoningMut = { changed: false, modifiedFields: [], snapshot: reasoningMut.snapshot };
        }
        request = { ...request, body };
        await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
      }
      if (route.kind === 'chat' && reasoningMut.modifiedFields.includes('thinking') && reasoningMut.modifiedFields.includes('reasoning_effort')) {
        // Combo route (e.g. DeepSeek): disabling `thinking` rejected; restore original `thinking` while keeping `reasoning_effort: low`.
        markRouteFieldRejected(routeKey, 'thinking_disable');
        const body = structuredClone(request.body);
        if (Object.hasOwn(reasoningMut.snapshot, 'thinking')) body.thinking = structuredClone(reasoningMut.snapshot.thinking);
        else delete body.thinking;
        reasoningMut = { ...reasoningMut, modifiedFields: reasoningMut.modifiedFields.filter(f => f !== 'thinking') };
        request = { ...request, body };
        await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
      }
      if (route.kind === 'anthropic' && request.body?.thinking?.type === 'disabled') {
        markRouteFieldRejected(routeKey, 'thinking_disable');
        const body = structuredClone(request.body);
        restoreReasoningSnapshot(body, reasoningMut.snapshot);
        if (body.thinking?.type === 'enabled' && Number(body.thinking.budget_tokens) > 1024) {
          body.thinking = { ...body.thinking, budget_tokens: 1024 };
          reasoningMut = { ...reasoningMut, modifiedFields: ['thinking'] };
        } else {
          reasoningMut = { changed: false, modifiedFields: [], snapshot: reasoningMut.snapshot };
        }
        request = { ...request, body };
        await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
      }
      markRouteFeatureDisabled(routeKey, 'noReasoningDowngrade');
      syncBodyOnChain(b => restoreReasoningSnapshot(b, reasoningMut.snapshot));
      reasoningMut = { changed: false, modifiedFields: [], snapshot: reasoningMut.snapshot };
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    if (route.kind === 'chat') {
      const rejectedParam = (['reasoning_effort', 'enable_thinking', 'thinking', 'reasoning'] as const)
        .find(f => Object.hasOwn(request.body, f) && isExplicitReasoningFieldRejection(status, text, f));
      if (rejectedParam) {
        markRouteFieldRejected(routeKey, rejectedParam);
        modelFastStats.chatReasoningFallbacks++;
        const body = { ...request.body }; delete body[rejectedParam]; request = { ...request, body };
        await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
      }
    }
    if (imageMut.changed > 0 && isImageDetailRejection(status, text)) {
      markRouteFeatureDisabled(routeKey, 'noImageDetail');
      modelFastStats.imageDetailFallbacks++;
      imageMut.restore();
      imageMut = { changed: 0, restore: () => {} };
      if (chain.fullBody && chain.fullBody !== request.body) {
        // Also strip detail on stateless fallback body if Responses chaining was active.
        for (const item of Array.isArray(chain.fullBody.input) ? chain.fullBody.input : []) {
          if (Array.isArray(item?.output)) {
            for (const block of item.output) if (block?.type === 'input_image' && block.detail === 'low') block.detail = 'auto';
          }
        }
      }
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    if ((route.kind === 'responses' || route.kind === 'chat' || route.kind === 'chatgpt')
        && ['temperature', 'top_p', 'logprobs', 'top_logprobs'].some(f => Object.hasOwn(request.body, f))
        && isSamplingParamRejection(status, text)) {
      markRouteFeatureDisabled(routeKey, 'noSamplingParams');
      modelFastStats.samplingStripped++;
      syncBodyOnChain(b => { for (const f of ['temperature', 'top_p', 'logprobs', 'top_logprobs']) delete b[f]; });
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    if (status === 400 && Array.isArray(request.body.include) && (errorMentions(text, '"include"', 'reasoning.encrypted_content', 'web_search_call.action.sources') || /"param"\s*:\s*"include/.test(text))) {
      const body = { ...request.body }; delete body.include;
      if (chain.fullBody && chain.fullBody !== request.body) {
        const full = { ...chain.fullBody }; delete full.include;
        chain = { ...chain, fullBody: full };
      }
      request = { ...request, body };
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    if (request.hosted && status !== 401 && status !== 429) {
      if (attemptMethod === 'responses:web_search' && errorMentions(text, 'web_search', 'tool')) {
        attemptMethod = 'responses:web_search_preview';
        request = buildBody(attemptMethod);
      } else {
        // The provider refused hosted search: send the original request with Hoshino's own search tool.
        refusedHosted = decision.probe || errorMentions(text, 'web_search', 'web search', 'plugins', 'hosted tool', 'tool type');
        hooks.log?.(`hosted search refused by ${route.provider} (${status}); using Hoshino search`);
        attemptMethod = undefined; request = buildBody(undefined);
      }
      addedChatCacheKey = applyChatCacheKey(route.kind, routeKey, scopeKey, request.body, fastCfg);
      chain = prepareResponsesChain(route.kind, routeKey, scopeKey, request.body, fastCfg);
      request = { ...request, body: chain.body };
      await response.body?.cancel().catch(() => undefined); response = await send(request.body); continue;
    }
    break;
  }
  // Only a plain request that then succeeds proves the provider refused hosted search (not some other request error).
  if (refusedHosted && response.ok) { learned.set(route.provider + '\u0000' + model, 'none'); hooks.report?.(route.provider, model, 'none'); }
  if (!response.ok && route.kind === 'chatgpt') {
    const text = await response.text().catch(() => '');
    const friendly = planErrorMessage(response.status, text);
    if (!friendly) return new Response(text, { status: response.status, statusText: response.statusText, headers: response.headers });
    let code = ''; try { const root = JSON.parse(text); code = String(root?.error?.code ?? root?.error?.type ?? ''); } catch { /* keep empty */ }
    return jsonResponse(response.status, { error: { code: code || `http_${response.status}`, type: code || 'chatgpt_plan_error', message: friendly } }, response.headers);
  }
  if (!response.ok || !response.body || !(response.headers.get('content-type') ?? '').includes('text/event-stream')) return response;

  const outcome: StreamOutcome = { searched: false, cited: false };
  const remember = () => { if (attemptMethod && (outcome.searched || outcome.cited)) { const key = route.provider + '\u0000' + model; if (learned.get(key) !== attemptMethod && route.models[model]?.method !== attemptMethod) hooks.report?.(route.provider, model, attemptMethod); learned.set(key, attemptMethod); } };
  const out = new Headers(response.headers); out.delete('content-length'); out.delete('content-encoding');
  if (route.kind === 'chatgpt' || route.kind === 'responses') {
    const first = response; const hostedRequest = request.hosted; const chainedRequest = chain.chained; const storeEnabled = chain.enabledStore; const fullStateless = chain.fullBody;
    let chainRecorded = false;
    const recordChain = (res: StreamOutcome) => {
      if (chainRecorded || !storeEnabled) return;
      chainRecorded = true;
      recordResponsesChainResult(scopeKey, fullStateless, res.responseId, res.outputItems ?? []);
    };
    const gen = (async function* () {
      yield* transformResponses(first.body!, outcome, hostedRequest || chainedRequest, route.kind === 'chatgpt', recordChain);
      if (outcome.failedBeforeOutput && chainedRequest) {
        disableChainForRoute(routeKey);
        if (scopeKey) clearChainScope(scopeKey);
        modelFastStats.chainFallbacks++;
        hooks.log?.(`responses chain failed mid-stream at ${route.provider}; falling back to stateless input`);
        const retry = await send(fullStateless);
        if (!retry.ok || !retry.body) { yield frame({ type: 'error', code: `http_${retry.status}`, message: (planErrorMessage(retry.status, await retry.text().catch(() => '')) ?? `HTTP ${retry.status}`) }); return; }
        const second: StreamOutcome = { searched: false, cited: false };
        yield* transformResponses(retry.body, second, false, route.kind === 'chatgpt');
      } else if (outcome.failedBeforeOutput && hostedRequest) {
        hooks.log?.(`hosted search failed mid-stream at ${route.provider}; retrying with Hoshino search`);
        attemptMethod = undefined;
        const retry = await send(buildBody(undefined).body);
        if (!retry.ok || !retry.body) { yield frame({ type: 'error', code: `http_${retry.status}`, message: (planErrorMessage(retry.status, await retry.text().catch(() => '')) ?? `HTTP ${retry.status}`) }); return; }
        const second: StreamOutcome = { searched: false, cited: false };
        yield* transformResponses(retry.body, second, false, route.kind === 'chatgpt');
      } else if (outcome.failedBeforeOutput) {
        yield frame({ type: 'error', message: outcome.failedBeforeOutput });
      } else {
        recordChain(outcome);
      }
      remember();
    })();
    return new Response(streamOf(gen), { status: response.status, statusText: response.statusText, headers: out });
  }
  const probedControl = reasoningMut.probedControl;
  const onChatFinish = (res: StreamOutcome) => {
    if (res.observedReasoningField) observeRouteReasoning(routeKey, res.observedReasoningField);
    if (probedControl) recordChatProbeOutcome(routeKey, probedControl, res.reasoningChars ?? 0, res.reasoningTokens ?? 0);
  };
  const gen = (async function* () {
    yield* (route.kind === 'anthropic' ? transformAnthropic(response.body!, outcome) : transformChat(response.body!, outcome, onChatFinish));
    remember();
  })();
  return new Response(streamOf(gen), { status: response.status, statusText: response.statusText, headers: out });
}

export function installHostedSearchFetch() {
  if (installed) return; installed = true;
  const original = globalThis.fetch.bind(globalThis);
  globalThis.fetch = (async (input: any, init?: any) => {
    try { return await hostedFetch(original, input, init); }
    catch (error) { if ((error as Error)?.name === 'AbortError') throw error; throw error; }
  }) as typeof fetch;
}
export { SEARCH_MARK, type SearchMode, type RouteModel, type SearchRoute, type HostedSearchHooks,
  setHostedSearchRoutes, resetLearnedSearch, decide, rewriteRequest, planErrorMessage } from './search-routes.js';
export { sourcesFooter, searchStepText, type StreamOutcome, transformResponses, transformChat,
  transformAnthropic } from './search-events.js';
