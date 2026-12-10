import type { Provider } from '../../node-host/src/platform.js';
import { defaultReasoning, modelFamily, modelProfile } from './model-profile.js';
import { providerBaseURL } from './provider-config.js';
import type { SearchMode, SearchRoute } from './hosted-search.js';

/** Suffix of the extra Responses route for an OpenAI-compatible provider whose models search through Responses. */
export const RESPONSES_ROUTE_SUFFIX = '--responses';
type ModelMeta = NonNullable<NonNullable<Provider['metadata']>['models']>[number];
const LEVELS = ['minimal', 'low', 'medium', 'high', 'xhigh', 'max'] as const;

/** Reasoning levels a model offers, as pi-ai efforts (key = selectable level, value = wire spelling). */
export function reasoningEfforts(p: Provider, model: ModelMeta | undefined, responses: boolean, id = model?.id ?? ''): Record<string, string | null> | undefined {
  const reasoning = model?.reasoning ?? (Boolean(model?.reasoningLevels?.length) || defaultReasoning(p, id));
  if (!reasoning) return undefined;
  const levels = model?.reasoningLevels?.map(l => l.toLowerCase());
  if (levels?.length) {
    const efforts: Record<string, string | null> = { off: levels.includes('none') ? 'none' : levels.includes('minimal') ? 'minimal' : null };
    for (const level of LEVELS) if (levels.includes(level)) efforts[level] = level;
    return efforts;
  }
  // Do not alias xhigh to high. A gateway may still reject an unadvertised level;
  // surface that rejection rather than silently resending with a weaker effort.
  const base = { off: null, low: 'low', medium: 'medium', high: 'high',
    ...(model?.defaultEffort?.toLowerCase() === 'max' || /^gpt-6(?:[-.]|$)/i.test(id.split('/').at(-1)!) ? { max: 'max' } : {}) };
  const nativeHigh = modelFamily(p.baseURL, id) === 'openai' && /^(?:gpt-6|gpt-5\.[1245])(?:[-.]|$)/i.test(id.split('/').at(-1)!);
  return (responses || p.type === 'openai-compatible') && nativeHigh ? { ...base, xhigh: 'xhigh' } : base;
}

function modelEntry(p: Provider, id: string, responses: boolean) {
  const model = p.metadata?.models?.find(m => m.id === id);
  const efforts = reasoningEfforts(p, model, responses, id);
  const family = modelFamily(p.baseURL, id);
  const completionCompat = p.type === 'openai-compatible' && !responses;
  const profile = modelProfile(p, id, p.type === 'openai-codex' ? 'chatgpt' : responses ? 'responses' :
    p.type === 'gemini-native' ? 'gemini-native' : p.type === 'anthropic' ? 'anthropic' : 'chat');
  // Model name is evidence of family, not all features of the relay. Only turn on
  // specialized wire fields for recognized reasoning models or explicit user metadata.
  const thoughtFormat = completionCompat && efforts
    ? family === 'deepseek' ? 'deepseek' : family === 'glm' ? 'zai' : family === 'qwen' ? 'qwen' : undefined
    : undefined;
  return {
    id, input: profile.vision ? ['text', 'image'] : ['text'],
    ...(efforts ? { reasoningEfforts: efforts } : {}),
    ...(p.type === 'anthropic' && (model?.defaultEffort?.toLowerCase() === 'max' || /^deepseek(?:[-_.]|$)/i.test(id)) ? { compat: { forceAdaptiveThinking: true } } :
      thoughtFormat ? { compat: { thinkingFormat: thoughtFormat, ...(thoughtFormat === 'deepseek' ? { supportsReasoningEffort: true } : {}), maxTokensField: 'max_tokens' } } :
      completionCompat && family === 'openai' && efforts ? { compat: { supportsReasoningEffort: true, maxTokensField: 'max_completion_tokens' } } :
      completionCompat && model?.reasoning === true && efforts && (family === 'generic' || family === 'local') ? { compat: { supportsReasoningEffort: true } } :
      responses && p.type === 'openai-codex' ? { compat: { supportsMaxOutputTokens: false } } : {}),
    contextWindow: model?.contextLength && model.contextLength > 0 ? model.contextLength : 128000,
    maxTokens: profile.maxOutput,

  };
}

function searchMode(model: ModelMeta | undefined): SearchMode {
  const m = model?.webSearchMode; return m === 'on' || m === 'off' ? m : 'auto';
}

