import { AsyncLocalStorage } from 'node:async_hooks';
import { createHash } from 'node:crypto';

const limits = new Map<string, { cap: number; expires: number }>();
const lifetime = 6 * 60 * 60 * 1000;

type WireScope = { provider: string; model: string; sessionId?: string };
const scopeStorage = new AsyncLocalStorage<WireScope | undefined>();
export const currentWireScope = () => scopeStorage.getStore();
export const scopedWireCapacity = <T>(scope: WireScope | undefined, fn: () => T): T => scopeStorage.run(scope, fn);
export type WireCapacity = { provider: string; model: string; protocol: string; field: string; maxOutput: number | null; learned: boolean; effort: string | number | null; at: string };
let recent: WireCapacity | undefined;
export const lastWireCapacity = () => recent;

const readInt = (value: unknown) => typeof value === 'number' && Number.isSafeInteger(value) && value > 0 ? value : undefined;

/** Only a structured 400 naming an output parameter and giving an unambiguous numeric maximum qualifies. */
export function explicitOutputLimit(status: number, response: unknown, field: string, requested: number): number | undefined {
  if (status !== 400 || !response || typeof response !== 'object') return;
  const error = (response as { error?: any }).error;
  if (!error || typeof error.message !== 'string' || error.message.length > 2048) return;
  const message = error.message;
  if (/context|input|prompt|quota|bill|credit|balance/i.test(message)) return;
  const aliases = ['max_tokens', 'max_output_tokens', 'max_completion_tokens', 'maxOutputTokens'];
  const named = error.param ?? error.parameter;
  if (named != null ? named !== field : !new RegExp('\\b' + field + '\\b', 'i').test(message)) return;
  if (aliases.some(a => a !== field && new RegExp('\\b' + a + '\\b', 'i').test(message))) return;
  const maxima = [...message.matchAll(/(?:maximum(?:\s+(?:value|allowed|supported))?\s*(?:is|of|:|=)?\s*|at most\s+|less than or equal to\s+|must (?:be|not exceed)\s*(?:≤|<=)?\s*)([1-9]\d{0,6})(?![\d,]|\.\d)/gi)]
    .map(match => Number(match[1]));
  const unique = [...new Set(maxima)];
  if (unique.length !== 1) return;
  const cap = unique[0]!;
  return cap >= (field === 'max_output_tokens' ? 16 : 1) && cap < requested ? cap : undefined;
}

async function limitBody(response: Response): Promise<unknown> {
  if (!response.body || Number(response.headers.get('content-length')) > 4096) return;
  const reader = response.clone().body!.getReader();
  const text = new TextDecoder();
  let json = '', count = 0;
  try {
    for (;;) {
      const part = await reader.read();
      if (part.done) return JSON.parse(json + text.decode());
      count += part.value.length;
      if (count > 4096) return;
      json += text.decode(part.value, {stream:true});
    }
  } catch { return; }
  finally { void reader.cancel().catch(() => undefined); }
}

export function resolveWireFields(protocol: string, body: any) {
  const typed = protocol === 'gemini-native' ? body?.generationConfig : body;
  const field = protocol === 'gemini-native' ? 'maxOutputTokens' : protocol === 'responses' || protocol === 'chatgpt'
    ? 'max_output_tokens' : Object.hasOwn(typed ?? {}, 'max_completion_tokens') ? 'max_completion_tokens' : 'max_tokens';
  return { typed, field, requested: readInt(typed?.[field]) };
}

export async function sendWithOutputCapacity(
  protocol: string, endpoint: string, headers: Headers, body: any, signal: AbortSignal | undefined,
  send: (body: any) => Promise<Response>, retryLimit = true,
): Promise<Response> {
  const { field, requested } = resolveWireFields(protocol, body);
  const host = new URL(endpoint);
  // Scope observed limits to exact API and account within this running kernel.
  // This digest never leaves memory and is not included in diagnostics.
  const scope = createHash('sha256').update(JSON.stringify([host.origin,host.pathname,body?.model,Array.from(headers).sort()])).digest('hex');
  const entry = limits.get(scope);
  const known = entry && entry.expires > Date.now() ? entry.cap : undefined;
  const attempt = (cap: number | undefined, learned: boolean) => {
    const result = cap === undefined || cap === requested ? body : protocol === 'gemini-native'
      ? { ...body, generationConfig: { ...body.generationConfig, [field]: cap } }
      : { ...body, [field]: cap };
    const effort = result.reasoning?.effort ?? result.reasoning_effort ?? result.thinking?.budget_tokens ??
      result.generationConfig?.thinkingConfig?.thinkingBudget ?? result.generationConfig?.thinkingConfig?.thinkingLevel ??
      (result.thinking?.type === 'enabled' || result.enable_thinking === true ? 'enabled' : undefined);
    const turn = scopeStorage.getStore();
    if (turn) recent = { ...turn, protocol, field, maxOutput: cap ?? null, learned, effort: (typeof effort === 'number' && Number.isFinite(effort)) ||
      (typeof effort === 'string' && /^(?:off|none|minimal|low|medium|high|xhigh|max|enabled)$/i.test(effort)) ? effort : null, at: new Date().toISOString() };
    return send(result);
  };
  const maximum = requested === undefined ? undefined : Math.min(requested, known ?? requested);
  const response = await attempt(maximum, maximum !== requested);
  if (!retryLimit || !maximum || protocol === 'chatgpt' || response.status !== 400 || signal?.aborted) return response;
  const cap = explicitOutputLimit(response.status, await limitBody(response), field, maximum);
  if (!cap || signal?.aborted) return response;
  void response.body?.cancel().catch(() => undefined);
  const corrected = await attempt(cap, true);
  // Remember only limits proven by a successful request, and never double-retry.
  if (corrected.ok) {
    limits.delete(scope);
    limits.set(scope, { cap, expires: Date.now() + lifetime });
    if (limits.size > 128) limits.delete(limits.keys().next().value!);
  }
  return corrected;
}
