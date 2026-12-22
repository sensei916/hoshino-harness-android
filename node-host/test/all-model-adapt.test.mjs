// 288: All-model fast-layer tests (protocol-first, zero name-regex lock-in, Anthropic, Gemini, Domestic OpenAI-compat,
// arbitrary custom relay aliases, and 400/422 strip-retry-remember degradation).
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { once } from 'node:events';
import { spawn } from 'node:child_process';
import { mkdtemp, mkdir, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import {
  adaptGeminiThinking,
  adaptModelReasoning,
  alignGeminiImplicitCachePrefix,
  applyAnthropicCacheBreakpoints,
  getRouteCapability,
  gradeGeminiMediaResolution,
  gradeImageDetailWithUndo,
  isCleanPhoneContinuation,
  modelFastStats,
  resetModelFastState,
} from '../dist/plugins/android-api/model-fast.js';
import { sanitizeAnthropicBody } from '../dist/plugins/android-api/anthropic-compat.js';
import { hostedFetch, resetLearnedSearch, setHostedSearchRoutes } from '../dist/plugins/android-api/hosted-search.js';
import { geminiFetch } from '../dist/plugins/android-api/gemini-fetch.js';
import { scopedWireCapacity } from '../dist/plugins/android-api/wire-capacity.js';
import { buildProviderRoutes } from '../dist/plugins/android-api/routes.js';
import { createMockLlm } from '../../tools/mock-llm/server.mjs';

const listen = async server => { server.listen(0, '127.0.0.1'); await once(server, 'listening'); return server.address().port; };

const responsesPhoneTools = [
  { type: 'function', name: 'phone_observe', parameters: { type: 'object', properties: {} } },
  { type: 'function', name: 'phone_do_steps', parameters: { type: 'object', properties: {} } },
];
const chatPhoneTools = [
  { type: 'function', function: { name: 'phone_observe', parameters: { type: 'object', properties: {} } } },
  { type: 'function', function: { name: 'phone_do_steps', parameters: { type: 'object', properties: {} } } },
  { type: 'function', function: { name: 'phone_view', parameters: { type: 'object', properties: {} } } },
];
const anthropicPhoneTools = [
  { name: 'phone_observe', description: 'obs', input_schema: { type: 'object', properties: {} } },
  { name: 'phone_do_steps', description: 'steps', input_schema: { type: 'object', properties: {} } },
];
const geminiPhoneTools = [{
  functionDeclarations: [
    { name: 'phone_observe', description: 'obs', parameters: { type: 'object', properties: {} } },
    { name: 'phone_do_steps', description: 'steps', parameters: { type: 'object', properties: {} } },
    { name: 'phone_view', description: 'view', parameters: { type: 'object', properties: {} } },
  ],
}];

const richUpdateScreen = [
  '{"ok":true,"completed":true,"results":[{"i":0,"step":"tap e5","ok":true}],"effect":"done","tree_blind":false,"actionable_nodes":12,"unchanged_actions":0,"observation_id":"obs-2"}',
  'screen com.tencent.mm update: +3 -1 ~2, 9 unchanged (refs still valid)',
  '+ e21 input "搜索" @500,120 input focused',
  '+ e22 btn "联系人" @200,260 click',
  '+ e23 btn "聊天记录" @500,260 click',
].join('\n');

const sparseOcrScreen = '{"ok":true,"ocr":true,"actionable_nodes":1,"observation_id":"obs-ocr"}\nscreen com.game 1080x2400 · 1 items · ocr\ne1 text "开始游戏" @500,800';
const recoveryScreen = '{"ok":true,"effect":"no_effect","unchanged_actions":1}\nscreen com.tencent.mm unchanged (10 items, refs still valid)';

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

// ============================================================================
// 3. Gemini Native (thinkingBudget / thinkingLevel grading + implicit cache align + mediaResolution + 400 learning)
// ============================================================================
test('Gemini Native: thinkingBudget/thinkingLevel grading, static-first implicit cache alignment, mediaResolution & 400 learning', async t => {
  resetModelFastState();

  // 3a. Implicit cache alignment: volatile hints lifted out of systemInstruction, dynamic time parts moved after static parts.
  const gemBody = {
    systemInstruction: {
      parts: [{
        text: 'You are Hoshino.\n\nStart independent delegations with `fork_agent` or `subagent` together in one assistant message and continue useful work while they run. When only waiting for their results remains, end your turn instead of sleeping or polling; the next result starts a new turn.\n\nStay concise.',
      }],
    },
    tools: geminiPhoneTools,
    contents: [
      {
        role: 'user',
        parts: [
          { text: 'Time sampled while preparing turn 1, step 1: 2026-12-22T10:00:00+00:00[UTC]' },
          { text: '打开淘宝搜耳机' },
        ],
      },
      { role: 'model', parts: [{ functionCall: { name: 'phone_do_steps', args: {} } }] },
      {
        role: 'user',
        parts: [{
          functionResponse: {
            name: 'phone_do_steps',
            response: { output: richUpdateScreen },
            parts: [{ inlineData: { mimeType: 'image/jpeg', data: 'AAA' } }],
          },
        }],
      },
    ],
    generationConfig: {
      maxOutputTokens: 8192,
      thinkingConfig: { includeThoughts: true, thinkingBudget: 8192 },
    },
  };
  assert.equal(alignGeminiImplicitCachePrefix(gemBody), true);
  assert.equal(gemBody.systemInstruction.parts[0].text, 'You are Hoshino.\n\nStay concise.');
  assert.equal(gemBody.contents[0].parts[0].text, '打开淘宝搜耳机', 'Static user request stays before dynamic time snapshot');
  assert.match(gemBody.contents[0].parts.at(-1).text, /^Time sampled while preparing/, 'Dynamic time snapshot placed last');

  // 3b. thinkingBudget grading: explicit 2.5-pro -> 256; arbitrary alias -> safe 512; Gemini 3 thinkingLevel HIGH -> LOW; recovery keeps full.
  const proCopy = structuredClone(gemBody);
  assert.equal(adaptGeminiThinking('r-pro', proCopy, 'gemini-2.5-pro').changed, true);
  assert.equal(proCopy.generationConfig.thinkingConfig.thinkingBudget, 256);

  const aliasCopy = structuredClone(gemBody);
  assert.equal(adaptGeminiThinking('r-alias', aliasCopy, 'my-gemini-alias').changed, true);
  assert.equal(aliasCopy.generationConfig.thinkingConfig.thinkingBudget, 512, 'Unknown Gemini alias uses universal >=512 floor');

  const g3Copy = structuredClone(gemBody);
  g3Copy.generationConfig.thinkingConfig = { includeThoughts: true, thinkingLevel: 'HIGH' };
  assert.equal(adaptGeminiThinking('r-g3', g3Copy, 'gemini-3-pro-preview').changed, true);
  assert.equal(g3Copy.generationConfig.thinkingConfig.thinkingLevel, 'LOW');

  const recCopy = structuredClone(gemBody);
  recCopy.contents[2].parts[0].functionResponse.response.output = recoveryScreen;
  assert.equal(adaptGeminiThinking('r-rec', recCopy, 'gemini-2.5-pro').changed, false);
  assert.equal(recCopy.generationConfig.thinkingConfig.thinkingBudget, 8192, 'Recovery step preserves full thinkingBudget');

  // 3c. mediaResolution grading: rich-tree inline image -> MEDIA_RESOLUTION_LOW; sparse/OCR or user photo -> untouched!
  const mediaCopy = structuredClone(gemBody);
  assert.equal(gradeGeminiMediaResolution('r-media', mediaCopy), true);
  assert.equal(mediaCopy.generationConfig.mediaResolution, 'MEDIA_RESOLUTION_LOW');
  const sparseMedia = structuredClone(gemBody);
  sparseMedia.contents[2].parts[0].functionResponse.response.output = sparseOcrScreen;
  assert.equal(gradeGeminiMediaResolution('r-media2', sparseMedia), false);

  // 3d. End-to-end Gemini custom relay: response-observed thinking on unnamed alias + 400 fallback for mediaResolution & low budget!
  resetModelFastState();
  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push({ url: req.url, body });
    if (body.generationConfig?.mediaResolution) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unknown name "mediaResolution" in generationConfig' } }));
      return;
    }
    if (body.generationConfig?.thinkingConfig?.thinkingBudget === 256) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'thinkingBudget must be >= 512' } }));
      return;
    }
    const chunk = {
      candidates: [{ content: { role: 'model', parts: [{ thought: true, text: 'hmm' }, { text: 'ok' }] }, finishReason: 'STOP' }],
      usageMetadata: { promptTokenCount: 100, candidatesTokenCount: 20, thoughtsTokenCount: 180, totalTokenCount: 300 },
    };
    res.writeHead(200, { 'Content-Type': 'text/event-stream' }).end(`data: ${JSON.stringify(chunk)}\n\n`);
  });
  const port = await listen(server); t.after(() => server.close());

  // Unnamed alias without thinkingConfig on Step 1 -> stream observer detects thoughtsTokenCount=180!
  const step1Unnamed = {
    tools: geminiPhoneTools,
    contents: [{ role: 'user', parts: [{ text: '打开微信' }] }],
    generationConfig: { maxOutputTokens: 8192 },
  };
  const g1 = await geminiFetch(fetch, `http://127.0.0.1:${port}/relay/v1beta/models/my-unnamed-gemini:streamGenerateContent?alt=sse`, {
    method: 'POST', headers: { 'x-goog-api-key': 'gk-test' }, body: JSON.stringify(step1Unnamed),
  });
  assert.equal(g1.status, 200); await g1.text();
  const unnamedKey = `http://127.0.0.1:${port}/relay/v1beta/models/my-unnamed-gemini\u0000my-unnamed-gemini`;
  assert.equal(getRouteCapability(unnamedKey)?.observedReasoning, true, 'Observed thinking from unnamed Gemini alias response');

  // Step 2 on that unnamed alias: automatically probes thinkingBudget=512 AND strips rejected mediaResolution + remembers!
  const step2Unnamed = {
    tools: geminiPhoneTools,
    contents: gemBody.contents,
    generationConfig: { maxOutputTokens: 8192 },
  };
  const g2 = await geminiFetch(fetch, `http://127.0.0.1:${port}/relay/v1beta/models/my-unnamed-gemini:streamGenerateContent?alt=sse`, {
    method: 'POST', headers: { 'x-goog-api-key': 'gk-test' }, body: JSON.stringify(step2Unnamed),
  });
  assert.equal(g2.status, 200); await g2.text();
  assert.equal(seen.at(-2).body.generationConfig.mediaResolution, 'MEDIA_RESOLUTION_LOW');
  assert.equal(seen.at(-1).body.generationConfig.mediaResolution, undefined, 'Rejected mediaResolution stripped and retried');
  assert.equal(seen.at(-1).body.generationConfig.thinkingConfig.thinkingBudget, 512, 'Observed alias probes thinkingBudget=512');

  // Step 3 goes straight through in 1 RTT (no repeat mediaResolution 400)!
  const before = seen.length;
  const g3 = await geminiFetch(fetch, `http://127.0.0.1:${port}/relay/v1beta/models/my-unnamed-gemini:streamGenerateContent?alt=sse`, {
    method: 'POST', headers: { 'x-goog-api-key': 'gk-test' }, body: JSON.stringify(step2Unnamed),
  });
  assert.equal(g3.status, 200); await g3.text();
  assert.equal(seen.length - before, 1, 'Learned noMediaResolution skips repeat 400');

  // Explicit 2.5-pro relay requiring budget >= 512: tries 256 -> 400 -> steps up to 512 & remembers!
  const beforePro = seen.length;
  const g4 = await geminiFetch(fetch, `http://127.0.0.1:${port}/relay/v1beta/models/gemini-2.5-pro:streamGenerateContent?alt=sse`, {
    method: 'POST', headers: { 'x-goog-api-key': 'gk-test' }, body: JSON.stringify({
      tools: geminiPhoneTools,
      contents: [gemBody.contents[0], gemBody.contents[1], { role: 'user', parts: [{ functionResponse: { name: 'phone_do_steps', response: { output: richUpdateScreen } } }] }],
      generationConfig: { maxOutputTokens: 8192, thinkingConfig: { includeThoughts: true, thinkingBudget: 8192 } },
    }),
  });
  assert.equal(g4.status, 200); await g4.text();
  assert.equal(seen[beforePro].body.generationConfig.thinkingConfig.thinkingBudget, 256);
  assert.equal(seen[beforePro + 1].body.generationConfig.thinkingConfig.thinkingBudget, 512, 'Steps up 256 -> 512 on budget floor 400');
});

