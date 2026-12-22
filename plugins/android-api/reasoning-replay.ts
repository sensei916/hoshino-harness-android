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

import {allowStudioEncrypted} from './studio-wire.js';
import {AsyncLocalStorage} from 'node:async_hooks';
import {createHash} from 'node:crypto';

const replayScope=new AsyncLocalStorage<string>();
const digest=(value:string)=>createHash('sha256').update(value).digest('hex');
/** Keep provider credentials and user messages out of cache keys. Pull under scope as well as constructing the stream. */
export function scopedReasoningStream<T>(
  options:{sessionId?:string;provider:string;model:string;purpose?:string},
  next:()=>AsyncIterable<T>,
):AsyncIterable<T> {
  if (!options.sessionId || options.purpose) return next();
  const key=digest(JSON.stringify([options.sessionId,options.provider,options.model]));
  return (async function*(){
    const source=replayScope.run(key,()=>next()[Symbol.asyncIterator]());
    let done=false;
    try {
      for (;;) {
        const item=await replayScope.run(key,()=>source.next());
        if(item.done){done=true;return;}
        yield item.value;
      }
    } finally {
      if(!done&&source.return) await replayScope.run(key,()=>source.return!());
    }
  })();
}

export type ReplayFamily = 'gemini' | 'gemini-native' | 'anthropic' | 'responses' | 'deepseek' | 'qwen' | 'glm' | 'ollama' | 'chat';

export interface ReplayStats { captured: number; restored: number; cacheControlAdded: number; byFamily: Record<string, { captured: number; restored: number }> }
export const replayStats: ReplayStats = { captured: 0, restored: 0, cacheControlAdded: 0, byFamily: {} };
let enabled = true;
export function setReasoningReplayEnabled(on: boolean) { enabled = on; }
export function reasoningReplayEnabled() { return enabled; }

const LIMIT = 512;
const BYTE_LIMIT = 4*1024*1024;
/** Insertion-ordered and byte-bounded; undefined is an ambiguous-key marker. */
class Store {
  private map = new Map<string,{value:unknown;bytes:number}>();
  private bytes=0;
  get size() { return this.map.size; }
  set(key: string, value: unknown) {
    const serialized=JSON.stringify(value);
    if (!serialized) return;
    const bytes=Buffer.byteLength(serialized);
    const before=this.map.get(key);
    // A repeated ID or identical visible text can belong to a different historical choice.
    // If both exist, prefer the adapter's own data over injecting an ambiguous block.
    const ambiguous=!!before&&JSON.stringify(before.value)!==serialized;
    if(bytes>128_000&&!before)return;
    const entry=ambiguous||bytes>128_000?{value:undefined,bytes:0}:{value,bytes};
    this.map.set(key,entry);
    this.bytes+=entry.bytes-(before?.bytes??0);
    while(this.map.size>LIMIT||this.bytes>BYTE_LIMIT){
      const first=this.map.keys().next().value!;
      this.bytes-=this.map.get(first)!.bytes;
      this.map.delete(first);
    }
  }
  get(key: string) { return this.map.get(key)?.value; }
  clear() { this.map.clear();this.bytes=0; }
}
const store = new Store();
export function replayStoreSize() { return store.size; }
export function resetReasoningReplay() { store.clear(); replayStats.captured = 0; replayStats.restored = 0; replayStats.cacheControlAdded = 0; replayStats.byFamily = {}; }

const bump = (family: ReplayFamily, kind: 'captured' | 'restored') => {
  replayStats[kind]++;
  (replayStats.byFamily[family] ??= { captured: 0, restored: 0 })[kind]++;
};
const textKey = (family: string, text: string) => family + ':text:' + digest(text.trim());
const toolKey = (family: string, id: string) => family + ':tool:' + id;
const orderedJson=(value:unknown)=>JSON.stringify(value,(_key,v)=>
  v&&typeof v==='object'&&!Array.isArray(v)?Object.fromEntries(Object.keys(v).sort().map(k=>[k,v[k]])):v);
