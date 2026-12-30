import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { adaptGeminiThinking, adaptModelReasoning, alignGeminiImplicitCachePrefix, getRouteCapability,
  gradeGeminiMediaResolution, resetModelFastState } from '../dist/plugins/android-api/model-fast.js';
import { hostedFetch, resetLearnedSearch, setHostedSearchRoutes } from '../dist/plugins/android-api/hosted-search.js';
import { geminiFetch } from '../dist/plugins/android-api/gemini-fetch.js';
import { scopedWireCapacity } from '../dist/plugins/android-api/wire-capacity.js';
import { geminiPhoneTools, richUpdateScreen, recoveryScreen, sparseOcrScreen, listen, chatPhoneTools } from './provider-aliases.mjs';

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
