import { test } from 'node:test';
import assert from 'node:assert/strict';
import { completeStream, receiptSummary, taskMode, toolSnapshot, outputBudget, taskPhase } from '../dist/plugins/hoshino-stability/unified.js';
import { transformResponses, rewriteRequest } from '../dist/plugins/android-api/hosted-search.js';
import { commandReceipt, testSummary } from '../dist/plugins/android-subprocess/receipt.js';
import { planPatch, textSha256 } from '../dist/plugins/android-policy/patch.js';

const end = kind => ({ type: 'finish', reason: { kind } });
const block = (index, type, props) => ({ type: 'block-end', index, block: { type, ...props } });
const textDelta = (index, text) => ({ type: 'text-delta', index, text });
const asStream = async function* (frames) { yield* frames; };
const collect = async iterable => { const frames = []; for await (const frame of iterable) frames.push(frame); return frames; };

test('completion closes streamed text even when tools also finish', async () => {
  const frames = await collect(completeStream(asStream([
    textDelta(3, 'Visible'), block(4, 'tool-call', { id: 'call', name: 'read', arguments: '{}' }), end('tool-calls'),
  ]), undefined, async () => assert.fail('tool use still needs its next step')));
  assert.deepEqual(frames.at(-2), block(3, 'text', { text: 'Visible' }));
});

for (const reason of ['stop', 'max-tokens']) {
  test(`completion recovers an empty ${reason} once and preserves the tool receipt`, async () => {
    let attempts = 0;
    const frames = await collect(completeStream(asStream([end(reason)]), undefined, async () => {
      attempts++;
      return 'Tool returned successfully.';
    }));
    assert.equal(attempts, 1);
    assert.equal(frames.at(-1).reason.kind, reason);
    assert.deepEqual(frames.at(-2), block(0, 'text', { text: 'Tool returned successfully.' }));
  });
}

test('a provider EMPTY_RESPONSE can recover after a verified tool result', async () => {
  const empty = { type: 'finish', reason: { kind: 'error', failure: { code: 'EMPTY_RESPONSE' } } };
  const frames = await collect(completeStream(asStream([empty]), undefined, async () => 'A local receipt.'));
  assert.equal(frames.at(-1).reason.kind, 'stop');
  assert.deepEqual(frames.at(-2), block(0, 'text', { text: 'A local receipt.' }));
});

test('completion does not mask a transport failure or cancellation', async () => {
  const stop = new AbortController();
  stop.abort();
  const forbidden = async () => assert.fail('cancelled or failed request called completion');
  assert.deepEqual(await collect(completeStream(asStream([end('stop')]), stop.signal, forbidden)), [end('stop')]);
  assert.deepEqual(await collect(completeStream(asStream([end('error')]), undefined, forbidden)), [end('error')]);
});

test('receipt only counts current turn facts and does not treat a nonzero exit as success', () => {
  const t = text => [{ type: 'text', text }];
  const msg = (role, text) => ({ role, content: t(text) });
  const assistant = { role: 'assistant', content: [
    { type: 'tool-call', id: '1', name: 'apply_patch', arguments: '{"file_path":"src/test.ts"}' },
    { type: 'tool-call', id: '2', name: 'bash', arguments: '{}' },
  ] };
  const receipt = (id, text) => ({ role: 'tool', toolCallId: id, content: t(text) });
  assert.equal(receiptSummary([receipt('old', 'done'), msg('user', 'Run tests'), assistant,
    receipt('1', '{"ok":true}'), receipt('2', '{"exitCode":2}'), receipt('3', '{"completed":false}'),
  ]), '1 tool step(s) returned successfully. 1 failed. 1 could not be confirmed. Files updated: `test.ts`.');
  assert.equal(receiptSummary([receipt('old', 'done'), msg('user', 'Present results')]), undefined);
});

test('102 tools become a bounded stable catalog and hidden permission scopes cannot be discovered', () => {
  const names = ['discover_tools', 'read', 'file_fingerprint', 'apply_patch', 'bash', 'write', 'edit', 'context_status', 'ask_user', 'todo_write',
    ...Array.from({ length: 92 }, (_, i) => `extra_${i}`)];
  const catalog = names.map(name => ({ name, description: name, parameters: {} }));
  const selected = new Set(['not_authorized', 'extra_10', 'extra_1']);
  const mode = taskMode('修复仓库测试');
  const snapshot = toolSnapshot(catalog, mode, selected).map(t => t.name);
  assert.equal(snapshot[0], 'discover_tools');
  assert.ok(snapshot.length <= 15 && snapshot.length >= 6);
  assert.deepEqual(snapshot.slice(-2), ['extra_1', 'extra_10']);
  assert.deepEqual(snapshot, toolSnapshot([...catalog].reverse(), mode, selected).map(t => t.name));
  assert.deepEqual(toolSnapshot([], mode, selected), []);
});

