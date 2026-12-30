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

import { AsyncLocalStorage } from 'node:async_hooks';
import { createHash } from 'node:crypto';

export const replayScope=new AsyncLocalStorage<string>();
export const digest=(value:string)=>createHash('sha256').update(value).digest('hex');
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
export let enabled = true;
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
export const store = new Store();
export function replayStoreSize() { return store.size; }
export function resetReasoningReplay() { store.clear(); replayStats.captured = 0; replayStats.restored = 0; replayStats.cacheControlAdded = 0; replayStats.byFamily = {}; }

export const bump = (family: ReplayFamily, kind: 'captured' | 'restored') => {
  replayStats[kind]++;
  (replayStats.byFamily[family] ??= { captured: 0, restored: 0 })[kind]++;
};
export const textKey = (family: string, text: string) => family + ':text:' + digest(text.trim());
export const toolKey = (family: string, id: string) => family + ':tool:' + id;
const orderedJson=(value:unknown)=>JSON.stringify(value,(_key,v)=>
  v&&typeof v==='object'&&!Array.isArray(v)?Object.fromEntries(Object.keys(v).sort().map(k=>[k,v[k]])):v);
export function geminiPartKey(part:any): string|undefined {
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
export const chatFields = ['reasoning_content', 'reasoning', 'thinking'] as const;
export type ChatReasoning = Partial<Record<typeof chatFields[number], string>>;
