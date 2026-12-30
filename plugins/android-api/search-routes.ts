import { allowStudioEncrypted } from './studio-wire.js';

/**
 * Model-hosted web search and the Sign-in-with-ChatGPT request rules, applied at the fetch boundary under pi-ai.
 *
 * pi-ai (pinned 1.4.0) owns the wire protocols; it neither adds hosted tools nor understands their output items
 * (web_search_call, url_citation, server_tool_use …), and it cannot tell a ChatGPT plan token from an API key on a
 * route that is not literally `openai`. Rather than fork it, requests to configured model routes are adjusted here and
 * the streamed replies are rewritten into shapes pi-ai already renders:
 *   - a search step becomes one reasoning/thinking block whose text starts with SEARCH_MARK (the app shows it as a
 *     "联网搜索" step; replaying it to the model is suppressed below);
 *   - citations become a Markdown "来源" footer appended to the answer text.
 * Hosted search replaces Hoshino's own `web_search` function tool for that request (no double search). When the provider
 * refuses the hosted tool, the original request — with Hoshino's tool — is sent instead (automatic fallback).
 * These are the same model requests the user already approved; nothing here opens a new destination.
 */
export const SEARCH_MARK = '🌐 ';
export type SearchMode = 'auto' | 'on' | 'off';
export interface RouteModel { mode: SearchMode; method?: string; autoProbe?: boolean }
export interface SearchRoute {
  /** dsh route key (provider id, or `<id>--responses` for a relay routed through Responses). */
  route: string;
  /** Provider id as stored by the app (capability reports go to it). */
  provider: string;
  kind: 'chatgpt' | 'responses' | 'chat' | 'anthropic';
  /** Normalized base: Responses/Chat = `<…>/v1`, Anthropic = root before `/v1`. */
  base: string;
  models: Record<string, RouteModel>;
}
export interface HostedSearchHooks {
  /** A fresh credential after the API answered 401 (ChatGPT plan tokens are refreshed by Android). */
  refreshCredential?: (route: SearchRoute) => Promise<string | undefined>;
  /** Persist what a real request proved about a model's hosted search. */
  report?: (provider: string, model: string, method: string) => void;
  /** Diagnostics without request content or credentials. */
  log?: (message: string) => void;
}

const HOSHINO_TOOL = 'web_search';
export const routes: SearchRoute[] = [];
export const learned = new Map<string, string>();
export let hooks: HostedSearchHooks = {};

export function setHostedSearchRoutes(list: SearchRoute[], next: HostedSearchHooks = hooks) {
  routes.splice(0, routes.length, ...list.map(r => ({ ...r, base: r.base.replace(/\/+$/, '') })));
  routes.sort((a, b) => b.base.length - a.base.length);
  hooks = next;
}
export function resetLearnedSearch() { learned.clear(); }

/** The method a request should use, or undefined for none. `probe` marks an inline first-use detection. */
export function decide(route: SearchRoute, model: string): { method?: string; probe?: boolean } {
  const cfg = route.models[model] ?? { mode: 'auto' as SearchMode };
  if (cfg.mode === 'off') return {};
  const known = learned.get(route.provider + '\u0000' + model) ?? cfg.method ?? '';
  if (route.kind === 'chatgpt' || route.kind === 'responses') {
    if (known === 'none' && cfg.mode !== 'on') return {};
    if (cfg.autoProbe === false && !known.startsWith('responses:') && cfg.mode !== 'on') return {};
    return { method: known.startsWith('responses:') ? known : 'responses:web_search' };
  }
  if (route.kind === 'anthropic') {
    if (known === 'anthropic:web_search' || cfg.mode === 'on') return { method: 'anthropic:web_search' };
    return {};
  }
  if (known.startsWith('chat:')) return { method: known };
  if (known === 'none' || known.startsWith('responses:')) return cfg.mode === 'on' ? { method: 'chat:web_search_options' } : {};
  // Unknown on a Chat Completions route: try web_search_options inside this already-approved request, keeping Hoshino's
  // own search tool available, and learn from the reply.
  return { method: 'chat:web_search_options', probe: cfg.mode !== 'on' };
}

function isHoshinoSearchTool(tool: any): boolean {
  return tool?.name === HOSHINO_TOOL && (tool.type === 'function' || tool.type === undefined || tool.type === 'custom')
    || tool?.type === 'function' && tool.function?.name === HOSHINO_TOOL;
}
function withoutSearchReplay(input: any[]): any[] {
  return input.filter(item => !(item?.type === 'reasoning' && (item.hoshino_web_search || typeof item.id === 'string' && /^ws_/.test(item.id) && !item.encrypted_content)));
}