// ============================================================================
// 4. OpenAI-compatible Domestic Models (DeepSeek / Qwen / GLM) & unnamed alias probe-and-learn
// ============================================================================
test('OpenAI-compatible domestic models (DeepSeek/Qwen/GLM) and unnamed alias probe-and-learn reasoning control', async t => {
  resetModelFastState();
  resetLearnedSearch();

  const baseMessages = [
    { role: 'user', content: '打开设置关掉蓝牙' },
    { role: 'assistant', tool_calls: [{ id: 'tc1', type: 'function', function: { name: 'phone_do_steps', arguments: '{}' } }] },
    { role: 'tool', tool_call_id: 'tc1', content: richUpdateScreen },
  ];

  // 4a. Direct wire field downgrades for Qwen (`enable_thinking`), GLM (`thinking`), DeepSeek (`thinking` + `reasoning_effort`).
  const qwenReq = { model: 'qwen3-235b', tools: chatPhoneTools, enable_thinking: true, messages: baseMessages };
  assert.equal(adaptModelReasoning('chat', qwenReq).changed, true);
  assert.equal(qwenReq.enable_thinking, false);

  const glmReq = { model: 'glm-4.6', tools: chatPhoneTools, thinking: { type: 'enabled', clear_thinking: false }, messages: baseMessages };
  assert.equal(adaptModelReasoning('chat', glmReq).changed, true);
  assert.deepEqual(glmReq.thinking, { type: 'disabled' });

  const dsReq = { model: 'deepseek-v3.2', tools: chatPhoneTools, thinking: { type: 'enabled' }, reasoning_effort: 'high', messages: baseMessages };
  assert.equal(adaptModelReasoning('chat', dsReq).changed, true);
  assert.deepEqual(dsReq.thinking, { type: 'disabled' });
  assert.equal(dsReq.reasoning_effort, 'low');

  // Recovery step restores Qwen / GLM / DeepSeek full thinking!
  const recoveryMsgs = [baseMessages[0], baseMessages[1], { role: 'tool', tool_call_id: 'tc1', content: recoveryScreen }];
  const qwenRec = { model: 'qwen3-235b', tools: chatPhoneTools, enable_thinking: true, messages: recoveryMsgs };
  assert.equal(adaptModelReasoning('chat', qwenRec).changed, false);
  assert.equal(qwenRec.enable_thinking, true);

  // 4b. Unnamed domestic alias (`my-cn-alias` on custom relay with NO reasoning metadata):
  //     Step 1 emits `reasoning_content` -> observed!
  //     Step 2 probes `thinking: {type:'disabled'}` -> relay rejects `thinking` with 400 -> auto-probes `enable_thinking: false` -> 200 OK (0 reasoning) -> CONFIRMED!
  //     Step 3 goes straight to `enable_thinking: false` in 1 RTT!
  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push(body);
    if (body.prompt_cache_key) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unknown parameter: prompt_cache_key' } }));
      return;
    }
    if (body.thinking !== undefined) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Extra inputs are not permitted: thinking' } }));
      return;
    }
    const suppressThinking = body.enable_thinking === false;
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    if (!suppressThinking) {
      res.write(`data: ${JSON.stringify({ id: 'c', choices: [{ index: 0, delta: { reasoning_content: '详细思考中...'.repeat(40) } }] })}\n\n`);
    }
    res.write(`data: ${JSON.stringify({ id: 'c', choices: [{ index: 0, delta: { content: 'ok' }, finish_reason: 'stop' }] })}\n\n`);
    res.end('data: [DONE]\n\n');
  });
  const port = await listen(server); t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'cn-relay', provider: 'cn-relay', kind: 'chat', base: `http://127.0.0.1:${port}/v1`, models: { 'my-cn-alias': { mode: 'off' } } }]);

  // Step 1 (planning): learns prompt_cache_key rejection AND observes `reasoning_content` in SSE stream!
  const s1 = await scopedWireCapacity({ provider: 'cn-relay', model: 'my-cn-alias', sessionId: 's-cn' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
      method: 'POST', headers: { Authorization: 'Bearer k-cn' },
      body: JSON.stringify({ model: 'my-cn-alias', stream: true, tools: chatPhoneTools, messages: [{ role: 'user', content: '打开设置' }] }),
    }));
  assert.equal(s1.status, 200); await s1.text();
  const routeKey = `http://127.0.0.1:${port}/v1/chat/completions\u0000my-cn-alias`;
  assert.equal(getRouteCapability(routeKey)?.observedReasoning, true);
  assert.equal(getRouteCapability(routeKey)?.observedReasoningField, 'reasoning_content');

  // Step 2 (mechanical continuation): probes `thinking` -> 400 -> auto-probes `enable_thinking: false` -> 200 (0 reasoning) -> confirmed!
  const beforeS2 = seen.length;
  const s2 = await scopedWireCapacity({ provider: 'cn-relay', model: 'my-cn-alias', sessionId: 's-cn' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
      method: 'POST', headers: { Authorization: 'Bearer k-cn' },
      body: JSON.stringify({ model: 'my-cn-alias', stream: true, tools: chatPhoneTools, messages: baseMessages }),
    }));
  assert.equal(s2.status, 200); await s2.text();
  assert.deepEqual(seen[beforeS2].thinking, { type: 'disabled' }, 'Step 2 first tries thinking:disabled for reasoning_content route');
  assert.equal(seen[beforeS2 + 1].thinking, undefined, 'Rejected thinking is stripped');
  assert.equal(seen[beforeS2 + 1].enable_thinking, false, 'Step 2 falls through to enable_thinking:false');
  assert.equal(getRouteCapability(routeKey)?.confirmedControl, 'enable_thinking', 'Confirmed enable_thinking after suppressed reasoning');

  // Step 3: straight to `enable_thinking: false` in 1 RTT!
  const beforeS3 = seen.length;
  const s3 = await scopedWireCapacity({ provider: 'cn-relay', model: 'my-cn-alias', sessionId: 's-cn' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
      method: 'POST', headers: { Authorization: 'Bearer k-cn' },
      body: JSON.stringify({ model: 'my-cn-alias', stream: true, tools: chatPhoneTools, messages: baseMessages }),
    }));
  assert.equal(s3.status, 200); await s3.text();
  assert.equal(seen.length - beforeS3, 1, 'Step 3 hits confirmed control in 1 RTT');
  assert.equal(seen.at(-1).enable_thinking, false);
  assert.equal(seen.at(-1).thinking, undefined);
  assert.equal(seen.at(-1).prompt_cache_key, undefined);
});