function geminiPartKey(part:any): string|undefined {
  const call=part?.functionCall;
  if(typeof call?.name==='string')
    return 'fc:'+digest(orderedJson([call.name,call.id??null,call.args??{}]));
  if(typeof part?.text==='string'&&part.text.length)
    return (part.thought?'thought:':'text:')+digest(part.text);
}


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
const chatFields = ['reasoning_content', 'reasoning', 'thinking'] as const;
type ChatReasoning = Partial<Record<typeof chatFields[number], string>>;

/** Accumulates one reply (stream events or a whole JSON body) and records its artefacts when done. */
export class ReplyRecorder {
  private text = '';
  private reasoning: ChatReasoning = {};
  private tools = new Map<number, { id?: string; extra?: unknown }>();
  private toolIds: string[] = [];
  private thinkingBlocks = new Map<number, any>();
  private buffer = '';
  finished = false;
  constructor(private readonly family: ReplayFamily, private readonly scope = 'fixture') {}
  private capture(key:string,value:unknown) { store.set(this.scope+':'+key,value); }

  pushSse(chunk: string) {
    this.buffer += chunk;
    for (let i = this.buffer.indexOf('\n'); i >= 0; i = this.buffer.indexOf('\n')) {
      const line = this.buffer.slice(0, i).trim(); this.buffer = this.buffer.slice(i + 1);
      if (!line.startsWith('data:')) { if (this.family === 'ollama' && line.startsWith('{')) this.event(line); continue; }
      const data = line.slice(5).trim();
      if (data === '[DONE]') this.finished=true;
      else if (data) this.event(data);
    }
  }
  /** Ollama native streams NDJSON without `data:`. */
  flush() { const rest = this.buffer.trim(); this.buffer = ''; if (rest) this.event(rest.startsWith('data:') ? rest.slice(5).trim() : rest); }

  private event(data: string) { let e: any; try { e = JSON.parse(data); } catch { return; } this.absorb(e); }

  /** Absorb one stream event, or a complete non-streamed reply body. */
  absorb(e: any) {
    if (!e || typeof e !== 'object') return;
    if (this.family==='anthropic') this.finished ||= e.type==='message_stop'||e.type==='message';
    else if (this.family==='responses') this.finished ||= e.type==='response.completed'||e.object==='response';
    else if (this.family==='gemini-native') this.finished ||= ['STOP','MAX_TOKENS'].includes(e.candidates?.[0]?.finishReason);
    else this.finished ||= e.done===true||(Array.isArray(e.choices)&&e.choices.some((c:any)=>
      c&&(c.index===0||c.index===undefined)&&['stop','tool_calls','length','function_call'].includes(c.finish_reason)));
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
      if (c?.index !== undefined && c.index !== 0) continue;
      const d = c?.delta ?? c?.message ?? {};
      if (typeof d.content === 'string') this.text += d.content;
      for (const field of chatFields) {
        if (typeof d[field] === 'string') this.reasoning[field] = (this.reasoning[field] ?? '') + d[field];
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
      if (typeof p?.thoughtSignature==='string'&&p.thoughtSignature) {
        const key=geminiPartKey(p);
        if(key)this.nativeSignatures.push([key,p.thoughtSignature]);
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
        for (const id of this.toolIds) { this.capture(toolKey(f, id), blocks); bump(f, 'captured'); }
        if (this.text.trim()) { this.capture(textKey(f, this.text), blocks); bump(f, 'captured'); }
      }
      return;
    }
    if (f === 'responses') {
      // Keep each reasoning item whole (id, summary, encrypted_content); restore by id.
      for (const item of this.responsesItems) if (item?.type === 'reasoning' && item.id && item.encrypted_content) { this.capture('responses:item:' + item.id, item); bump(f, 'captured'); }
      return;
    }
    if (f === 'gemini-native') {
      for (const [key, sig] of this.nativeSignatures) { this.capture('gemini-native:' + key, sig); bump(f, 'captured'); }
      return;
    }
    for (const slot of this.tools.values()) {
      if (slot.id && slot.extra !== undefined) { this.capture(toolKey(f, slot.id) + ':extra', slot.extra); bump(f, 'captured'); }
    }
    if (Object.keys(this.reasoning).length && f !== 'gemini') {
      const value = { ...this.reasoning };
      for (const slot of this.tools.values()) if (slot.id) this.capture(toolKey(f, slot.id) + ':reasoning', value);
      if (f !== 'chat' && this.text.trim()) this.capture(textKey(f, this.text) + ':reasoning', value);
      bump(f, 'captured');
    }
  }
}

