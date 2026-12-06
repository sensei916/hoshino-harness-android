// M3.5 · Layer 2 (ModelProfile dialect): native reasoning blocks survive the round trip, byte for byte.
//
// Several providers attach an opaque reasoning artefact to a reply that MUST come back unchanged on the next request,
// or the provider rejects the turn / silently loses its chain of thought:
//   - Gemini (OpenAI-compatible endpoint): `extra_content.google.thought_signature` on tool calls;
//     Gemini native (`:generateContent` / `:streamGenerateContent`): `thoughtSignature` on `parts`.
//   - Claude Messages: `thinking` blocks carry `signature`, `redacted_thinking` carries `data`.
//   - OpenAI Responses: `reasoning` items carry `encrypted_content`.
//   - DeepSeek / Qwen (DashScope): `reasoning_content` on the assistant message.
//   - GLM (Z.ai / BigModel): `reasoning_content` as well.
//   - Ollama: `reasoning` (OpenAI-compatible /v1) or `thinking` (native /api/chat).
// The wire implementation is dsh's pi-ai route, which we do not fork. This module sits as a fetch wrapper: it records
// those artefacts from responses (streamed or not) keyed by tool-call id or by assistant text, and puts the exact
// original value back into later requests that dropped it. It never invents a signature and never rewrites one that
// is already present. Nothing about the content is logged.
//
// Claude also gets `cache_control` on the last system block when none is set, so the stable prefix is cacheable.

export type ReplayFamily = 'gemini' | 'gemini-native' | 'anthropic' | 'responses' | 'deepseek' | 'qwen' | 'glm' | 'ollama' | 'chat';

export interface ReplayStats { captured: number; restored: number; cacheControlAdded: number; byFamily: Record<string, { captured: number; restored: number }> }
export const replayStats: ReplayStats = { captured: 0, restored: 0, cacheControlAdded: 0, byFamily: {} };
let enabled = true;
export function setReasoningReplayEnabled(on: boolean) { enabled = on; }
export function reasoningReplayEnabled() { return enabled; }

const LIMIT = 512;
/** Insertion-ordered bounded store: key → original artefact (JSON value, kept verbatim). */
class Store {
  private map = new Map<string, unknown>();
  get size() { return this.map.size; }
  set(key: string, value: unknown) { this.map.delete(key); this.map.set(key, value); if (this.map.size > LIMIT) this.map.delete(this.map.keys().next().value as string); }
  get(key: string) { return this.map.get(key); }
  clear() { this.map.clear(); }
}
const store = new Store();
export function replayStoreSize() { return store.size; }
export function resetReasoningReplay() { store.clear(); replayStats.captured = 0; replayStats.restored = 0; replayStats.cacheControlAdded = 0; replayStats.byFamily = {}; }

const bump = (family: ReplayFamily, kind: 'captured' | 'restored') => {
  replayStats[kind]++;
  (replayStats.byFamily[family] ??= { captured: 0, restored: 0 })[kind]++;
};
const textKey = (family: string, text: string) => family + ':text:' + text.trim().slice(0, 400);
const toolKey = (family: string, id: string) => family + ':tool:' + id;

/** Which reasoning dialect a request URL + body speaks. */
export function replayFamily(url: string, body: any): ReplayFamily | null {
  let u: URL; try { u = new URL(url); } catch { return null; }
  const path = u.pathname; const host = u.hostname.toLowerCase();
  if (/:(?:streamGenerateContent|generateContent)$/.test(path)) return 'gemini-native';
  if (/\/messages$/.test(path)) return 'anthropic';
  if (/\/responses$/.test(path)) return 'responses';
  if (/\/api\/chat$/.test(path)) return 'ollama';
  if (!/\/chat\/completions$/.test(path)) return null;
  const model = String(body?.model ?? '').split('/').at(-1)!.toLowerCase();
  if (/generativelanguage\.googleapis\.com/.test(host) || model.startsWith('gemini')) return 'gemini';
  if (/(?:^|\.)(?:localhost|127\.0\.0\.1)$/.test(host) || u.port === '11434') return 'ollama';
  if (model.startsWith('deepseek')) return 'deepseek';
  if (/^(qwen|qwq)/.test(model)) return 'qwen';
  if (model.startsWith('glm')) return 'glm';
  return 'chat';
}

// ------------------------------------------------------------------------------------------------ capture (responses)
/** Accumulates one reply (stream events or a whole JSON body) and records its artefacts when done. */
export class ReplyRecorder {
  private text = '';
  private reasoning = '';
  private reasoningField: 'reasoning_content' | 'reasoning' | 'thinking' = 'reasoning_content';
  private tools = new Map<number, { id?: string; extra?: unknown }>();
  private toolIds: string[] = [];
  private thinkingBlocks = new Map<number, any>();
  private buffer = '';
  constructor(private readonly family: ReplayFamily) {}

