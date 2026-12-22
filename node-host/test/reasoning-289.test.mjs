import { test } from 'node:test';
import assert from 'node:assert/strict';
import { compactPhoneHistory, PHONE_HISTORY_FOLDED } from '../dist/plugins/hoshino-stability/core.js';
import { installHostedSearchFetch, rewriteRequest, setHostedSearchRoutes } from '../dist/plugins/android-api/hosted-search.js';
import { adaptModelReasoning, adaptGeminiThinking, isReasoningRejection, isExplicitReasoningFieldRejection, alignGeminiImplicitCachePrefix, applyAnthropicCacheBreakpoints } from '../dist/plugins/android-api/model-fast.js';
import { installReasoningReplayFetch, scopedReasoningStream, ReplyRecorder, restoreReasoning } from '../dist/plugins/android-api/reasoning-replay.js';

const tools = [{ type: 'function', function: { name: 'phone_do_steps', parameters: { type: 'object' } } }];
const call = n => ({ id: 'call_' + n, type: 'function', function: { name: 'phone_do_steps', arguments: '{}' } });
const screen = n => JSON.stringify({ ok: true, effect: n === 6 ? 'no_effect' : 'done' }) +
  '\nscreen mock 1080x2400\n' + 'e1 btn "next" @100,120 click\n'.repeat(20);
const reason = n => ' 前段\n' + n + ' 后段 ';
const missing = "The 'reasoning_content' in the thinking mode must be passed back to the API.";

test('DeepSeek thinking survives folded phone history and recovery through the real fetch wrappers', async t => {
  const original = globalThis.fetch;
  t.after(() => { globalThis.fetch = original; });
  const base = 'https://relay.invalid/v1';
  setHostedSearchRoutes([{ route: 'relay', provider: 'relay', kind: 'chat', base, models: {} }]);
  const seen = [];
  globalThis.fetch = async (_, init) => {
    const body = JSON.parse(init.body);
    seen.push(body);
    const history = body.messages.filter(m => m.role === 'assistant' && m.tool_calls?.length);
    const thinking = body.thinking?.type !== 'disabled' && body.enable_thinking !== false;
    if (thinking && history.some(m => !m.reasoning_content)) {
      return Response.json({ error: { message: missing } }, { status: 400 });
    }
    const n = history.length + 1;
    const frame = (delta, finish_reason = null) => 'data: ' + JSON.stringify({ choices: [{ index: 0, delta, finish_reason }] }) + '\n\n';
    const prefix = thinking ? frame({ reasoning_content: ' 前段\n' }) + frame({ reasoning_content: n + ' 后段 ' }) : '';
    return new Response(prefix + frame({ tool_calls: [{ index: 0, ...call(n) }] }, 'tool_calls') + 'data: [DONE]\n\n',
      { headers: { 'content-type': 'text/event-stream' } });
  };
  installHostedSearchFetch();
  installReasoningReplayFetch();
  for (const model of ['deepseek-reasoner', 'custom-alias']) {
    await t.test(model, async () => {
      seen.length = 0;
      const history = [{ role: 'user', content: '打开应用搜索' }];
      const stream = scopedReasoningStream({ sessionId: model, provider: 'relay', model }, async function* () {
        for (let i = 0; i <= 10; i++) {
          const { messages, folded } = compactPhoneHistory(history);
          if (i === 10) assert.equal(folded, 8);
          const body = { model, tools, stream: true, messages };
          if (model === 'deepseek-reasoner') Object.assign(body, { thinking: { type: 'enabled' }, reasoning_effort: 'high' });
          const response = await fetch(base + '/chat/completions', { method: 'POST', body: JSON.stringify(body) });
          const data = await response.text();
          assert.equal(response.status, 200, 'request ' + (i + 1) + (response.ok ? '' : ' ' + data));
          // Rebuild only the tool calls as an adapter without replay metadata would.
          history.push({ role: 'assistant', content: null, tool_calls: [call(i + 1)] },
            { role: 'tool', tool_call_id: call(i + 1).id, content: [{ type: 'text', text: screen(i + 1) }] });
          yield i;
        }
      });
      for await (const _ of stream) { /* drain each SSE reply before the next tool result */ }
      assert.equal(seen.length, 11);
      assert.ok(JSON.stringify(seen.at(-1)).includes(PHONE_HISTORY_FOLDED));
      for (const [i, body] of seen.entries()) {
        const assistants = body.messages.filter(m => m.role === 'assistant');
        assert.deepEqual(assistants.map(m => m.reasoning_content), Array.from({ length: i }, (_, j) => reason(j + 1)));
      }
      if (model === 'deepseek-reasoner') {
        assert.equal(seen[1].reasoning_effort, 'low');
        assert.equal(seen[6].reasoning_effort, 'high');
      }
    });
  }
});

