import { SEARCH_MARK, planErrorMessage } from './search-routes.js';

// ---------- SSE plumbing ----------

interface SseEvent { event?: string; data: string }
async function* sse(body: ReadableStream<Uint8Array>): AsyncGenerator<SseEvent> {
  const reader = body.getReader(); const decoder = new TextDecoder(); let buffer = '';
  try {
    while (true) {
      const { value, done } = await reader.read();
      buffer += decoder.decode(value ?? new Uint8Array(), { stream: !done });
      let at: number;
      while ((at = buffer.search(/\r?\n\r?\n/)) >= 0) {
        const raw = buffer.slice(0, at); buffer = buffer.slice(at).replace(/^\r?\n\r?\n/, '');
        let event: string | undefined; const data: string[] = [];
        for (const line of raw.split(/\r?\n/)) { if (line.startsWith('event:')) event = line.slice(6).trim(); else if (line.startsWith('data:')) data.push(line.slice(5).replace(/^ /, '')); }
        if (data.length || event) yield { event, data: data.join('\n') };
      }
      if (done) { if (buffer.trim()) { const data = buffer.split(/\r?\n/).filter(l => l.startsWith('data:')).map(l => l.slice(5).replace(/^ /, '')).join('\n'); if (data) yield { data }; } return; }
    }
  } finally { reader.releaseLock(); }
}
const encoder = new TextEncoder();
export function frame(data: unknown, event?: string) { return encoder.encode(`${event ? `event: ${event}\n` : ''}data: ${typeof data === 'string' ? data : JSON.stringify(data)}\n\n`); }