  pushSse(chunk: string) {
    this.buffer += chunk;
    for (let i = this.buffer.indexOf('\n'); i >= 0; i = this.buffer.indexOf('\n')) {
      const line = this.buffer.slice(0, i).trim(); this.buffer = this.buffer.slice(i + 1);
      if (!line.startsWith('data:')) { if (this.family === 'ollama' && line.startsWith('{')) this.event(line); continue; }
      const data = line.slice(5).trim();
      if (data && data !== '[DONE]') this.event(data);
    }
  }
  /** Ollama native streams NDJSON without `data:`. */
  flush() { const rest = this.buffer.trim(); this.buffer = ''; if (rest) this.event(rest.startsWith('data:') ? rest.slice(5).trim() : rest); }

  private event(data: string) { let e: any; try { e = JSON.parse(data); } catch { return; } this.absorb(e); }

  /** Absorb one stream event, or a complete non-streamed reply body. */
  absorb(e: any) {
    if (!e || typeof e !== 'object') return;
    switch (this.family) {
      case 'anthropic': return this.anthropic(e);
      case 'responses': return this.responses(e);
      case 'gemini-native': return this.geminiNative(e);
      default: return this.chat(e);
    }
  }

  private chat(e: any) {
    const choices = Array.isArray(e.choices) ? e.choices : e.message ? [{ message: e.message }] : [];
    for (const c of choices) {
      const d = c?.delta ?? c?.message ?? {};
      if (typeof d.content === 'string') this.text += d.content;
      for (const field of ['reasoning_content', 'reasoning', 'thinking'] as const) {
        if (typeof d[field] === 'string' && d[field]) { this.reasoning += d[field]; this.reasoningField = field; }
      }
      const calls = Array.isArray(d.tool_calls) ? d.tool_calls : [];
      calls.forEach((t: any, n: number) => {
        const index = typeof t?.index === 'number' ? t.index : n;
        const slot = this.tools.get(index) ?? {};
        if (typeof t?.id === 'string' && t.id) slot.id = t.id;
        if (t?.extra_content !== undefined) slot.extra = t.extra_content;
        this.tools.set(index, slot);
      });
    }
  }

  private anthropic(e: any) {
    if (e.type === 'content_block_start' && e.content_block) {
      const b = e.content_block;
      if (b.type === 'thinking' || b.type === 'redacted_thinking') this.thinkingBlocks.set(e.index, { ...b });
      if (b.type === 'tool_use' && b.id) this.toolIds.push(b.id);
    } else if (e.type === 'content_block_delta' && e.delta) {
      const block = this.thinkingBlocks.get(e.index);
      if (block && e.delta.type === 'thinking_delta') block.thinking = (block.thinking ?? '') + e.delta.thinking;
      if (block && e.delta.type === 'signature_delta') block.signature = (block.signature ?? '') + e.delta.signature;
      if (e.delta.type === 'text_delta') this.text += e.delta.text ?? '';
    } else if (e.type === 'message' && Array.isArray(e.content)) {
      e.content.forEach((b: any, i: number) => {
        if (b?.type === 'thinking' || b?.type === 'redacted_thinking') this.thinkingBlocks.set(i, { ...b });
        if (b?.type === 'tool_use' && b.id) this.toolIds.push(b.id);
        if (b?.type === 'text') this.text += b.text ?? '';
      });
    }
  }

  private responsesItems: any[] = [];
  private responses(e: any) {
    if (e.type === 'response.output_item.done' && e.item) this.responsesItems.push(e.item);
    if (e.object === 'response' && Array.isArray(e.output)) this.responsesItems.push(...e.output);
    if ((e.type === 'response.completed') && Array.isArray(e.response?.output) && !this.responsesItems.length) this.responsesItems.push(...e.response.output);
  }

  private geminiNative(e: any) {
    const parts = e?.candidates?.[0]?.content?.parts;
    if (!Array.isArray(parts)) return;
    for (const p of parts) {
      if (typeof p?.text === 'string' && !p.thought) this.text += p.text;
      if (p?.thoughtSignature) {
        const key = p.functionCall?.name ? 'fc:' + p.functionCall.name + ':' + JSON.stringify(p.functionCall.args ?? {}) : 'text:' + this.text.trim().slice(0, 400);
        this.nativeSignatures.push([key, p.thoughtSignature]);
      }
    }
  }
  private nativeSignatures: Array<[string, string]> = [];