const wire = async frames => {
  const encoded = new TextEncoder().encode(frames.map(event => `data: ${JSON.stringify(event)}\n\n`).join(''));
  const stream = new ReadableStream({ start(controller) {
    for (let i = 0; i < encoded.length; i += 11) controller.enqueue(encoded.slice(i, i + 11));
    controller.close();
  } });
  const parts = await collect(transformResponses(stream, { searched: false, cited: false }, false));
  return parts.map(part => new TextDecoder().decode(part))
    .map(frame => JSON.parse(frame.split('\n').find(line => line.startsWith('data: ')).slice(6)));
};
const message = text => ({ id: 'msg_1', type: 'message', role: 'assistant', content: text ? [{ type: 'output_text', text }] : [] });
const complete = output => ({ type: 'response.completed', response: { status: 'completed', output } });
const item = (state, value, output_index = 0) => ({ type: `response.output_item.${state}`, output_index, item: value });
const delta = text => ({ type: 'response.output_text.delta', item_id: 'msg_1', output_index: 0, content_index: 0, delta: text });
const textDone = text => ({ type: 'response.output_text.done', item_id: 'msg_1', output_index: 0, content_index: 0, text });
for (const [label, input] of [
  ['only output_text.done', [textDone('测试正文'), complete([])]],
  ['terminal envelope only', [complete([message('测试正文')])]],
  ['deltas and a terminal suffix', [item('added', message()), delta('测试'), textDone('测试正文'), complete([])]],
  ['repeated terminal blocks', [item('added', message()), delta('测试正文'), item('done', message('测试正文')), complete([message('测试正文')])]],
]) {
  test(`Responses restores ${label} through fragmented UTF-8 SSE without duplicating text`, async () => {
    const output = await wire(input);
    assert.equal(output.filter(frame => frame.type === 'response.output_item.done').length, 1);
    assert.equal(output.filter(frame => frame.type === 'response.output_text.delta').map(frame => frame.delta).join(''), '测试正文');
  });
}

test('terminal-only text preserves function IDs and opaque reasoning state', async () => {
  const reasoning = { type: 'reasoning', id: 'rs1', encrypted_content: 'opaque', summary: [] };
  const call = { type: 'function_call', id: 'fc1', call_id: 'call1', name: 'read', arguments: '{}' };
  const output = await wire([item('done', reasoning), item('done', call, 1), complete([reasoning, call, message('result')])]);
  const done = output.filter(frame => frame.type === 'response.output_item.done');
  assert.deepEqual(done.map(frame => frame.item.id), ['rs1', 'fc1', 'msg_1']);
  assert.deepEqual(done[0].item, reasoning);
  assert.deepEqual(done[1].item, call);
});

test('GPT 6 sampling fields are removed while configured output limit and encrypted reasoning survive', () => {
  const reasoning = { type: 'reasoning', id: 'r1', encrypted_content: 'opaque' };
  const input = { model: 'gpt-6.2', temperature: 0.3, top_p: 1, logprobs: false, top_logprobs: 1,
    max_output_tokens: 4096, reasoning: { effort: 'medium' }, input: [reasoning] };
  const { body } = rewriteRequest({ kind: 'responses' }, input, undefined);
  for (const key of ['temperature', 'top_p', 'logprobs', 'top_logprobs']) assert.equal(key in body, false);
  assert.deepEqual(body.input, [reasoning]);
  assert.equal(body.max_output_tokens, 4096);
});

test('exact patches reject stale content, overlaps, and no-op writes', () => {
  assert.equal(planPatch('out: old', textSha256('out: old'), 'old', 'new'), 'out: new');
  assert.throws(() => planPatch('out: newer', textSha256('out: old'), 'old', 'new'), /conflict/i);
  assert.throws(() => planPatch('aaa', textSha256('aaa'), 'aa', 'b'), /exactly once/i);
  assert.throws(() => planPatch('a', textSha256('a'), 'a', 'a'), /different/i);
});


test('the adaptive budget is bounded by the declared model and respects explicit caps', () => {
  const profile = { protocol: 'responses', maxOutput: 16000 };
  assert.equal(outputBudget(profile, taskPhase('Generate full SVG'), true), 16000);
  assert.equal(outputBudget(profile, taskPhase('Hello'), false), 2048);
  assert.equal(outputBudget(profile, taskPhase('Refactor repository'), true, 1000), 1000);
  assert.equal(outputBudget({ protocol: 'chatgpt', maxOutput: 16000 }, 'artifact', true), undefined);
});

test('command receipts report the actual nonzero exit and distinguish stdout, stderr and lossy data', () => {
  const read = (text, lossy = false) => ({ readFrom: () => ({ text, nextOffset: text.length, lossy }) });
  assert.deepEqual(testSummary('# tests 6\n# pass 4\n# fail 1\n# skipped 1\n'), { total: 6, passed: 4, failed: 1, skipped: 1 });
  const receipt = commandReceipt('/workspace', { exitCode: 7, signal: null }, { stdout: read('runner output'), stderr: read('failed', true) });
  assert.equal(receipt.exitCode, 7);
  assert.equal(receipt.cwd, '/workspace');
  assert.equal(receipt.stdout.text, 'runner output');
  assert.equal(receipt.stderr.truncated, true);
  assert.equal(receipt.tests, undefined);
});
