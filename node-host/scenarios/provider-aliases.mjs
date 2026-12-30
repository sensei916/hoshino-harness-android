// 288: All-model fast-layer tests (protocol-first, zero name-regex lock-in, Anthropic, Gemini, Domestic OpenAI-compat,
// arbitrary custom relay aliases, and 400/422 strip-retry-remember degradation).

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { adaptModelReasoning, applyAnthropicCacheBreakpoints, gradeImageDetailWithUndo,
  isCleanPhoneContinuation, modelFastStats, resetModelFastState } from '../dist/plugins/android-api/model-fast.js';
import { sanitizeAnthropicBody } from '../dist/plugins/android-api/anthropic-compat.js';
import { hostedFetch, resetLearnedSearch, setHostedSearchRoutes } from '../dist/plugins/android-api/hosted-search.js';
import { scopedWireCapacity } from '../dist/plugins/android-api/wire-capacity.js';

export const listen = async server => { server.listen(0, '127.0.0.1'); await once(server, 'listening'); return server.address().port; };

const responsesPhoneTools = [
  { type: 'function', name: 'phone_observe', parameters: { type: 'object', properties: {} } },
  { type: 'function', name: 'phone_do_steps', parameters: { type: 'object', properties: {} } },
];
export const chatPhoneTools = [
  { type: 'function', function: { name: 'phone_observe', parameters: { type: 'object', properties: {} } } },
  { type: 'function', function: { name: 'phone_do_steps', parameters: { type: 'object', properties: {} } } },
  { type: 'function', function: { name: 'phone_view', parameters: { type: 'object', properties: {} } } },
];
const anthropicPhoneTools = [
  { name: 'phone_observe', description: 'obs', input_schema: { type: 'object', properties: {} } },
  { name: 'phone_do_steps', description: 'steps', input_schema: { type: 'object', properties: {} } },
];
export const geminiPhoneTools = [{
  functionDeclarations: [
    { name: 'phone_observe', description: 'obs', parameters: { type: 'object', properties: {} } },
    { name: 'phone_do_steps', description: 'steps', parameters: { type: 'object', properties: {} } },
    { name: 'phone_view', description: 'view', parameters: { type: 'object', properties: {} } },
  ],
}];

export const richUpdateScreen = [
  '{"ok":true,"completed":true,"results":[{"i":0,"step":"tap e5","ok":true}],"effect":"done","tree_blind":false,"actionable_nodes":12,"unchanged_actions":0,"observation_id":"obs-2"}',
  'screen com.tencent.mm update: +3 -1 ~2, 9 unchanged (refs still valid)',
  '+ e21 input "搜索" @500,120 input focused',
  '+ e22 btn "联系人" @200,260 click',
  '+ e23 btn "聊天记录" @500,260 click',
].join('\n');

export const sparseOcrScreen = '{"ok":true,"ocr":true,"actionable_nodes":1,"observation_id":"obs-ocr"}\nscreen com.game 1080x2400 · 1 items · ocr\ne1 text "开始游戏" @500,800';
export const recoveryScreen = '{"ok":true,"effect":"no_effect","unchanged_actions":1}\nscreen com.tencent.mm unchanged (10 items, refs still valid)';