  /** Record what this reply carried. */
  commit() {
    this.flush();
    const f = this.family;
    if (f === 'anthropic') {
      const blocks = [...this.thinkingBlocks.entries()].sort((a, b) => a[0] - b[0]).map(([, b]) => b).filter(b => b.signature || b.data);
      if (blocks.length) {
        for (const id of this.toolIds) { store.set(toolKey(f, id), blocks); bump(f, 'captured'); }
        if (this.text.trim()) { store.set(textKey(f, this.text), blocks); bump(f, 'captured'); }
      }
      return;
    }
    if (f === 'responses') {
      // Keep each reasoning item whole (id, summary, encrypted_content); restore by id.
      for (const item of this.responsesItems) if (item?.type === 'reasoning' && item.id && item.encrypted_content) { store.set('responses:item:' + item.id, item); bump(f, 'captured'); }
      return;
    }
    if (f === 'gemini-native') {
      for (const [key, sig] of this.nativeSignatures) { store.set('gemini-native:' + key, sig); bump(f, 'captured'); }
      return;
    }
    for (const slot of this.tools.values()) {
      if (slot.id && slot.extra !== undefined) { store.set(toolKey(f, slot.id) + ':extra', slot.extra); bump(f, 'captured'); }
    }
    if (this.reasoning && f !== 'gemini') {
      const value = { field: this.reasoningField, text: this.reasoning };
      for (const slot of this.tools.values()) if (slot.id) store.set(toolKey(f, slot.id) + ':reasoning', value);
      if (this.text.trim()) store.set(textKey(f, this.text) + ':reasoning', value);
      bump(f, 'captured');
    }
  }
}

// ------------------------------------------------------------------------------------------------ restore (requests)
const contentText = (c: unknown): string => typeof c === 'string' ? c : Array.isArray(c) ? c.map((b: any) => b?.type === 'text' ? String(b.text ?? '') : '').join('') : '';

/** Put recorded artefacts back into a request body. Returns the number of restorations. Mutates `body`. */
export function restoreReasoning(family: ReplayFamily, body: any): number {
  if (!body || typeof body !== 'object') return 0;
  let n = 0;
  if (family === 'anthropic') {
    if (Array.isArray(body.messages)) for (const m of body.messages) {
      if (m?.role !== 'assistant' || !Array.isArray(m.content)) continue;
      if (m.content.some((b: any) => b?.type === 'thinking' || b?.type === 'redacted_thinking')) {
        // Present but unsigned: fill the signature from the recorded original with the same thinking text.
        for (const b of m.content) if (b?.type === 'thinking' && !b.signature) {
          const rec = findAnthropic(m.content); const same = rec?.find((r: any) => r.type === 'thinking' && r.thinking === b.thinking);
          if (same?.signature) { b.signature = same.signature; n++; bump(family, 'restored'); }
        }
        continue;
      }
      const rec = findAnthropic(m.content);
      if (rec) { m.content = [...rec.map((b: any) => ({ ...b })), ...m.content]; n++; bump(family, 'restored'); }
    }
    if (addCacheControl(body)) replayStats.cacheControlAdded++;
    return n;
  }
  if (family === 'responses') {
    if (Array.isArray(body.input)) body.input = body.input.map((item: any) => {
      if (item?.type !== 'reasoning' || !item.id || item.encrypted_content) return item;
      const rec: any = store.get('responses:item:' + item.id);
      if (!rec?.encrypted_content) return item;
      n++; bump(family, 'restored');
      return { ...item, encrypted_content: rec.encrypted_content };
    });
    return n;
  }
  if (family === 'gemini-native') {
    let text = '';
    for (const c of Array.isArray(body.contents) ? body.contents : []) {
      if (c?.role !== 'model' || !Array.isArray(c.parts)) continue;
      text = c.parts.filter((p: any) => typeof p?.text === 'string' && !p.thought).map((p: any) => p.text).join('');
      for (const p of c.parts) {
        if (p?.thoughtSignature) continue;
        const key = p?.functionCall?.name ? 'fc:' + p.functionCall.name + ':' + JSON.stringify(p.functionCall.args ?? {}) : typeof p?.text === 'string' ? 'text:' + text.trim().slice(0, 400) : null;
        const sig = key ? store.get('gemini-native:' + key) : undefined;
        if (typeof sig === 'string') { p.thoughtSignature = sig; n++; bump(family, 'restored'); }
      }
    }
    return n;
  }
  // Chat-completions families.
  for (const m of Array.isArray(body.messages) ? body.messages : []) {
    if (m?.role !== 'assistant') continue;
    for (const t of Array.isArray(m.tool_calls) ? m.tool_calls : []) {
      if (!t?.id || t.extra_content !== undefined) continue;
      const extra = store.get(toolKey(family, t.id) + ':extra');
      if (extra !== undefined) { t.extra_content = extra; n++; bump(family, 'restored'); }
    }
    if (family === 'gemini' || family === 'chat') continue;
    if (['reasoning_content', 'reasoning', 'thinking'].some(k => typeof m[k] === 'string' && m[k])) continue;
    const firstTool = Array.isArray(m.tool_calls) ? m.tool_calls.find((t: any) => t?.id)?.id : undefined;
    const rec: any = (firstTool ? store.get(toolKey(family, firstTool) + ':reasoning') : undefined) ?? (contentText(m.content).trim() ? store.get(textKey(family, contentText(m.content)) + ':reasoning') : undefined);
    if (rec?.text) { m[rec.field] = rec.text; n++; bump(family, 'restored'); }
  }
  return n;
}

