import { allowStudioEncrypted } from './studio-wire.js';
import { type ReplayFamily, store, bump, replayStats, geminiPartKey, toolKey, type ChatReasoning,
  textKey, chatFields, enabled, replayFamily, replayScope, digest } from './replay-store.js';
import { ReplyRecorder } from './replay-recorder.js';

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
export { scopedReasoningStream, type ReplayFamily, type ReplayStats, replayStats,
  setReasoningReplayEnabled, reasoningReplayEnabled, replayStoreSize, resetReasoningReplay, replayFamily } from './replay-store.js';
export { ReplyRecorder } from './replay-recorder.js';