// ============================================================================
// 1. Alias GPT (arbitrary custom relay model names via Responses AND Chat)
// ============================================================================
test('alias GPT via custom Responses & Chat relays triggers full fast layer without gpt-/oN name regex', async t => {
  resetModelFastState();
  resetLearnedSearch();
  const seenResponses = [];
  const seenChat = [];

  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw);
    if (req.url === '/custom-r/v1/responses') {
      seenResponses.push(body);
      const id = `resp_alias_${seenResponses.length}`;
      const callItem = { type: 'function_call', id: `fc_${seenResponses.length}`, call_id: `call_${seenResponses.length}`, name: 'phone_do_steps', arguments: '{"steps":[{"action":"back"}]}' };
      res.writeHead(200, { 'Content-Type': 'text/event-stream' });
      res.write(`data: ${JSON.stringify({ type: 'response.created', response: { id, status: 'in_progress', output: [] } })}\n\n`);
      res.write(`data: ${JSON.stringify({ type: 'response.output_item.done', output_index: 0, item: callItem })}\n\n`);
      res.write(`data: ${JSON.stringify({ type: 'response.completed', response: { id, status: 'completed', output: [callItem] } })}\n\n`);
      res.end('data: [DONE]\n\n');
      return;
    }
    if (req.url === '/custom-c/v1/chat/completions') {
      seenChat.push(body);
      res.writeHead(200, { 'Content-Type': 'text/event-stream' });
      res.end('data: {"id":"c1","choices":[{"index":0,"delta":{"content":"done"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n');
      return;
    }
    res.writeHead(404).end();
  });
  const port = await listen(server);
  t.after(() => server.close());

  setHostedSearchRoutes([
    { route: 'alias-r', provider: 'alias-r', kind: 'responses', base: `http://127.0.0.1:${port}/custom-r/v1`, models: { 'corp/fast-agent-x': { mode: 'auto' } } },
    { route: 'alias-c', provider: 'alias-c', kind: 'chat', base: `http://127.0.0.1:${port}/custom-c/v1`, models: { 'my-super-alias': { mode: 'auto' } } },
  ]);

  // --- Responses route with completely arbitrary alias `corp/fast-agent-x` ---
  const rStep1 = {
    model: 'corp/fast-agent-x',
    stream: true,
    store: false,
    tools: responsesPhoneTools,
    reasoning: { effort: 'high', summary: 'auto' },
    input: [
      { role: 'developer', content: 'S'.repeat(4000) },
      { role: 'user', content: [{ type: 'input_text', text: '打开微信' }] },
    ],
  };
  const res1 = await scopedWireCapacity({ provider: 'alias-r', model: 'corp/fast-agent-x', sessionId: 's-alias-r' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/custom-r/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer k1' }, body: JSON.stringify(rStep1) }));
  assert.equal(res1.status, 200); await res1.text();
  assert.deepEqual(seenResponses[0].reasoning, { effort: 'high', summary: 'auto' }, 'Step 1 keeps full planning effort');
  assert.equal(seenResponses[0].store, true, 'Responses alias enables delta chaining store');
  assert.equal(seenResponses[0].tools.some(x => x.type === 'web_search'), false, 'phone-only alias skips hosted search');

  const rStep2 = {
    ...rStep1,
    input: [
      ...rStep1.input,
      { type: 'function_call', id: 'fc_1', call_id: 'call_1', name: 'phone_do_steps', arguments: '{}' },
      {
        type: 'function_call_output',
        call_id: 'call_1',
        output: [
          { type: 'input_text', text: richUpdateScreen },
          { type: 'input_image', detail: 'auto', image_url: 'data:image/jpeg;base64,AAA' },
        ],
      },
    ],
  };
  const res2 = await scopedWireCapacity({ provider: 'alias-r', model: 'corp/fast-agent-x', sessionId: 's-alias-r' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/custom-r/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer k1' }, body: JSON.stringify(rStep2) }));
  assert.equal(res2.status, 200); await res2.text();
  assert.deepEqual(seenResponses[1].reasoning, { effort: 'low' }, 'Alias on Responses steps down reasoning & strips summary');
  assert.equal(seenResponses[1].previous_response_id, 'resp_alias_1', 'Alias on Responses chains previous_response_id');
  assert.equal(seenResponses[1].input.length, 1, 'Chained alias sends only delta output');
  assert.equal(seenResponses[1].input[0].output[1].detail, 'low', 'Alias on Responses grades rich-tree image detail to low');

  // --- Chat route with completely arbitrary alias `my-super-alias` + pi-ai real carrier image message ---
  const cStep2 = {
    model: 'my-super-alias',
    stream: true,
    reasoning_effort: 'high',
    tools: chatPhoneTools,
    messages: [
      { role: 'user', content: '打开微信' },
      { role: 'assistant', tool_calls: [{ id: 'tc1', type: 'function', function: { name: 'phone_view', arguments: '{}' } }] },
      { role: 'tool', tool_call_id: 'tc1', content: richUpdateScreen },
      { role: 'user', content: [{ type: 'text', text: 'Attached image(s) from tool result:' }, { type: 'image_url', image_url: { url: 'data:image/jpeg;base64,BBB' } }] },
    ],
  };
  const resC = await scopedWireCapacity({ provider: 'alias-c', model: 'my-super-alias', sessionId: 's-alias-c' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/custom-c/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer k2' }, body: JSON.stringify(cStep2) }));
  assert.equal(resC.status, 200); await resC.text();
  assert.equal(seenChat[0].reasoning_effort, 'low', 'Alias on Chat steps down reasoning_effort even with pi-ai image carrier');
  assert.match(seenChat[0].prompt_cache_key ?? '', /^hh_[0-9a-f]{48}$/, 'Alias on Chat gets deterministic prompt_cache_key');
  assert.equal(seenChat[0].messages[3].content[1].image_url.detail, 'low', 'pi-ai carrier image paired with rich tree gets detail=low');
  assert.equal(seenChat[0].web_search_options, undefined, 'Phone-only alias skips hosted search probe');

  // Sparse/OCR image in carrier must keep full reasoning and NOT downgrade detail to low!
  const sparseChat = structuredClone(cStep2);
  sparseChat.messages[2].content = sparseOcrScreen;
  assert.equal(isCleanPhoneContinuation('chat', sparseChat), false, 'Sparse OCR screen stays in full reasoning mode');
  assert.equal(gradeImageDetailWithUndo('chat', sparseChat).changed, 0, 'Sparse OCR image keeps full vision detail');
});

// ============================================================================
// 2. Anthropic Claude (cache_control breakpoints + thinking budget grading + relay 400 fallback)
// ============================================================================
test('Anthropic Claude: <=4 cache_control breakpoints, thinking budget step-down & recovery, and third-party relay learning', async t => {
  resetModelFastState();
  resetLearnedSearch();

  // Unit check: sanitizeAnthropicBody preserves tool cache_control (plain ephemeral without ttl).
  const sanitized = sanitizeAnthropicBody({
    tools: [{ name: 'phone_observe', eager_input_streaming: true, strict: true, cache_control: { type: 'ephemeral', ttl: '1h' }, input_schema: {} }],
    thinking: { type: 'adaptive' },
    output_config: { effort: 'low' },
    max_tokens: 8192,
    messages: [{ role: 'user', content: 'hi' }],
  });
  assert.deepEqual(sanitized.tools[0].cache_control, { type: 'ephemeral' });
  assert.equal(sanitized.tools[0].eager_input_streaming, undefined);
  assert.deepEqual(sanitized.thinking, { type: 'enabled', budget_tokens: 1024 });

  // Unit check: <=4 breakpoints across tools + system + previous user anchor + current tail.
  const multiTurn = {
    model: 'my-claude-alias',
    tools: anthropicPhoneTools.map(x => ({ ...x })),
    system: [{ type: 'text', text: 'System prompt' }],
    thinking: { type: 'enabled', budget_tokens: 3072 },
    messages: [
      { role: 'user', content: [{ type: 'text', text: '打开微信' }] },
      { role: 'assistant', content: [{ type: 'thinking', thinking: 'plan', signature: 'sig1' }, { type: 'tool_use', id: 'tu1', name: 'phone_do_steps', input: {} }] },
      { role: 'user', content: [{ type: 'tool_result', tool_use_id: 'tu1', content: richUpdateScreen }] },
    ],
  };
  const cacheRes = applyAnthropicCacheBreakpoints(multiTurn, 'https://relay.invalid/v1/messages\u0000my-claude-alias', false);
  assert.equal(cacheRes.breakpoints, 4);
  assert.deepEqual(multiTurn.tools[1].cache_control, { type: 'ephemeral' });
  assert.deepEqual(multiTurn.system[0].cache_control, { type: 'ephemeral' });
  assert.deepEqual(multiTurn.messages[0].content[0].cache_control, { type: 'ephemeral' }, 'BP3 anchors previous user turn for exact hit');
  assert.deepEqual(multiTurn.messages[2].content[0].cache_control, { type: 'ephemeral' }, 'BP4 checkpoints current tail');

  // Budget thinking WITH signed thinking block in current turn -> downgrade 3072 -> 1024 (keeps signed chain intact!).
  const mutSigned = adaptModelReasoning('anthropic', multiTurn, 'https://relay.invalid/v1/messages\u0000my-claude-alias');
  assert.equal(mutSigned.changed, true);
  assert.deepEqual(multiTurn.thinking, { type: 'enabled', budget_tokens: 1024 });

  // Recovery step (no_effect) -> restores/keeps full 3072!
  const recoveryAnth = structuredClone(multiTurn);
  recoveryAnth.thinking = { type: 'enabled', budget_tokens: 3072 };
  recoveryAnth.messages[2].content[0].content = recoveryScreen;
  assert.equal(adaptModelReasoning('anthropic', recoveryAnth).changed, false);
  assert.equal(recoveryAnth.thinking.budget_tokens, 3072);

  // Adaptive thinking -> steps down output_config.effort high -> low!
  const adaptiveAnth = structuredClone(multiTurn);
  adaptiveAnth.thinking = { type: 'adaptive', display: 'summarized' };
  adaptiveAnth.output_config = { effort: 'high' };
  assert.equal(adaptModelReasoning('anthropic', adaptiveAnth).changed, true);
  assert.equal(adaptiveAnth.output_config.effort, 'low');

  // Budget thinking WITHOUT prior signed thinking block in current turn -> disables thinking completely!
  const noThinkingTurn = {
    model: 'my-claude-alias',
    tools: anthropicPhoneTools,
    thinking: { type: 'enabled', budget_tokens: 2048 },
    messages: [
      { role: 'user', content: '打开设置' },
      { role: 'assistant', content: [{ type: 'tool_use', id: 'tu2', name: 'phone_do_steps', input: {} }] },
      { role: 'user', content: [{ type: 'tool_result', tool_use_id: 'tu2', content: richUpdateScreen }] },
    ],
  };
  assert.equal(adaptModelReasoning('anthropic', noThinkingTurn).changed, true);
  assert.deepEqual(noThinkingTurn.thinking, { type: 'disabled' });

  // End-to-end third-party Anthropic relay rejecting cache_control -> strips, retries, remembers (1 RTT on 2nd call)!
  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push(body);
    if (raw.includes('"cache_control"')) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unknown field: cache_control' } }));
      return;
    }
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    res.end('event: message_start\ndata: {"type":"message_start","message":{"id":"m1","content":[]}}\n\nevent: message_stop\ndata: {"type":"message_stop"}\n\n');
  });
  const port = await listen(server); t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'anth-relay', provider: 'anth-relay', kind: 'anthropic', base: `http://127.0.0.1:${port}`, models: { 'my-claude-alias': { mode: 'auto' } } }]);

  const wirePayload = {
    model: 'my-claude-alias',
    stream: true,
    max_tokens: 4096,
    system: 'Static system',
    tools: anthropicPhoneTools,
    thinking: { type: 'enabled', budget_tokens: 3072 },
    messages: multiTurn.messages,
  };
  const r1 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/messages`, { method: 'POST', headers: { 'x-api-key': 'sk-ant' }, body: JSON.stringify(wirePayload) });
  assert.equal(r1.status, 200); await r1.text();
  assert.equal(seen.length, 2, 'First request probes cache_control, strips on 400, and retries');
  assert.ok(JSON.stringify(seen[0]).includes('"cache_control"'));
  assert.equal(JSON.stringify(seen[1]).includes('"cache_control"'), false);
  assert.equal(seen[1].thinking.budget_tokens, 1024, 'Thinking budget downgrade survives cache_control fallback');
  assert.equal(modelFastStats.anthropicCacheFallbacks, 1);

  // Second request goes straight through in 1 RTT without cache_control!
  const before = seen.length;
  const r2 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/messages`, { method: 'POST', headers: { 'x-api-key': 'sk-ant' }, body: JSON.stringify(wirePayload) });
  assert.equal(r2.status, 200); await r2.text();
  assert.equal(seen.length - before, 1, 'Learned noAnthropicCache avoids repeat 400');
  assert.equal(JSON.stringify(seen.at(-1)).includes('"cache_control"'), false);
});