test('domestic silent no-op advancement & DeepSeek combo fallback (keep reasoning_effort=low when thinking:disabled refused)', async t => {
  resetModelFastState();
  resetLearnedSearch();
  const baseMessages = [
    { role: 'user', content: '打开淘宝' },
    { role: 'assistant', tool_calls: [{ id: 'tc1', type: 'function', function: { name: 'phone_do_steps', arguments: '{}' } }] },
    { role: 'tool', tool_call_id: 'tc1', content: richUpdateScreen },
  ];

  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push(body);
    if (body.model === 'deepseek-reasoner-relay' && body.thinking?.type === 'disabled') {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'thinking cannot be disabled for this model' } }));
      return;
    }
    // Silent no-op server for `silent-qwen-alias`: accepts `thinking:disabled` with 200 but STILL thinks heavily unless `enable_thinking:false` is set!
    const stillThinks = body.model === 'silent-qwen-alias' && body.enable_thinking !== false;
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    if (stillThinks) {
      res.write(`data: ${JSON.stringify({ id: 'c', choices: [{ index: 0, delta: { reasoning_content: '大量重复推理'.repeat(120) } }] })}\n\n`);
    }
    res.write(`data: ${JSON.stringify({ id: 'c', choices: [{ index: 0, delta: { content: 'ok' }, finish_reason: 'stop' }] })}\n\n`);
    res.end('data: [DONE]\n\n');
  });
  const port = await listen(server); t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'cn2', provider: 'cn2', kind: 'chat', base: `http://127.0.0.1:${port}/v1`, models: { 'silent-qwen-alias': { mode: 'off' }, 'deepseek-reasoner-relay': { mode: 'off' } } }]);

  // Part A: Silent no-op advancement on unnamed alias `silent-qwen-alias`
  const r1 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
    method: 'POST', headers: { Authorization: 'Bearer k' },
    body: JSON.stringify({ model: 'silent-qwen-alias', stream: true, tools: chatPhoneTools, messages: [{ role: 'user', content: '打开淘宝' }] }),
  });
  assert.equal(r1.status, 200); await r1.text();
  // Step 2 probes `thinking: {type:'disabled'}` -> 200 OK but still emits >400 chars reasoning_content -> marked no-op!
  const r2 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
    method: 'POST', headers: { Authorization: 'Bearer k' },
    body: JSON.stringify({ model: 'silent-qwen-alias', stream: true, tools: chatPhoneTools, messages: baseMessages }),
  });
  assert.equal(r2.status, 200); await r2.text();
  assert.deepEqual(seen.at(-1).thinking, { type: 'disabled' });
  // Step 3 advances to `enable_thinking: false` -> suppresses reasoning -> confirmed!
  const r3 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
    method: 'POST', headers: { Authorization: 'Bearer k' },
    body: JSON.stringify({ model: 'silent-qwen-alias', stream: true, tools: chatPhoneTools, messages: baseMessages }),
  });
  assert.equal(r3.status, 200); await r3.text();
  assert.equal(seen.at(-1).enable_thinking, false);
  const silentKey = `http://127.0.0.1:${port}/v1/chat/completions\u0000silent-qwen-alias`;
  assert.equal(getRouteCapability(silentKey)?.confirmedControl, 'enable_thinking');

  // Part B: DeepSeek combo fallback — `thinking:disabled` rejected -> restores `thinking:enabled` while KEEPING `reasoning_effort:low`!
  const beforeDs = seen.length;
  const ds1 = await hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, {
    method: 'POST', headers: { Authorization: 'Bearer k' },
    body: JSON.stringify({ model: 'deepseek-reasoner-relay', stream: true, tools: chatPhoneTools, thinking: { type: 'enabled' }, reasoning_effort: 'high', messages: baseMessages }),
  });
  assert.equal(ds1.status, 200); await ds1.text();
  assert.deepEqual(seen[beforeDs].thinking, { type: 'disabled' });
  assert.deepEqual(seen[beforeDs + 1].thinking, { type: 'enabled' });
  assert.equal(seen[beforeDs + 1].reasoning_effort, 'low', 'Keeps reasoning_effort=low even after thinking:disabled is refused');
});