/** Request rewrite. Returns the body to send and whether hosted search was added. */
export function rewriteRequest(route: SearchRoute, body: any, method: string | undefined, probe = false): { body: any; hosted: boolean } {
  const next = structuredClone(body);
  if ((route.kind === 'responses' || route.kind === 'chat' || route.kind === 'chatgpt') &&
      /^(?:gpt-[56]|o[1-9])(?:[.-]|$)/i.test(String(next.model ?? '').split('/').at(-1) ?? '')) {
    for (const field of ['temperature', 'top_p', 'logprobs', 'top_logprobs']) delete next[field];
  }
  if (route.kind === 'chatgpt') {
    // Sign in with ChatGPT accepts only the core Responses fields (Mika's ResponsesModel): no sampling or output caps.
    for (const k of ['temperature', 'top_p', 'max_output_tokens', 'prompt_cache_retention', 'prompt_cache_options', 'service_tier', 'truncation', 'user', 'metadata']) delete next[k];
    next.store = false;
  }
  if (route.kind === 'chatgpt' || route.kind === 'responses') {
    if (Array.isArray(next.input)) next.input = withoutSearchReplay(next.input);
    if(!allowStudioEncrypted()){
      if(Array.isArray(next.include))next.include=next.include.filter((item:unknown)=>item!=='reasoning.encrypted_content');
      if(Array.isArray(next.input))next.input=next.input.map((item:any)=>{
        if(item?.type!=='reasoning'||!Object.hasOwn(item,'encrypted_content'))return item;
        const {encrypted_content:_removed,...rest}=item;return rest;
      });
    } else if (next.reasoning && next.reasoning.effort && next.reasoning.effort !== 'none') {
      next.include = [...new Set([...(Array.isArray(next.include) ? next.include : []), 'reasoning.encrypted_content'])];
    }
  }
  if (route.kind === 'anthropic' && Array.isArray(next.messages)) {
    for (const m of next.messages) if (m?.role === 'assistant' && Array.isArray(m.content))
      m.content = m.content.filter((b: any) => !((b?.type === 'text' || b?.type === 'thinking') && String(b.text ?? b.thinking ?? '').startsWith(SEARCH_MARK)));
  }
  if (!method) return { body: next, hosted: false };
  const tools: any[] = Array.isArray(next.tools) ? next.tools : [];
  const keepOwn = probe;
  const own = keepOwn ? tools : tools.filter(t => !isHoshinoSearchTool(t));
  if (method.startsWith('responses:')) {
    next.tools = [...own, { type: method.slice('responses:'.length) }];
    next.include = [...new Set([...(Array.isArray(next.include) ? next.include : []), 'web_search_call.action.sources'])];
  } else if (method === 'anthropic:web_search') {
    next.tools = [...own, { type: 'web_search_20250305', name: HOSHINO_TOOL, max_uses: 5 }];
  } else if (method === 'chat:web_search_options') {
    next.web_search_options = {}; next.tools = own;
  } else if (method === 'chat:plugins-web') {
    next.plugins = [...(Array.isArray(next.plugins) ? next.plugins : []), { id: 'web' }]; next.tools = own;
  } else if (method.startsWith('chat:variant:')) {
    next.model = method.slice('chat:variant:'.length); next.tools = own;
  }
  if (Array.isArray(next.tools) && next.tools.length === 0) delete next.tools;
  if (next.tools === undefined && next.tool_choice !== undefined && next.tool_choice !== 'none' && next.tool_choice !== 'auto') delete next.tool_choice;
  return { body: next, hosted: true };
}

// ---------- people-facing errors for the ChatGPT plan route ----------

const PLAN_ERRORS: Record<string, string> = {
  subscription_sharing_user_not_eligible: '这个 ChatGPT 账号不能在 Hoshino 里使用套餐额度：需要 ChatGPT Plus 或 Pro（免费版和 Go 不支持）。可以改用其他服务商的 API Key。',
  subscription_sharing_usage_limit_exceeded: 'ChatGPT 套餐额度已用完（与其他使用套餐的 App 共用），请稍后再试。用量：https://chatgpt.com/settings/usage',
  subscription_sharing_workplace_individual_usage_limit_exceeded: '已达到 ChatGPT 工作区为你设置的用量上限，请联系工作区管理员提高限额。',
  subscription_sharing_usage_unavailable: 'ChatGPT 套餐额度暂时不可用，请稍后再试。',
  subscription_sharing_user_unavailable: 'ChatGPT 账号暂时不可用，请稍后再试。',
  subscription_sharing_route_not_supported: 'ChatGPT 套餐不支持这个接口。',
  subscription_sharing_invalid_user: 'ChatGPT 登录已失效，请到设置 → 模型 → ChatGPT 重新登录。',
  chatpass_v2_scope_not_authorized: '没有允许 Hoshino 使用 ChatGPT 套餐，请重新登录并允许使用套餐额度（需要 Plus 或 Pro）。',
  chatpass_v2_invalid_authorization_context: 'ChatGPT 登录已失效，请到设置 → 模型 → ChatGPT 重新登录。',
  rate_limit_exceeded: 'ChatGPT 套餐额度已用完或请求太频繁（与其他使用套餐的 App 共用），请稍后再试。用量：https://chatgpt.com/settings/usage',
};

export function planErrorMessage(status: number, text: string): string | undefined {
  let code = '', message = '', param = '';
  try { const root = JSON.parse(text); const e = root?.error ?? root; code = String(e?.code ?? e?.type ?? ''); message = String(e?.message ?? root?.detail ?? ''); param = String(e?.param ?? ''); } catch { /* not JSON */ }
  if (PLAN_ERRORS[code]) return PLAN_ERRORS[code];
  if (code === 'subscription_sharing_unsupported_capability') return `ChatGPT 套餐不支持请求里的 ${param || '某项内容'}。`;
  if (status === 403) return PLAN_ERRORS.subscription_sharing_user_not_eligible + (message ? `（${message.slice(0, 120)}）` : '');
  if (status === 429) return PLAN_ERRORS.subscription_sharing_usage_limit_exceeded;
  if (status === 401) return PLAN_ERRORS.subscription_sharing_invalid_user;
  return undefined;
}

export function errorMentions(text: string, ...words: string[]) { const t = text.toLowerCase(); return words.some(w => t.includes(w)); }
