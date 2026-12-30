import { type ChatReasoning, type ReplayFamily, store, chatFields, geminiPartKey, toolKey, bump, textKey } from './replay-store.js';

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
