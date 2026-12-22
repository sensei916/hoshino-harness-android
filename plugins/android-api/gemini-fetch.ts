import { sendWithOutputCapacity } from './wire-capacity.js';
import {
  adaptGeminiThinking,
  alignGeminiImplicitCachePrefix,
  getModelFastConfig,
  getRouteCapability,
  gradeGeminiMediaResolution,
  isGeminiMediaResolutionRejection,
  isGeminiThinkingRejection,
  markRouteFeatureDisabled,
  markRouteFieldRejected,
  modelFastStats,
  observeRouteReasoning,
} from './model-fast.js';

let installed = false;

const GEMINI_ENDPOINT_RE = /\/models\/([a-z0-9._-]+):(streamGenerateContent|generateContent)(?:[?#]|$)/i;

function observeGeminiChunk(routeKey: string, chunk: any): boolean {
  if (!chunk || typeof chunk !== 'object') return false;
  if (Number(chunk?.usageMetadata?.thoughtsTokenCount) > 0) {
    observeRouteReasoning(routeKey, 'thought');
    return true;
  }
  const parts = chunk?.candidates?.[0]?.content?.parts;
  if (Array.isArray(parts) && parts.some((p: any) => p?.thought === true)) {
    observeRouteReasoning(routeKey, 'thought');
    return true;
  }
  return false;
}

function attachGeminiReasoningObserver(response: Response, routeKey: string): Response {
  if (!response.ok || !response.body) return response;
  const contentType = response.headers.get('content-type') ?? '';
  const isJson = /json/i.test(contentType) && !/event-stream/i.test(contentType);
  const decoder = new TextDecoder();
  let buffer = '';
  let observed = false;
  let seenBytes = 0;

  const inspectLine = (line: string) => {
    if (observed) return;
    const trimmed = line.trim();
    if (!trimmed) return;
    const payload = trimmed.startsWith('data:') ? trimmed.slice(5).trim() : trimmed;
    if (!payload || payload === '[DONE]') return;
    try {
      if (observeGeminiChunk(routeKey, JSON.parse(payload))) observed = true;
    } catch { /* ignore partial/non-JSON frame */ }
  };

  const wrapped = response.body.pipeThrough(new TransformStream<Uint8Array, Uint8Array>({
    transform(chunk, controller) {
      if (!observed && seenBytes < 512 * 1024) {
        seenBytes += chunk.byteLength;
        const decoded = decoder.decode(chunk, { stream: true });
        if (isJson) {
          buffer += decoded;
        } else {
          buffer += decoded;
          for (let nl = buffer.indexOf('\n'); nl >= 0; nl = buffer.indexOf('\n')) {
            inspectLine(buffer.slice(0, nl));
            buffer = buffer.slice(nl + 1);
          }
        }
      }
      controller.enqueue(chunk);
    },
    flush() {
      if (observed || seenBytes >= 512 * 1024) return;
      const tail = buffer + decoder.decode();
      if (!tail.trim()) return;
      if (isJson) {
        try { observeGeminiChunk(routeKey, JSON.parse(tail)); } catch { /* ignore */ }
      } else {
        for (const line of tail.split('\n')) inspectLine(line);
      }
    },
  }));
  const headers = new Headers(response.headers);
  headers.delete('content-encoding');
  headers.delete('content-length');
  return new Response(wrapped, { status: response.status, statusText: response.statusText, headers });
}

/**
 * Gemini Native fetch boundary (redirect credential guard + 288 all-model fast layer + output capacity learning).
 * Works on official Google Generative AI endpoints AND arbitrary custom Gemini relays / model aliases.
 * Exported for unit tests; wired into `globalThis.fetch` via `installGeminiRedirectGuard()`.
 */
export async function geminiFetch(original: typeof fetch, input: any, init?: any): Promise<Response> {
  const headers = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
  // Return the unfollowed 3xx. A thrown Fetch error is treated as transient by DSH and resubmits.
  if (!headers.has('x-goog-api-key')) return original(input, init);
  const safeInit = { ...init, redirect: 'manual' as const };
  const endpoint = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
  const endpointMatch = typeof init?.body === 'string' && String(init.method).toUpperCase() === 'POST'
    ? GEMINI_ENDPOINT_RE.exec(endpoint)
    : null;
  if (!endpointMatch) return original(input, safeInit);

  let body: any;
  try { body = JSON.parse(init.body); } catch { return original(input, safeInit); }

  const modelId = endpointMatch[1]!;
  let routeKey: string;
  try {
    const u = new URL(endpoint);
    const normalizedPath = u.pathname.replace(/:(?:streamGenerateContent|generateContent)$/i, '');
    routeKey = `${u.origin}${normalizedPath}\u0000${modelId}`;
  } catch {
    routeKey = `${endpoint}\u0000${modelId}`;
  }

  const fastCfg = getModelFastConfig();
  alignGeminiImplicitCachePrefix(body, fastCfg);
  let thinkingMut = adaptGeminiThinking(routeKey, body, modelId, fastCfg);
  let mediaLowAdded = gradeGeminiMediaResolution(routeKey, body, fastCfg);

  const send = (payload: any, retryLimit = true) => {
    headers.delete('content-length');
    return sendWithOutputCapacity('gemini-native', endpoint, headers, payload, init.signal ?? undefined,
      value => original(input, { ...safeInit, headers, body: JSON.stringify(value) }), retryLimit);
  };

  let response = await send(body, true);

  for (let guard = 0; guard < 3 && !response.ok; guard++) {
    const status = response.status;
    if (status !== 400 && status !== 422) break;
    const text = await response.clone().text().catch(() => '');

    if (mediaLowAdded && isGeminiMediaResolutionRejection(status, text)) {
      markRouteFeatureDisabled(routeKey, 'noMediaResolution');
      modelFastStats.geminiFallbacks++;
      if (body.generationConfig && typeof body.generationConfig === 'object') {
        delete body.generationConfig.mediaResolution;
      }
      mediaLowAdded = false;
      await response.body?.cancel().catch(() => undefined);
      response = await send(body, false);
      continue;
    }

    if (thinkingMut.changed && isGeminiThinkingRejection(status, text)) {
      modelFastStats.geminiFallbacks++;
      if (!thinkingMut.probed && thinkingMut.appliedBudget && thinkingMut.appliedBudget < 512) {
        // E.g. flash-lite aliased under a non-lite name rejects budgets in 1..511; step up to universal floor 512.
        const cap = getRouteCapability(routeKey);
        if (cap) cap.minGeminiBudget = 512;
        else {
          observeRouteReasoning(routeKey, 'thought');
          const created = getRouteCapability(routeKey);
          if (created) created.minGeminiBudget = 512;
        }
        if (body.generationConfig?.thinkingConfig && typeof body.generationConfig.thinkingConfig === 'object') {
          body.generationConfig.thinkingConfig = { ...body.generationConfig.thinkingConfig, thinkingBudget: 512 };
          thinkingMut = { ...thinkingMut, appliedBudget: 512 };
          await response.body?.cancel().catch(() => undefined);
          response = await send(body, false);
          continue;
        }
      }
      if (thinkingMut.probed) markRouteFieldRejected(routeKey, 'thinkingConfig');
      else markRouteFeatureDisabled(routeKey, 'noReasoningDowngrade');
      if (body.generationConfig && typeof body.generationConfig === 'object') {
        if (thinkingMut.hadThinkingConfig) body.generationConfig.thinkingConfig = structuredClone(thinkingMut.originalThinkingConfig);
        else delete body.generationConfig.thinkingConfig;
      }
      thinkingMut = { ...thinkingMut, changed: false };
      await response.body?.cancel().catch(() => undefined);
      response = await send(body, false);
      continue;
    }
    break;
  }

  return attachGeminiReasoningObserver(response, routeKey);
}

/** Fetch only strips standard auth headers on cross-origin redirects, not x-goog-api-key. */
export function installGeminiRedirectGuard() {
  if (installed) return;
  installed = true;
  const next = globalThis.fetch.bind(globalThis);
  globalThis.fetch = ((input: any, init?: any) => geminiFetch(next, input, init)) as typeof fetch;
}