/**
 * pi-ai routes for the app's providers, plus the hosted-search view of them.
 * - `anthropic` → anthropic-messages; `openai-compatible` → openai-completions (unchanged).
 * - `openai-codex` (Sign in with ChatGPT) → pi-ai's standard openai-responses at the stored base (api.openai.com/v1);
 *   the plan token is resolved per request through the Android credential seam.
 * - an OpenAI-compatible model whose detected hosted search is Responses-based (and not switched off) is additionally
 *   served by `<id>--responses` speaking openai-responses; the app selects that route for it.
 */
export function buildProviderRoutes(providers: Provider[]): { map: Record<string, object>; search: SearchRoute[] } {
  const map: Record<string, object> = {};
  const search: SearchRoute[] = [];
  for (const p of providers) {
    if (!/^[a-z][a-z0-9-]*$/.test(p.id) || !p.models.length) throw new Error('Invalid provider configuration');
    const chatgpt = p.type === 'openai-codex';
    const responseRoute = chatgpt || p.type === 'openai-responses';
    const gemini = p.type === 'gemini-native';
    if (gemini && p.id !== 'google') throw new Error('Native Gemini uses the installed google catalog route');
    if (gemini && p.models.some(id => !/^[A-Za-z0-9][A-Za-z0-9._-]{0,511}$/.test(id))) {
      throw new Error('Invalid Gemini model ID; use an unprefixed model ID');
    }
    const base = chatgpt ? p.baseURL.replace(/\/+$/, '') : providerBaseURL(p.type, p.baseURL);
    const common = { apiKeyEnv: p.apiKey, headers: p.headers ?? {}, displayName: p.metadata?.name ?? p.id, retryPolicy: { mode: 'normal', maxRetries: 0 } };
    map[p.id] = {
      ...common,
      // The installed google catalog owns the native API. Pinned DSH does not permit declaring it explicitly.
      ...(gemini ? {} : { api: responseRoute ? 'openai-responses' : p.type === 'anthropic' ? 'anthropic-messages' : 'openai-completions' }),
      baseURL: base,
      models: p.models.map(id => modelEntry(p, id, responseRoute)),
      // Only session/selectModel's explicit effort may enable thinking.
      ...(p.type === 'anthropic' ? { thinkingBudgets: { low: 1024, medium: 2048, high: 3072 } } : {}),
    };
    if (gemini) continue; // The OpenAI/Anthropic hosted-search wrapper does not speak native Gemini.
    const models = Object.fromEntries(p.models.map(id => { const m = p.metadata?.models?.find(x => x.id === id); return [id, { mode: searchMode(m), method: m?.webSearchMethod || undefined, ...(p.type === "openai-responses" ? { autoProbe: false } : {}) }]; }));
    search.push({ route: p.id, provider: p.id, kind: chatgpt ? 'chatgpt' : responseRoute ? 'responses' : p.type === 'anthropic' ? 'anthropic' : 'chat', base, models });
    if (p.type === 'openai-compatible') {
      const viaResponses = p.models.filter(id => { const m = p.metadata?.models?.find(x => x.id === id); return searchMode(m) !== 'off' && (m?.webSearchMethod ?? '').startsWith('responses:'); });
      if (viaResponses.length) {
        const route = p.id + RESPONSES_ROUTE_SUFFIX;
        map[route] = { ...common, displayName: `${common.displayName} (Responses)`, api: 'openai-responses', baseURL: base, models: viaResponses.map(id => modelEntry(p, id, true)) };
        search.push({ route, provider: p.id, kind: 'responses', base, models: Object.fromEntries(viaResponses.map(id => [id, models[id]!])) });
      }
    }
  }
  return { map, search };
}

/**
 * The providers that build into routes on their own; each one that does not is reported and left out instead of
 * rejecting the whole list (m3.5-beta.3). Duplicated ids keep the first entry.
 */
export function usableProviders(providers: Provider[], skipped: (id: string, reason: string) => void = () => {}): Provider[] {
  const seen = new Set<string>();
  return (Array.isArray(providers) ? providers : []).filter(p => {
    const id = String((p as { id?: unknown })?.id ?? '?').slice(0, 64);
    if (seen.has(id)) { skipped(id, 'duplicate id'); return false; }
    try { buildProviderRoutes([p]); seen.add(id); return true; }
    catch (error) { skipped(id, error instanceof Error ? error.message.slice(0, 200) : 'invalid'); return false; }
  });
}