function findAnthropic(content: any[]): any[] | undefined {
  for (const b of content) if (b?.type === 'tool_use' && b.id) { const r = store.get(toolKey('anthropic', b.id)); if (Array.isArray(r)) return r; }
  const text = contentText(content);
  const r = text.trim() ? store.get(textKey('anthropic', text)) : undefined;
  return Array.isArray(r) ? r : undefined;
}

/** Mark the last system block cacheable when the request carries no cache_control at all. */
export function addCacheControl(body: any): boolean {
  if (JSON.stringify(body).includes('"cache_control"')) return false;
  if (typeof body.system === 'string' && body.system.length) body.system = [{ type: 'text', text: body.system }];
  if (!Array.isArray(body.system) || !body.system.length) return false;
  const last = body.system[body.system.length - 1];
  if (!last || last.type !== 'text') return false;
  last.cache_control = { type: 'ephemeral' };
  return true;
}

// ------------------------------------------------------------------------------------------------ fetch wrapper
let installed = false;
/** Hosts whose Messages endpoint is third-party and rejects cache_control (set by anthropic-compat's list). */
const noCacheBases = new Set<string>();
export function setNoCacheControlBases(list: string[]) { noCacheBases.clear(); for (const b of list) noCacheBases.add(b.replace(/\/+$/, '')); }

export function installReasoningReplayFetch(): void {
  if (installed) return; installed = true;
  const original = globalThis.fetch.bind(globalThis);
  globalThis.fetch = (async (input: any, init?: any) => {
    let family: ReplayFamily | null = null;
    try {
      const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input?.url;
      if (enabled && raw && String(init?.method ?? 'GET').toUpperCase() === 'POST' && typeof init?.body === 'string') {
        const body = JSON.parse(init.body);
        family = replayFamily(raw, body);
        if (family) {
          const before = replayStats.cacheControlAdded;
          const restored = restoreReasoning(family, body);
          if (family === 'anthropic' && [...noCacheBases].some(b => raw.startsWith(b + '/')) && replayStats.cacheControlAdded > before) {
            // third-party relay: undo the cache marker we just added
            replayStats.cacheControlAdded = before;
            for (const s of Array.isArray(body.system) ? body.system : []) delete s.cache_control;
          }
          if (restored || replayStats.cacheControlAdded > before) {
            const headers = new Headers(init.headers); headers.delete('content-length');
            init = { ...init, headers, body: JSON.stringify(body) };
          }
        }
      }
    } catch { family = null; /* malformed body: send it unchanged */ }
    const response = await original(input, init);
    if (!family || !response.ok || !response.body) return response;
    try {
      const recorder = new ReplyRecorder(family);
      const type = response.headers.get('content-type') ?? '';
      if (/json/i.test(type) && !/ndjson/i.test(type)) {
        const text = await response.clone().text();
        try { recorder.absorb(JSON.parse(text)); recorder.commit(); } catch { /* not a reply body */ }
        return response;
      }
      const [mine, theirs] = response.body.tee();
      void (async () => {
        const decoder = new TextDecoder();
        try { for await (const chunk of mine as any) recorder.pushSse(decoder.decode(chunk, { stream: true })); recorder.commit(); }
        catch { /* the caller sees the same failure on its branch */ }
      })();
      const headers = new Headers(response.headers); headers.delete('content-encoding'); headers.delete('content-length');
      return new Response(theirs, { status: response.status, statusText: response.statusText, headers });
    } catch { return response; }
  }) as typeof fetch;
}
