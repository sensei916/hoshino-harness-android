import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { gptFastStats, resetGptFastState } from '../dist/plugins/android-api/gpt-fast.js';
import { hostedFetch, resetLearnedSearch, setHostedSearchRoutes } from '../dist/plugins/android-api/hosted-search.js';
import { scopedWireCapacity } from '../dist/plugins/android-api/wire-capacity.js';
import { compactPhoneHistory, IMAGE_EVICTED, PHONE_HISTORY_FOLDED, shapeImagesCacheAligned } from '../dist/plugins/hoshino-stability/core.js';
import { listen, phoneTools, richUpdateScreen } from './gpt-reasoning.mjs';

test('Responses previous_response_id chaining: records on response.completed before EOF, chains delta input, degrades on relay refusal', async t => {
  resetGptFastState();
  resetLearnedSearch();
  const seen = [];
  let mode = 'chain_ok';
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw);
    seen.push(body);
    if (mode === 'reject_store' && body.store === true) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Expected stateless streaming Responses request' } }));
      return;
    }
    if (mode === 'reject_prev' && body.previous_response_id) {
      res.writeHead(404, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'previous_response_id not found' } }));
      return;
    }
    const id = `resp_${seen.length}`;
    const callItem = { type: 'function_call', id: `fc_${seen.length}`, call_id: `call_${seen.length}`, name: 'phone_do_steps', arguments: '{"steps":[{"action":"back"}]}' };
    res.writeHead(200, { 'Content-Type': 'text/event-stream' });
    res.write(`data: ${JSON.stringify({ type: 'response.created', response: { id, status: 'in_progress', output: [] } })}\n\n`);
    res.write(`data: ${JSON.stringify({ type: 'response.output_item.added', output_index: 0, item: callItem })}\n\n`);
    res.write(`data: ${JSON.stringify({ type: 'response.output_item.done', output_index: 0, item: callItem })}\n\n`);
    res.write(`data: ${JSON.stringify({ type: 'response.completed', response: { id, status: 'completed', output: [callItem] } })}\n\n`);
    // Simulate trailing hang / unconsumed [DONE]: test cancels stream right after reading response.completed!
    res.write('data: [DONE]\n\n');
    res.end();
  });
  const port = await listen(server);
  t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'openai', provider: 'openai', kind: 'responses', base: `http://127.0.0.1:${port}/v1`, models: { 'gpt-6.1-terra': { mode: 'auto' } } }]);

  const bigSystem = 'S'.repeat(6000);
  const step1Body = {
    model: 'gpt-6.1-terra',
    stream: true,
    store: false,
    tools: phoneTools,
    reasoning: { effort: 'medium', summary: 'auto' },
    input: [
      { role: 'developer', content: bigSystem },
      { role: 'user', content: [{ type: 'input_text', text: '打开微信' }] },
    ],
  };

  // Step 1: read until `response.completed`, then CANCEL stream immediately (reproduces OpenAI SDK behavior).
  const r1 = await scopedWireCapacity({ provider: 'openai', model: 'gpt-6.1-terra', sessionId: 'sess-chain-1' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer sk-test' }, body: JSON.stringify(step1Body) }));
  assert.equal(r1.status, 200);
  const reader = r1.body.getReader();
  const dec = new TextDecoder();
  let buf = '';
  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    buf += dec.decode(value, { stream: true });
    if (buf.includes('"response.completed"')) { await reader.cancel(); break; }
  }
  assert.equal(seen[0].store, true);
  assert.equal(seen[0].previous_response_id, undefined);
  assert.equal(seen[0].tools.some(t => t.type === 'web_search'), false, 'phone-only toolbox skips hosted web_search');
  assert.equal(gptFastStats.hostedSearchSkipped, 1);

  // Step 2: must chain onto resp_1 and send ONLY delta input (saving >5,500 bytes of repeated prefix!).
  const step2Body = {
    ...step1Body,
    input: [
      ...step1Body.input,
      { type: 'function_call', id: 'fc_1', call_id: 'call_1', name: 'phone_do_steps', arguments: '{"steps":[{"action":"back"}]}' },
      { type: 'function_call_output', call_id: 'call_1', output: richUpdateScreen },
    ],
  };
  const r2 = await scopedWireCapacity({ provider: 'openai', model: 'gpt-6.1-terra', sessionId: 'sess-chain-1' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer sk-test' }, body: JSON.stringify(step2Body) }));
  assert.equal(r2.status, 200);
  await r2.text();
  assert.equal(seen[1].previous_response_id, 'resp_1');
  assert.equal(seen[1].input.length, 1);
  assert.equal(seen[1].input[0].type, 'function_call_output');
  assert.deepEqual(seen[1].reasoning, { effort: 'low' });
  assert.ok(gptFastStats.chainSavedBytes > 5500, `expected >5500 saved bytes, got ${gptFastStats.chainSavedBytes}`);

  // Step 3 with relay rejecting previous_response_id -> falls back to full stateless input automatically & disables route.
  mode = 'reject_prev';
  const step3Body = {
    ...step1Body,
    input: [
      ...step2Body.input,
      { type: 'function_call', id: 'fc_2', call_id: 'call_2', name: 'phone_do_steps', arguments: '{"steps":[{"action":"back"}]}' },
      { type: 'function_call_output', call_id: 'call_2', output: richUpdateScreen },
    ],
  };
  const r3 = await scopedWireCapacity({ provider: 'openai', model: 'gpt-6.1-terra', sessionId: 'sess-chain-1' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer sk-test' }, body: JSON.stringify(step3Body) }));
  assert.equal(r3.status, 200);
  await r3.text();
  assert.equal(seen.at(-2).previous_response_id, 'resp_2');
  assert.equal(seen.at(-1).previous_response_id, undefined);
  assert.equal(seen.at(-1).store, false);
  assert.equal(seen.at(-1).input.length, step3Body.input.length);
  assert.equal(gptFastStats.chainFallbacks, 1);

  // Relay rejecting store:true ("Expected stateless...") on step 1 degrades immediately without error.
  resetGptFastState();
  mode = 'reject_store';
  const beforeLen = seen.length;
  const r4 = await scopedWireCapacity({ provider: 'openai', model: 'gpt-6.1-terra', sessionId: 'sess-stateless' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/responses`, { method: 'POST', headers: { Authorization: 'Bearer sk-test' }, body: JSON.stringify(step1Body) }));
  assert.equal(r4.status, 200);
  await r4.text();
  assert.equal(seen[beforeLen].store, true);
  assert.equal(seen[beforeLen + 1].store, false);
});

test('applyChatCacheKey attaches deterministic prompt_cache_key on GPT chat relays and learns 400 fallback', async t => {
  resetGptFastState();
  resetLearnedSearch();
  const seen = [];
  const server = createServer(async (req, res) => {
    let raw = ''; for await (const c of req) raw += c;
    const body = JSON.parse(raw); seen.push(body);
    if (body.prompt_cache_key) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: { message: 'Unknown parameter: prompt_cache_key' } }));
      return;
    }
    res.writeHead(200, { 'Content-Type': 'text/event-stream' }).end('data: {"id":"c1","choices":[{"index":0,"delta":{"content":"ok"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n');
  });
  const port = await listen(server); t.after(() => server.close());
  setHostedSearchRoutes([{ route: 'relay', provider: 'relay', kind: 'chat', base: `http://127.0.0.1:${port}/v1`, models: { 'gpt-6.1-terra': { mode: 'off' } } }]);
  const reqBody = { model: 'gpt-6.1-terra', stream: true, messages: [{ role: 'user', content: 'hi' }], tools: [{ type: 'function', function: { name: 'phone_observe' } }] };
  const r1 = await scopedWireCapacity({ provider: 'relay', model: 'gpt-6.1-terra', sessionId: 's-chat' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer sk-1' }, body: JSON.stringify(reqBody) }));
  assert.equal(r1.status, 200); await r1.text();
  assert.match(seen[0].prompt_cache_key, /^hh_[0-9a-f]{48}$/);
  assert.equal(seen[1].prompt_cache_key, undefined);
  assert.equal(gptFastStats.chatCacheKeyFallbacks, 1);
  // Second request remembers this relay rejects prompt_cache_key and sends directly without extra RTT.
  const before = seen.length;
  const r2 = await scopedWireCapacity({ provider: 'relay', model: 'gpt-6.1-terra', sessionId: 's-chat' }, () =>
    hostedFetch(fetch, `http://127.0.0.1:${port}/v1/chat/completions`, { method: 'POST', headers: { Authorization: 'Bearer sk-1' }, body: JSON.stringify(reqBody) }));
  assert.equal(r2.status, 200); await r2.text();
  assert.equal(seen.length - before, 1);
  assert.equal(seen.at(-1).prompt_cache_key, undefined);
});

test('shapeImagesCacheAligned & compactPhoneHistory maintain byte-stable prefixes across epochs and protect data outputs', () => {
  const mkImg = i => ({ role: 'tool', toolCallId: `c${i}`, content: [{ type: 'image', attachment: { id: `img${i}` } }] });
  const imgs = Array.from({ length: 6 }, (_, i) => mkImg(i + 1));
  const s3 = shapeImagesCacheAligned(imgs.slice(0, 3), false, 2);
  const s4 = shapeImagesCacheAligned(imgs.slice(0, 4), false, 2);
  assert.equal(s3.replaced, 2);
  assert.equal(s4.replaced, 2);
  // Prefix [0..2] is BYTE-IDENTICAL between step 3 and step 4 (prompt cache HIT!).
  assert.deepEqual(s4.messages.slice(0, 3), s3.messages.slice(0, 3));
  assert.equal(s3.messages[0].content[0].text, IMAGE_EVICTED);

  const bigTree = i => ({
    role: 'tool',
    toolCallId: `t${i}`,
    content: [{
      type: 'text',
      text: `{"ok":true,"app":"com.shop","observation_id":"o${i}"}\nscreen com.shop 1080x2400 · 40 items\n` +
        Array.from({ length: 20 }, (_, k) => `e${k} btn "商品项 ${k} 详情按钮" @500,${k * 40} click`).join('\n'),
    }],
  });
  const collectMsg = {
    role: 'tool',
    toolCallId: 'collect1',
    content: [{ type: 'text', text: '{"ok":true,"items":25,"screens":3}\nscreen com.shop\n' + 'row '.repeat(200) }],
  };
  const seq = [bigTree(1), collectMsg, bigTree(2), bigTree(3), bigTree(4), bigTree(5), bigTree(6)];
  const f5 = compactPhoneHistory(seq.slice(0, 6)); // 5 screen candidates + 1 collect
  const f6 = compactPhoneHistory(seq);             // 6 screen candidates + 1 collect
  assert.equal(f5.folded, 4);
  assert.equal(f6.folded, 4);
  assert.ok(f5.savedChars > 2000);
  // Epoch stability: prefix [0..5] is byte-identical between step 5 and step 6!
  assert.deepEqual(f6.messages.slice(0, 6), f5.messages.slice(0, 6));
  // Folded screen tree keeps JSON header + screen head, replaces element list.
  assert.ok(f5.messages[0].content[0].text.includes(PHONE_HISTORY_FOLDED));
  // phone_collect output is NEVER folded.
  assert.equal(f5.messages[1].content[0].text, collectMsg.content[0].text);
});