interface Source { url: string; title?: string }
export function sourcesFooter(sources: Source[]): string {
  const unique = [...new Map(sources.filter(s => /^https?:\/\//i.test(s.url)).map(s => [s.url, s])).values()].slice(0, 20);
  if (!unique.length) return '';
  const clean = (t: string) => t.replace(/[\[\]\n\r]/g, ' ').trim();
  return '\n\n**来源**\n' + unique.map((s, i) => `${i + 1}. [${clean(s.title || new URL(s.url).hostname)}](${s.url})`).join('\n');
}

/** Text of a search step shown as a process item. */
export function searchStepText(action: any, sources: Source[] = []): string {
  const queries: string[] = Array.isArray(action?.queries) ? action.queries.map(String) : action?.query ? [String(action.query)] : [];
  let head: string;
  if (action?.type === 'open_page') head = `${SEARCH_MARK}打开网页：${action.url ?? ''}`;
  else if (action?.type === 'find_in_page' || action?.type === 'find') head = `${SEARCH_MARK}页内查找：${action.pattern ?? ''}${action.url ? ` @ ${action.url}` : ''}`;
  else head = `${SEARCH_MARK}联网搜索：${queries.join('；') || '（模型自带搜索）'}`;
  const list = [...new Map(sources.filter(s => s?.url).map(s => [s.url, s])).values()].slice(0, 8).map(s => `- ${s.title ? `[${String(s.title).replace(/[\[\]\n]/g, ' ')}](${s.url})` : s.url}`);
  return list.length ? `${head}\n${list.join('\n')}` : head;
}

export interface StreamOutcome {
  failedBeforeOutput?: string;
  searched: boolean;
  cited: boolean;
  responseId?: string;
  outputItems?: any[];
  reasoningChars?: number;
  reasoningTokens?: number;
  observedReasoningField?: string;
}

/**
 * Rewrite an OpenAI Responses SSE stream. Search calls become reasoning items; url_citation annotations become a footer.
 * Until the first real output arrives, a failure event is held back so the caller can retry without hosted search.
 */
export async function* transformResponses(body: ReadableStream<Uint8Array>, outcome: StreamOutcome, holdFailures: boolean, plan = false, onCompleted?: (outcome: StreamOutcome) => void): AsyncGenerator<Uint8Array> {
  const held: Uint8Array[] = []; let released = !holdFailures;
  const release = function* () { if (!released) { released = true; yield* held.splice(0); } };
  const citations = new Map<string, Source[]>();
  const messages = new Map<number, { item: any; deltas: Map<number, string>; terminal: Map<number, string>; done: boolean }>();
  const messageAt = (index: number, itemId: string) => {
    const existing = messages.get(index);
    if (existing) return existing;
    const message = { item: { type: 'message', id: itemId || `msg_hoshino_${index}`, role: 'assistant', content: [] }, deltas: new Map<number, string>(), terminal: new Map<number, string>(), done: false };
    messages.set(index, message);
    return message;
  };
  function* finishMessage(index: number, item: any) {
    const message = messageAt(index, item.id);
    if (message.done) return;
    message.done = true;
    const content: any[] = Array.isArray(item.content) ? [...item.content] : [];
    for (const i of new Set([...message.deltas.keys(), ...message.terminal.keys()])) {
      if (content[i]?.type === 'refusal' || content[i]?.text) continue;
      content[i] = { ...content[i], type: 'output_text', text: message.terminal.get(i) ?? message.deltas.get(i) ?? '', annotations: content[i]?.annotations ?? [] };
    }
    const found = [...(citations.get(item.id) ?? [])];
    for (const part of content) for (const a of part?.annotations ?? []) if (a?.type === 'url_citation' && a.url) found.push({ url: a.url, title: a.title });
    const footer = sourcesFooter(found);
    const footerIndex = content.map(part => part?.type).lastIndexOf('output_text');
    if (footer && footerIndex >= 0) {
      outcome.cited = true;
      content[footerIndex] = { ...content[footerIndex], text: String(content[footerIndex].text ?? '') + footer };
    }
    if (!message.item.started) yield frame({ type: 'response.output_item.added', output_index: index, item: { ...item, content: [] } });
    for (let i = 0; i < content.length; i++) {
      const part = content[i];
      if (part?.type !== 'output_text') continue;
      const before = message.deltas.get(i) ?? '';
      if (typeof part.text !== 'string' || !part.text.startsWith(before)) continue;
      const delta = part.text.slice(before.length);
      if (delta) yield frame({ type: 'response.output_text.delta', item_id: item.id, output_index: index, content_index: i, delta });
    }
    yield frame({ type: 'response.output_item.done', output_index: index, item: { ...item, content: content.filter(Boolean) } });
  }
  for await (const ev of sse(body)) {
    if (ev.data === '[DONE]') { yield* release(); yield frame('[DONE]'); continue; }
    let e: any; try { e = JSON.parse(ev.data); } catch { yield* release(); yield frame(ev.data, ev.event); continue; }
    const type = String(e?.type ?? '');
    if (type === 'response.created' && typeof e.response?.id === 'string') outcome.responseId = e.response.id;
    if (type === 'response.output_item.done' && e.item && e.item.type !== 'web_search_call') {
      (outcome.outputItems ??= []).push(e.item);
    }
    if ((type === 'response.failed' || type === 'error') && !released) {
      const err = e.response?.error ?? e.error ?? e;
      outcome.failedBeforeOutput = `${err?.code ?? ''} ${err?.message ?? ''}`.trim() || type;
      return;
    }
    if (plan && (type === 'response.failed' || type === 'error')) {
      const err = e.response?.error ?? e.error ?? e; const friendly = err?.code ? planErrorMessage(0, JSON.stringify({ error: err })) : undefined;
      if (friendly) err.message = friendly;
    }
    if (type.startsWith('response.web_search_call.')) continue;
    if (type === 'response.output_text.annotation.added') {
      const a = e.annotation; if (a?.type === 'url_citation' && a.url) { const list = citations.get(e.item_id) ?? []; list.push({ url: a.url, title: a.title }); citations.set(e.item_id, list); }
      continue;
    }
    if (type === 'response.output_item.added' && e.item?.type === 'web_search_call') continue;
    if (type === 'response.output_item.done' && e.item?.type === 'web_search_call') {
      outcome.searched = true;
      const item = e.item; const text = searchStepText(item.action, Array.isArray(item.action?.sources) ? item.action.sources : []);
      const reasoning = { type: 'reasoning', id: item.id, summary: [{ type: 'summary_text', text }], hoshino_web_search: true };
      const out = [
        frame({ type: 'response.output_item.added', output_index: e.output_index, item: { ...reasoning, summary: [] } }),
        frame({ type: 'response.reasoning_summary_text.delta', item_id: item.id, output_index: e.output_index, summary_index: 0, delta: text }),
        frame({ type: 'response.output_item.done', output_index: e.output_index, item: reasoning }),
      ];
      // A completed search proves the hosted tool works here: stop holding events back.
      held.push(...out); yield* release();
      continue;
    }
    const index = Number.isInteger(e.output_index) && e.output_index >= 0 ? e.output_index : undefined;
    if (type === 'response.output_item.added' && e.item?.type === 'message' && index !== undefined) {
      const message = messageAt(index, e.item.id);
      message.item = { ...e.item, started: true };
    }
    if ((type === 'response.output_text.delta' || type === 'response.output_text.done') && index !== undefined) {
      const message = messageAt(index, e.item_id);
      const part = Number.isInteger(e.content_index) && e.content_index >= 0 && e.content_index < 128 ? e.content_index : 0;
      if (type === 'response.output_text.done' && typeof e.text === 'string') {
        message.terminal.set(part, e.text);
      } else if (type === 'response.output_text.delta' && typeof e.delta === 'string') {
        if (!message.item.started) {
          yield* release();
          const { started: _, ...item } = message.item;
          yield frame({ type: 'response.output_item.added', output_index: index, item });
          message.item.started = true;
        }
        message.deltas.set(part, (message.deltas.get(part) ?? '') + e.delta);
      }
    }
    if (type === 'response.output_item.done' && e.item?.type === 'message' && index !== undefined) {
      yield* release();
      yield* finishMessage(index, e.item);
      continue;
    }
    if (type === 'response.completed' || type === 'response.incomplete') {
      if (typeof e.response?.id === 'string') outcome.responseId = e.response.id;
      const output = Array.isArray(e.response?.output) ? e.response.output : [];
      if (type === 'response.completed' && output.length && !(outcome.outputItems?.length)) {
        outcome.outputItems = output.filter((item: any) => item?.type !== 'web_search_call');
      }
      // Record completed Responses metadata BEFORE yielding the terminal frame, because SDKs may close the
      // stream as soon as they parse `response.completed` without ever reading trailing `[DONE]` / EOF.
      if (type === 'response.completed') onCompleted?.(outcome);
      yield* release();
      for (let i = 0; i < output.length; i++) {
        if (output[i]?.type === 'message') yield* finishMessage(i, output[i]);
      }
      for (const [i, message] of messages) {
        if (message.done || (!message.deltas.size && !message.terminal.size)) continue;
        const { started: _, ...item } = message.item;
        yield* finishMessage(i, item);
      }
    }
    const isOutput = type === 'response.output_item.added' && e.item?.type !== 'reasoning' || type === 'response.output_text.delta' || type === 'response.completed' || type === 'response.incomplete';
    if (isOutput) yield* release();
    if (released) yield frame(e, ev.event); else held.push(frame(e, ev.event));
  }
  yield* release();
}

/** Rewrite a Chat Completions SSE stream: collect annotations/citations, observe reasoning output, and append a footer before the finish chunk. */
export async function* transformChat(body: ReadableStream<Uint8Array>, outcome: StreamOutcome, onFinish?: (outcome: StreamOutcome) => void): AsyncGenerator<Uint8Array> {
  const sources: Source[] = []; let footerSent = false; let last: any; let finishedNotified = false;
  const notifyFinish = () => { if (!finishedNotified) { finishedNotified = true; onFinish?.(outcome); } };
  const footerChunk = () => { footerSent = true; const footer = sourcesFooter(sources); if (!footer) return undefined; outcome.cited = true; return frame({ id: last?.id ?? 'chatcmpl-hoshino', object: 'chat.completion.chunk', created: last?.created ?? 0, model: last?.model ?? '', choices: [{ index: 0, delta: { content: footer }, finish_reason: null }] }); };
  for await (const ev of sse(body)) {
    if (ev.data === '[DONE]') { notifyFinish(); if (!footerSent) { const f = footerChunk(); if (f) yield f; } yield frame('[DONE]'); continue; }
    let e: any; try { e = JSON.parse(ev.data); } catch { yield frame(ev.data, ev.event); continue; }
    last = e;
    const rt = Number(e?.usage?.completion_tokens_details?.reasoning_tokens ?? 0);
    if (rt > 0) {
      outcome.reasoningTokens = Math.max(outcome.reasoningTokens ?? 0, rt);
      outcome.observedReasoningField ??= 'reasoning_tokens';
    }
    for (const url of Array.isArray(e?.citations) ? e.citations : []) if (typeof url === 'string') sources.push({ url });
    let sawFinish = false;
    for (const choice of Array.isArray(e?.choices) ? e.choices : []) {
      const d = choice?.delta ?? choice?.message ?? {};
      for (const field of ['reasoning_content', 'reasoning', 'reasoning_text'] as const) {
        if (typeof d[field] === 'string' && d[field].length > 0) {
          outcome.reasoningChars = (outcome.reasoningChars ?? 0) + d[field].length;
          outcome.observedReasoningField ??= field;
        }
      }
      if (Array.isArray(d.reasoning_details) && d.reasoning_details.length > 0) {
        outcome.reasoningChars = (outcome.reasoningChars ?? 0) + 64;
        outcome.observedReasoningField ??= 'reasoning_details';
      }
      for (const a of choice?.delta?.annotations ?? choice?.message?.annotations ?? []) {
        const c = a?.url_citation ?? a; if (c?.url) sources.push({ url: c.url, title: c.title });
      }
      if (choice?.delta?.annotations) delete choice.delta.annotations;
      if (choice?.finish_reason) {
        sawFinish = true;
        if (!footerSent) { const f = footerChunk(); if (f) yield f; }
      }
    }
    if (sawFinish) notifyFinish();
    yield frame(e, ev.event);
  }
  notifyFinish();
  if (!footerSent) { const f = footerChunk(); if (f) yield f; }
}

/** Rewrite an Anthropic Messages SSE stream: server_tool_use / web_search_tool_result become thinking blocks; citations a footer. */
export async function* transformAnthropic(body: ReadableStream<Uint8Array>, outcome: StreamOutcome): AsyncGenerator<Uint8Array> {
  const pending = new Map<number, { kind: 'use' | 'result'; json: string; block: any }>();
  const sources: Source[] = []; let maxIndex = -1;
  const thinking = function* (index: number, text: string) {
    yield frame({ type: 'content_block_start', index, content_block: { type: 'thinking', thinking: '' } }, 'content_block_start');
    yield frame({ type: 'content_block_delta', index, delta: { type: 'thinking_delta', thinking: text } }, 'content_block_delta');
    yield frame({ type: 'content_block_stop', index }, 'content_block_stop');
  };
  for await (const ev of sse(body)) {
    let e: any; try { e = JSON.parse(ev.data); } catch { yield frame(ev.data, ev.event); continue; }
    const type = String(e?.type ?? '');
    if (typeof e?.index === 'number') maxIndex = Math.max(maxIndex, e.index);
    if (type === 'content_block_start' && (e.content_block?.type === 'server_tool_use' || e.content_block?.type === 'web_search_tool_result')) {
      pending.set(e.index, { kind: e.content_block.type === 'server_tool_use' ? 'use' : 'result', json: '', block: e.content_block });
      continue;
    }
    if (type === 'content_block_delta' && pending.has(e.index)) { if (e.delta?.type === 'input_json_delta') pending.get(e.index)!.json += e.delta.partial_json ?? ''; continue; }
    if (type === 'content_block_delta' && e.delta?.type === 'citations_delta') { const c = e.delta.citation; if (c?.url) sources.push({ url: c.url, title: c.title }); continue; }
    if (type === 'content_block_stop' && pending.has(e.index)) {
      const p = pending.get(e.index)!; pending.delete(e.index);
      outcome.searched = true;
      if (p.kind === 'use') {
        let input = p.block.input ?? {}; try { if (p.json) input = JSON.parse(p.json); } catch { /* partial */ }
        yield* thinking(e.index, searchStepText({ type: 'search', query: input?.query }));
      } else {
        const results = Array.isArray(p.block.content) ? p.block.content.filter((r: any) => r?.url).map((r: any) => ({ url: r.url, title: r.title })) : [];
        const failed = p.block.content && !Array.isArray(p.block.content) ? `（搜索失败：${p.block.content.error_code ?? 'unknown'}）` : '';
        yield* thinking(e.index, `${SEARCH_MARK}搜索结果${failed}${results.length ? '\n' + results.slice(0, 8).map((r: Source) => `- [${String(r.title ?? r.url).replace(/[\[\]\n]/g, ' ')}](${r.url})`).join('\n') : ''}`);
      }
      continue;
    }
    if (type === 'message_delta') {
      const footer = sourcesFooter(sources);
      if (footer) {
        outcome.cited = true; const index = ++maxIndex;
        yield frame({ type: 'content_block_start', index, content_block: { type: 'text', text: '' } }, 'content_block_start');
        yield frame({ type: 'content_block_delta', index, delta: { type: 'text_delta', text: footer } }, 'content_block_delta');
        yield frame({ type: 'content_block_stop', index }, 'content_block_stop');
        sources.length = 0;
      }
    }
    if (type === 'content_block_start' && Array.isArray(e.content_block?.citations)) delete e.content_block.citations;
    yield frame(e, ev.event);
  }
}