test('Chat aliases replay each original field separately by tool id, preserving existing values', () => {
  const recorder = new ReplyRecorder('chat');
  for (const delta of [{ reasoning_content: ' A', reasoning: 'B' }, { reasoning_content: 'C ', reasoning: ' D', tool_calls: [call(1)] }])
    recorder.absorb({ choices: [{ delta }] });
  recorder.commit();
  const assistant = { role: 'assistant', tool_calls: [call(1)] };
  const body = { messages: [assistant] };
  restoreReasoning('chat', body);
  assert.equal(assistant.reasoning_content, ' AC ');
  assert.equal(assistant.reasoning, 'B D');
  assistant.reasoning = 'existing';
  delete assistant.reasoning_content;
  restoreReasoning('chat', body);
  assert.equal(assistant.reasoning, 'existing');
  assert.equal(assistant.reasoning_content, ' AC ');
});

test('a history error cannot teach the relay to strip thinking controls', () => {
  assert.equal(isReasoningRejection(400, missing, ['reasoning_effort']), false);
  assert.equal(isExplicitReasoningFieldRejection(400, 'Invalid request: ' + missing, 'thinking'), false);
});

test('Chat thinking controls stay enabled for tool turns including pi-ai image carriers', () => {
  const messages = [
    { role: 'user', content: '打开应用' },
    { role: 'assistant', tool_calls: [call(1)], reasoning: 'step 1' },
    { role: 'tool', tool_call_id: call(1).id, content: screen(1) },
    { role: 'user', content: [{ type: 'text', text: 'Attached image(s) from tool result:' }, { type: 'image_url' }] },
  ];
  for (const control of [{ enable_thinking: true }, { reasoning: { enabled: true } }, { chat_template_kwargs: { enable_thinking: true } }]) {
    const body = { tools, messages, ...structuredClone(control), reasoning_effort: 'high' };
    adaptModelReasoning('chat', body);
    assert.equal(body.reasoning_effort, 'low');
    assert.deepEqual(body, { tools, messages, ...control, reasoning_effort: 'low' });
  }
});

test('folding and protocol fast paths preserve signed and encrypted history', () => {
  const signed = { type: 'thinking', thinking: 'exact\n', signature: 'opaque+sig=' };
  const part = { functionCall: { name: 'phone_do_steps', args: {} }, thoughtSignature: 'opaque+part=' };
  const item = { type: 'reasoning', id: 'rs_1', summary: [], encrypted_content: 'opaque+cipher=' };
  const snapshots = Array.from({ length: 5 }, (_, i) => ({ role: 'tool', content: [{ type: 'text', text: screen(i) }] }));
  const { messages, folded } = compactPhoneHistory([{ role: 'assistant', content: structuredClone([signed, part, item]) }, ...snapshots]);
  assert.equal(folded, 4);
  const [block, geminiPart, reasoning] = messages[0].content;
  const output = messages[1].content[0].text;
  const anthropic = rewriteRequest({ kind: 'anthropic' }, { tools: [{ name: 'phone_do_steps' }],
    thinking: { type: 'enabled', budget_tokens: 4096 }, messages: [
      { role: 'assistant', content: [block, { type: 'tool_use', id: 't', name: 'phone_do_steps' }] },
      { role: 'user', content: [{ type: 'tool_result', tool_use_id: 't', content: output }] },
    ] }).body;
  applyAnthropicCacheBreakpoints(anthropic, undefined, false);
  assert.ok(adaptModelReasoning('anthropic', anthropic).changed);
  assert.equal(anthropic.thinking.budget_tokens, 1024);
  assert.deepEqual(anthropic.messages[0].content[0], signed);
  const gemini = { tools: [{ functionDeclarations: [{ name: 'phone_do_steps' }] }],
    generationConfig: { thinkingConfig: { thinkingBudget: 8192 } }, contents: [
      { role: 'model', parts: [geminiPart] },
      { role: 'user', parts: [{ functionResponse: { name: 'phone_do_steps', response: { output } } }] },
    ] };
  alignGeminiImplicitCachePrefix(gemini);
  assert.ok(adaptGeminiThinking(undefined, gemini, 'alias').changed);
  assert.deepEqual(gemini.contents[0].parts[0], part);
  const responses = rewriteRequest({ kind: 'responses' }, { tools: [{ type: 'function', name: 'phone_do_steps' }],
    reasoning: { effort: 'high', summary: 'auto' }, input: [reasoning,
      { type: 'function_call', call_id: 't', name: 'phone_do_steps' },
      { type: 'function_call_output', call_id: 't', output },
    ] }).body;
  assert.ok(adaptModelReasoning('responses', responses).changed);
  assert.deepEqual(responses.input[0], item);
});