// ============================================================================
// 5. Strict relay rejection downgrade matrix (strips ALL rejected fields, retries, remembers -> 1 RTT next call)
// ============================================================================
test('strict relay rejecting prompt_cache_key, temperature, detail, and all reasoning fields degrades cleanly and remembers', async t => {
  resetModelFastState();
  resetLearnedSearch();
  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push(body);
    if (body.prompt_cache_key) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unknown parameter: prompt_cache_key' } }));
      return;
    }
    if (body.temperature !== undefined) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'temperature is not supported with this model; only the default value is supported' } }));
      return;
    }
    if (body.thinking !== undefined || body.enable_thinking !== undefined || body.reasoning_effort !== undefined) {
      const bad = body.thinking !== undefined ? 'thinking' : body.enable_thinking !== undefined ? 'enable_thinking' : 'reasoning_effort';
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: `Unsupported parameter: ${bad}` } }));
      return;
    }
    if (JSON.stringify(body.messages).includes('"detail":"low"')) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unsupported image_url field: detail' } }));
      return;
    }
    res.writeHead(200, { 'Content-Type': 'text/event-stream' }).end('data: {"id":"ok","choices":[{"index":0,"delta":{"content":"clean"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n');
  });
  const port = await listen(server); t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'strict', provider: 'strict', kind: 'chat', base: `http://127.0.0.1:${port}/v1`, models: { 'picky-alias': { mode: 'off' } } }]);

  const makeReq = () => ({
    model: 'picky-alias',
    stream: true,
    temperature: 0.7,
    reasoning_effort: 'high',
    tools: chatPhoneTools,
    messages: [
      { role: 'user', content: '打开设置' },
      { role: 'assistant', tool_calls: [{ id: 'tc1', type: 'function', function: { name: 'phone_view', arguments: '{}' } }] },
      { role: 'tool', tool_call_id: 'tc1', content: richUpdateScreen },
      { role: 'user', content: [{ type: 'text', text: 'Attached image(s) from tool result:' }, { type: 'image_url', image_url: { url: 'data:image/jpeg;base64,ZZZ' } }] },
    ],
  });

  // First call: strips prompt_cache_key, reasoning_effort, detail, temperature one by one and succeeds!
  const r1 = await scopedWireCapacity({ provider: 'strict', model: 'picky-alias', sessionId: 's-strict' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer k-strict' }, body: JSON.stringify(makeReq()) }));
  assert.equal(r1.status, 200);
  assert.match(await r1.text(), /"clean"/);
  assert.ok(seen.length >= 2, 'Should have retried after 400 rejections');
  const final1 = seen.at(-1);
  assert.equal(final1.prompt_cache_key, undefined);
  assert.equal(final1.temperature, undefined);
  assert.equal(final1.reasoning_effort, undefined);
  assert.equal(final1.messages[3].content[1].image_url.detail, undefined);

  // Second call: remembers EVERY rejected capability and succeeds in EXACTLY 1 HTTP request!
  const before2 = seen.length;
  const r2 = await scopedWireCapacity({ provider: 'strict', model: 'picky-alias', sessionId: 's-strict' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer k-strict' }, body: JSON.stringify(makeReq()) }));
  assert.equal(r2.status, 200); await r2.text();
  assert.equal(seen.length - before2, 1, 'Second request must go straight through in 1 RTT with zero 400 retries');
});

// ============================================================================
// 6. Protocol-first vision & compat routing for custom relay aliases
// ============================================================================
test('buildProviderRoutes enables vision by protocol for Anthropic & Gemini aliases and supportsReasoningEffort for reasoningLevels aliases', () => {
  const { map } = buildProviderRoutes([
    { id: 'anth', type: 'anthropic', baseURL: 'https://relay.invalid', apiKey: 'K1', models: ['my-claude-alias', 'deepseek-chat'] },
    { id: 'google', type: 'gemini-native', baseURL: 'https://gemini-relay.invalid/v1beta', apiKey: 'K2', models: ['my-gemini-alias'] },
    { id: 'compat', type: 'openai-compatible', baseURL: 'https://oai-relay.invalid/v1', apiKey: 'K3', models: ['my-alias'], metadata: { models: [{ id: 'my-alias', reasoningLevels: ['low', 'medium', 'high'] }] } },
  ]);
  assert.deepEqual(map.anth.models[0].input, ['text', 'image'], 'Anthropic alias defaults to vision');
  assert.deepEqual(map.anth.models[1].input, ['text'], 'Known text-only DeepSeek on Anthropic stays text-only');
  assert.deepEqual(map.google.models[0].input, ['text', 'image'], 'Gemini native alias defaults to vision');
  assert.equal(map.compat.models[0].compat.supportsReasoningEffort, true, 'Alias with reasoningLevels gets supportsReasoningEffort');
});

// ============================================================================
// 7. Real Kernel E2E: custom base_url + arbitrary alias on Chat & Anthropic
// ============================================================================
test('real kernel E2E: arbitrary alias on custom Chat & Anthropic relays triggers full fast layer end-to-end', { timeout: 60000 }, async t => {
  const root = await mkdtemp(join(tmpdir(), 'hh-allmodel-'));
  const workspace = join(root, 'workspace'); await mkdir(workspace);
  const mock = createMockLlm({
    toolFor: body => {
      const hasLaunch = Array.isArray(body.tools) && body.tools.some(x => (x.function?.name ?? x.name) === 'phone_launch_app');
      return hasLaunch ? { name: 'phone_launch_app', args: { app: '微信' } } : undefined;
    },
  });
  const mockPort = await listen(mock.server);
  let ready; const kernelReady = new Promise(r => ready = r);
  const callback = createServer(async (req, res) => {
    if (req.headers.authorization !== 'Bearer all-model-secret') { res.writeHead(401).end(); return; }
    let raw = ''; for await (const b of req) raw += b;
    let result = {};
    if (req.url === '/providers') result = [
      { id: 'custom-chat', type: 'openai-compatible', baseURL: `http://127.0.0.1:${mockPort}/v1/chat/completions`, apiKey: 'KEY_C', models: ['my-arbitrary-alias'], metadata: { models: [{ id: 'my-arbitrary-alias', reasoning: true, vision: true }] } },
      { id: 'custom-anth', type: 'anthropic', baseURL: `http://127.0.0.1:${mockPort}`, apiKey: 'KEY_A', models: ['my-claude-alias'], metadata: { models: [{ id: 'my-claude-alias', reasoning: true, vision: true }] } },
    ];
    if (req.url === '/credential') result = { value: 'sk-allmodel', source: 'test-memory' };
    if (req.url === '/phone') result = { ok: true, completed: true, app: 'com.tencent.mm', results: [{ index: 0, step: 'open_app app=微信', ok: true }], screen: 'screen com.tencent.mm 1080x2400 · 5 items\ne1 btn "搜索" @500,100 click\ne2 btn "通讯录" @300,950 click\ne3 btn "发现" @600,950 click' };
    if (req.url === '/system-access') result = { authorized: false };
    if (req.url === '/ready') ready(JSON.parse(raw));
    res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(result));
  });
  const callbackPort = await listen(callback);
  let logs = '';
  const child = spawn(process.execPath, ['dist/node-host/src/main.js'], { cwd: resolve('.'), stdio: ['pipe', 'pipe', 'pipe'] });
  child.stdout.on('data', b => logs += b); child.stderr.on('data', b => logs += b);
  child.stdin.end(JSON.stringify({ callbackPort, callbackToken: 'all-model-secret', workspace, home: join(root, 'home') }) + '\n');
  t.after(async () => {
    if (child.exitCode === null && child.signalCode === null) { const stopped = once(child, 'exit'); child.kill(); await stopped; }
    mock.server.closeAllConnections(); callback.closeAllConnections();
    await Promise.all([new Promise(r => mock.server.close(r)), new Promise(r => callback.close(r))]);
    await rm(root, { recursive: true, force: true });
  });
  const info = await Promise.race([kernelReady, once(child, 'exit').then(([code]) => { throw new Error(`exit ${code}: ${logs}`); })]);
  const base = `http://127.0.0.1:${info.port}`;
  const cookie = (await fetch(`${base}/mobile/connect?token=${info.token}`, { redirect: 'manual' })).headers.get('set-cookie').split(';')[0];
  const rpc = async (method, request, allowFail = false) => {
    const r = await fetch(`${base}/api/${method}`, { method: 'POST', headers: { Cookie: cookie, 'Content-Type': 'application/json' }, body: JSON.stringify({ type: 'client-request', rpcId: crypto.randomUUID(), method, payload: { args: { request } } }) });
    const j = await r.json(); if (allowFail) return j.result; assert.equal(j.result.ok, true, JSON.stringify(j)); return j.result.value;
  };

  // --- E2E Part A: Custom Chat alias `my-arbitrary-alias` ---
  const { sessionId: sidChat } = await rpc('session/create', { cwd: workspace });
  for (let i = 0; ; i++) {
    const r = await rpc('session/selectModel', { sessionId: sidChat, provider: 'custom-chat', model: 'my-arbitrary-alias', reasoningEffort: 'high' }, true);
    if (r.ok) break;
    if (i > 40) assert.fail(JSON.stringify(r));
    await new Promise(r => setTimeout(r, 100));
  }
  await rpc('session/prompt', { sessionId: sidChat, requestId: crypto.randomUUID(), mode: 'queue', content: [{ type: 'text', text: '打开微信给张三发消息' }] });
  for (let t0 = Date.now(); mock.requests.length < 2 && Date.now() - t0 < 25000;) await new Promise(r => setTimeout(r, 50));
  assert.equal(mock.requests.length, 2);
  const chatReq1 = mock.requests[0].body;
  const chatReq2 = mock.requests[1].body;
  assert.equal(chatReq1.model, 'my-arbitrary-alias');
  assert.equal(chatReq1.reasoning_effort, 'high', 'Step 1 planning preserves high effort on alias');
  assert.match(chatReq1.prompt_cache_key ?? '', /^hh_[0-9a-f]{48}$/, 'Custom chat alias gets prompt_cache_key');
  assert.equal(chatReq1.web_search_options, undefined, 'Custom chat alias skips hosted search on phone task');
  assert.equal(chatReq2.reasoning_effort, 'low', 'Step 2 clean mechanical continuation steps down alias reasoning_effort to low!');

  // --- E2E Part B: Custom Anthropic alias `my-claude-alias` ---
  const { sessionId: sidAnth } = await rpc('session/create', { cwd: workspace });
  await rpc('session/selectModel', { sessionId: sidAnth, provider: 'custom-anth', model: 'my-claude-alias', reasoningEffort: 'high' });
  const beforeAnth = mock.requests.length;
  await rpc('session/prompt', { sessionId: sidAnth, requestId: crypto.randomUUID(), mode: 'queue', content: [{ type: 'text', text: '打开微信给李四发消息' }] });
  for (let t0 = Date.now(); mock.requests.length < beforeAnth + 2 && Date.now() - t0 < 25000;) await new Promise(r => setTimeout(r, 50));
  assert.equal(mock.requests.length, beforeAnth + 2);
  const anthReq1 = mock.requests[beforeAnth].body;
  const anthReq2 = mock.requests[beforeAnth + 1].body;
  assert.equal(anthReq1.model, 'my-claude-alias');
  assert.deepEqual(anthReq1.tools.at(-1).cache_control, { type: 'ephemeral' }, 'Third-party Anthropic alias preserves tool cache_control');
  assert.deepEqual(anthReq1.system.at(-1).cache_control, { type: 'ephemeral' }, 'Third-party Anthropic alias caches system');
  assert.equal(anthReq1.thinking.budget_tokens, 3072, 'Step 1 planning preserves high thinking budget');
  assert.ok(anthReq2.thinking.type === 'disabled' || anthReq2.thinking.budget_tokens === 1024, `Step 2 mechanical continuation must step down or disable thinking, got ${JSON.stringify(anthReq2.thinking)}`);
});