// ------------------------------------------------------------------------------------------------ restore (requests)
const contentText = (c: unknown): string => typeof c === 'string' ? c : Array.isArray(c) ? c.map((b: any) => b?.type === 'text' ? String(b.text ?? '') : '').join('') : '';

/** Put recorded artefacts back into a request body. Returns the number of restorations. Mutates `body`. */
export function restoreReasoning(family: ReplayFamily, body: any, scope = 'fixture', cacheControl = true): number {
  const restore=(key:string)=>store.get(scope+':'+key);
  if (!body || typeof body !== 'object') return 0;
  let n = 0;
  if (family === 'anthropic') {
    if (Array.isArray(body.messages)) for (const m of body.messages) {
      if (m?.role !== 'assistant' || !Array.isArray(m.content)) continue;
      if (m.content.some((b: any) => b?.type === 'thinking' || b?.type === 'redacted_thinking')) {
        // Present but unsigned: fill the signature from the recorded original with the same thinking text.
        for (const b of m.content) if (b?.type === 'thinking' && !b.signature) {
          const rec = findAnthropic(m.content,restore); const same = rec?.find((r: any) => r.type === 'thinking' && r.thinking === b.thinking);
          if (same?.signature) { b.signature = same.signature; n++; bump(family, 'restored'); }
        }
        continue;
      }
      const rec = findAnthropic(m.content,restore);
      if (rec) { m.content = [...rec.map((b: any) => ({ ...b })), ...m.content]; n++; bump(family, 'restored'); }
    }
    if (cacheControl && addCacheControl(body)) replayStats.cacheControlAdded++;
    return n;
  }
  if (family === 'responses') {
    if (Array.isArray(body.input)) body.input = body.input.map((item: any) => {
      if (item?.type !== 'reasoning' || !item.id || item.encrypted_content) return item;
      const rec: any = restore('responses:item:' + item.id);
      if (!rec?.encrypted_content) return item;
      n++; bump(family, 'restored');
      return { ...item, encrypted_content: rec.encrypted_content };
    });
    return n;
  }
  if (family === 'gemini-native') {
    for (const c of Array.isArray(body.contents) ? body.contents : []) {
      if (c?.role !== 'model' || !Array.isArray(c.parts)) continue;
      for (const p of c.parts) {
        if (p?.thoughtSignature) continue;
        const key=geminiPartKey(p);
        const sig = key ? restore('gemini-native:' + key) : undefined;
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
      const extra = restore(toolKey(family, t.id) + ':extra');
      if (extra !== undefined) { t.extra_content = extra; n++; bump(family, 'restored'); }
    }
    if (family === 'gemini') continue;
    // Unknown Chat aliases may require replay too. Only match actual tool IDs,
    // never infer an alias's dialect or a tool turn's reasoning from visible text.
    let rec: ChatReasoning | undefined;
    if (Array.isArray(m.tool_calls) && m.tool_calls.length) {
      for (const t of m.tool_calls) {
        if (t?.id) rec = restore(toolKey(family, t.id) + ':reasoning') as ChatReasoning | undefined;
        if (rec) break;
      }
    } else if (family !== 'chat' && contentText(m.content).trim()) {
      rec = restore(textKey(family, contentText(m.content)) + ':reasoning') as ChatReasoning | undefined;
    }
    if (!rec) continue;
    for (const field of chatFields) {
      if (rec[field] === undefined || (m[field] != null && (m[field] !== '' || rec[field] === ''))) continue;
      m[field] = rec[field]; n++; bump(family, 'restored');
    }
  }
  return n;
}

function findAnthropic(content: any[], restore:(key:string)=>unknown): any[] | undefined {
  for (const b of content) if (b?.type === 'tool_use' && b.id) { const r = restore(toolKey('anthropic', b.id)); if (Array.isArray(r)) return r; }
  const text = contentText(content);
  const r = text.trim() ? restore(textKey('anthropic', text)) : undefined;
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
    let scopedKey: string | undefined;
    try {
      const raw = typeof input === 'string' ? input : input instanceof URL ? input.href : input?.url;
      if (enabled && raw && String(init?.method ?? 'GET').toUpperCase() === 'POST' && typeof init?.body === 'string') {
        const body = JSON.parse(init.body);
        family = replayFamily(raw, body);
        if(family==='responses' && !allowStudioEncrypted())family=null;
        if (family) {
          const u=new URL(raw);
          const context=replayScope.getStore();
          if (context) {
            const headers=new Headers(init.headers);
            const account=digest(JSON.stringify([headers.get('authorization'),headers.get('x-api-key'),headers.get('x-goog-api-key'),u.searchParams.get('key')]));
            scopedKey=digest(JSON.stringify([context,u.origin,u.pathname,body?.model??'',account]));
          }
          const cache=family==='anthropic' && ![...noCacheBases].some(b=>raw.startsWith(b+'/'));
          const restored=scopedKey?restoreReasoning(family,body,scopedKey,false):0;
          const cached=cache&&addCacheControl(body);
          if(cached) replayStats.cacheControlAdded++;
          if (restored || cached) {
            const headers = new Headers(init.headers); headers.delete('content-length');
            init = { ...init, headers, body: JSON.stringify(body) };
          }
        }
      }
    } catch { family = null; /* malformed body: send it unchanged */ }
    const response = await original(input, init);
    if (!family || !scopedKey || !response.ok || !response.body) return response;
    const recorder = new ReplyRecorder(family,scopedKey);
    const type=response.headers.get('content-type')??'';
    const whole=/json/i.test(type)&&!/ndjson/i.test(type);
    const decoder=new TextDecoder();
    let seenBytes=0, text='', committed=false;
    const wrapped=response.body.pipeThrough(new TransformStream<Uint8Array,Uint8Array>({
      transform(chunk,controller){
        seenBytes+=chunk.byteLength;
        if(seenBytes<=2*1024*1024) {
          const decoded=decoder.decode(chunk,{stream:true});
          if(whole) text+=decoded;
          else if(!committed) try {
            recorder.pushSse(decoded);
            // SDKs can stop consuming as soon as they parse the terminal frame and never pull stream EOF.
            if(recorder.finished){recorder.commit();committed=true;}
          }catch{/* Do not let malformed metadata interrupt the primary response. */}
        } else text='';
        controller.enqueue(chunk);
      },
      flush(){
        if(committed||seenBytes>2*1024*1024)return;
        try {
          const rest=decoder.decode();
          if(whole){recorder.absorb(JSON.parse(text+rest));recorder.commit();}
          else {recorder.pushSse(rest);recorder.flush();if(recorder.finished)recorder.commit();}
        }catch{/* malformed metadata must not alter delivered bytes */}
      },
    }));
    const headers = new Headers(response.headers); headers.delete('content-encoding'); headers.delete('content-length');
    return new Response(wrapped, { status: response.status, statusText: response.statusText, headers });
  }) as typeof fetch;
}
