// M3.5 layer 2: native reasoning artefacts are replayed byte for byte across seven provider families.
import { test, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { replayFamily, ReplyRecorder, restoreReasoning, resetReasoningReplay, replayStats, addCacheControl, installReasoningReplayFetch, setNoCacheControlBases } from '../dist/plugins/android-api/reasoning-replay.js';

const sse = events => events.map(e => `data: ${JSON.stringify(e)}\n\n`).join('') + 'data: [DONE]\n\n';
const record = (family, text, split = 7) => { const r = new ReplyRecorder(family); for (let i = 0; i < text.length; i += split) r.pushSse(text.slice(i, i + split)); r.commit(); };
beforeEach(() => resetReasoningReplay());

test('family detection from URL and model', () => {
  assert.equal(replayFamily('https://generativelanguage.googleapis.com/v1beta/openai/chat/completions', { model: 'gemini-2.5-pro' }), 'gemini');
  assert.equal(replayFamily('https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent', {}), 'gemini-native');
  assert.equal(replayFamily('https://relay.example/v1/chat/completions', { model: 'google/gemini-3-pro' }), 'gemini');
  assert.equal(replayFamily('https://api.anthropic.com/v1/messages', {}), 'anthropic');
  assert.equal(replayFamily('https://api.openai.com/v1/responses', {}), 'responses');
  assert.equal(replayFamily('https://api.deepseek.com/chat/completions', { model: 'deepseek-reasoner' }), 'deepseek');
  assert.equal(replayFamily('https://open.bigmodel.cn/api/paas/v4/chat/completions', { model: 'glm-4.6' }), 'glm');
  assert.equal(replayFamily('https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions', { model: 'qwen3-max' }), 'qwen');
  assert.equal(replayFamily('http://127.0.0.1:11434/v1/chat/completions', { model: 'llama3' }), 'ollama');
  assert.equal(replayFamily('http://192.168.1.5:11434/api/chat', { model: 'qwen3' }), 'ollama');
  assert.equal(replayFamily('https://api.example.com/v1/models', {}), null);
});

test('Gemini (OpenAI-compatible): thought_signature on tool calls comes back unchanged', () => {
  const sig = { google: { thought_signature: 'CiQBVKhc7+opaque/sig==' } };
  record('gemini', sse([
    { choices: [{ index: 0, delta: { role: 'assistant', tool_calls: [{ index: 0, id: 'call_1', type: 'function', function: { name: 'read', arguments: '' }, extra_content: sig }] } }] },
    { choices: [{ index: 0, delta: { tool_calls: [{ index: 0, function: { arguments: '{"path":"a"}' } }] }, finish_reason: 'tool_calls' }] },
  ]));
  const body = { model: 'gemini-2.5-pro', messages: [{ role: 'user', content: 'hi' }, { role: 'assistant', content: null, tool_calls: [{ id: 'call_1', type: 'function', function: { name: 'read', arguments: '{"path":"a"}' } }] }, { role: 'tool', tool_call_id: 'call_1', content: 'x' }] };
  assert.equal(restoreReasoning('gemini', body), 1);
  assert.deepEqual(body.messages[1].tool_calls[0].extra_content, sig);
  // An existing signature is never overwritten.
  body.messages[1].tool_calls[0].extra_content = { google: { thought_signature: 'other' } };
  assert.equal(restoreReasoning('gemini', body), 0);
  assert.equal(body.messages[1].tool_calls[0].extra_content.google.thought_signature, 'other');
});

test('Gemini native: thoughtSignature on parts (function call and text)', () => {
  const r = new ReplyRecorder('gemini-native');
  r.pushSse(sse([{ candidates: [{ content: { role: 'model', parts: [{ text: 'thinking…', thought: true }, { functionCall: { name: 'read', args: { path: 'a' } }, thoughtSignature: 'SIG_FC' }] } }] }]));
  r.commit();
  const body = { contents: [{ role: 'user', parts: [{ text: 'q' }] }, { role: 'model', parts: [{ functionCall: { name: 'read', args: { path: 'a' } } }] }] };
  assert.equal(restoreReasoning('gemini-native', body), 1);
  assert.equal(body.contents[1].parts[0].thoughtSignature, 'SIG_FC');
});

test('Claude: signed thinking blocks are re-attached in order; unsigned copies get their signature', () => {
  record('anthropic', [
    'event: content_block_start\ndata: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}\n\n',
    'event: content_block_delta\ndata: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Let me read."}}\n\n',
    'event: content_block_delta\ndata: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"EqQBsig"}}\n\n',
    'event: content_block_start\ndata: {"type":"content_block_start","index":1,"content_block":{"type":"redacted_thinking","data":"ENCRYPTED"}}\n\n',
    'event: content_block_start\ndata: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"read","input":{}}}\n\n',
  ].join(''));
  const body = { system: 'You are Hoshino.', messages: [{ role: 'user', content: 'q' }, { role: 'assistant', content: [{ type: 'tool_use', id: 'toolu_1', name: 'read', input: { path: 'a' } }] }] };
  assert.equal(restoreReasoning('anthropic', body), 1);
  assert.deepEqual(body.messages[1].content.map(b => b.type), ['thinking', 'redacted_thinking', 'tool_use']);
  assert.equal(body.messages[1].content[0].signature, 'EqQBsig');
  assert.equal(body.messages[1].content[0].thinking, 'Let me read.');
  assert.equal(body.messages[1].content[1].data, 'ENCRYPTED');
  assert.deepEqual(body.system, [{ type: 'text', text: 'You are Hoshino.', cache_control: { type: 'ephemeral' } }]);
  const unsigned = { messages: [{ role: 'assistant', content: [{ type: 'thinking', thinking: 'Let me read.' }, { type: 'tool_use', id: 'toolu_1', name: 'read', input: {} }] }] };
  assert.equal(restoreReasoning('anthropic', unsigned), 1);
  assert.equal(unsigned.messages[0].content[0].signature, 'EqQBsig');
});

test('Claude cache_control: added once, never duplicated', () => {
  const body = { system: [{ type: 'text', text: 'a' }, { type: 'text', text: 'b' }], messages: [] };
  assert.equal(addCacheControl(body), true);
  assert.equal(body.system[1].cache_control.type, 'ephemeral');
  assert.equal(addCacheControl(body), false);
  assert.equal(addCacheControl({ system: [{ type: 'text', text: 'x' }], messages: [{ role: 'user', content: [{ type: 'text', text: 'y', cache_control: { type: 'ephemeral' } }] }] }), false);
});

test('OpenAI Responses: encrypted_content restored by reasoning item id', () => {
  record('responses', sse([
    { type: 'response.output_item.done', item: { type: 'reasoning', id: 'rs_1', summary: [], encrypted_content: 'gAAAA-encrypted' } },
    { type: 'response.completed', response: { output: [] } },
  ]));
  const body = { input: [{ role: 'user', content: 'q' }, { type: 'reasoning', id: 'rs_1', summary: [] }, { type: 'function_call', call_id: 'c1', name: 'read', arguments: '{}' }] };
  assert.equal(restoreReasoning('responses', body), 1);
  assert.equal(body.input[1].encrypted_content, 'gAAAA-encrypted');
});

for (const [family, url, model] of [['deepseek', 'https://api.deepseek.com/chat/completions', 'deepseek-reasoner'], ['qwen', 'https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions', 'qwen3-max'], ['glm', 'https://open.bigmodel.cn/api/paas/v4/chat/completions', 'glm-4.6']]) {
  test(`${family}: reasoning_content replayed on the tool-call turn`, () => {
    assert.equal(replayFamily(url, { model }), family);
    record(family, sse([
      { choices: [{ index: 0, delta: { role: 'assistant', reasoning_content: '先看文件，' } }] },
      { choices: [{ index: 0, delta: { reasoning_content: '再回答。' } }] },
      { choices: [{ index: 0, delta: { tool_calls: [{ index: 0, id: 'call_9', type: 'function', function: { name: 'read', arguments: '{}' } }] }, finish_reason: 'tool_calls' }] },
    ]));
    const body = { model, messages: [{ role: 'user', content: 'q' }, { role: 'assistant', content: '', tool_calls: [{ id: 'call_9', type: 'function', function: { name: 'read', arguments: '{}' } }] }] };
    assert.equal(restoreReasoning(family, body), 1);
    assert.equal(body.messages[1].reasoning_content, '先看文件，再回答。');
    assert.equal(restoreReasoning(family, body), 0, 'present reasoning is left alone');
  });
}

test('Ollama: OpenAI-compatible `reasoning` and native NDJSON `thinking` keep their own field', () => {
  record('ollama', sse([{ choices: [{ index: 0, delta: { reasoning: 'hmm ' } }] }, { choices: [{ index: 0, delta: { content: 'Answer A' }, finish_reason: 'stop' }] }]));
  const a = { messages: [{ role: 'assistant', content: 'Answer A' }] };
  assert.equal(restoreReasoning('ollama', a), 1);
  assert.equal(a.messages[0].reasoning, 'hmm ');
  const r = new ReplyRecorder('ollama');
  r.pushSse('{"message":{"role":"assistant","thinking":"step 1"}}\n{"message":{"role":"assistant","content":"Answer B"}}\n{"done":true}');
  r.commit();
  const b = { messages: [{ role: 'assistant', content: 'Answer B' }] };
  assert.equal(restoreReasoning('ollama', b), 1);
  assert.equal(b.messages[0].thinking, 'step 1');
});

test('generic OpenAI-compatible routes never receive invented reasoning fields', () => {
  record('chat', sse([{ choices: [{ index: 0, delta: { reasoning_content: 'x', content: 'Hello' }, finish_reason: 'stop' }] }]));
  const body = { messages: [{ role: 'assistant', content: 'Hello' }] };
  assert.equal(restoreReasoning('chat', body), 0);
  assert.equal(body.messages[0].reasoning_content, undefined);
});

test('fetch wrapper: records from a streamed reply and restores into the next request; third-party relays get no cache_control', async () => {
  const seen = [];
  const original = globalThis.fetch;
  globalThis.fetch = async (url, init) => {
    seen.push({ url: String(url), body: JSON.parse(init.body) });
    if (seen.length === 1) return new Response(sse([{ choices: [{ index: 0, delta: { reasoning_content: 'R', tool_calls: [{ index: 0, id: 'c1', type: 'function', function: { name: 'f', arguments: '{}' } }] }, finish_reason: 'tool_calls' }] }]), { headers: { 'content-type': 'text/event-stream' } });
    return new Response('{}', { headers: { 'content-type': 'application/json' } });
  };
  try {
    installReasoningReplayFetch();
    setNoCacheControlBases(['https://relay.example/anthropic']);
    const first = await fetch('https://api.deepseek.com/chat/completions', { method: 'POST', body: JSON.stringify({ model: 'deepseek-chat', messages: [] }) });
    await first.text();
    await new Promise(r => setTimeout(r, 20));
    await fetch('https://api.deepseek.com/chat/completions', { method: 'POST', body: JSON.stringify({ model: 'deepseek-chat', messages: [{ role: 'assistant', content: '', tool_calls: [{ id: 'c1', type: 'function', function: { name: 'f', arguments: '{}' } }] }] }) });
    assert.equal(seen[1].body.messages[0].reasoning_content, 'R');
    await fetch('https://relay.example/anthropic/v1/messages', { method: 'POST', body: JSON.stringify({ system: 'S', messages: [] }) });
    assert.equal(JSON.stringify(seen[2].body).includes('cache_control'), false);
    assert.ok(replayStats.byFamily.deepseek.restored >= 1);
  } finally { globalThis.fetch = original; }
});
