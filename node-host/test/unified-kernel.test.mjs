import { test } from 'node:test';
import assert from 'node:assert/strict';
import { completeStream, emptyReply, receiptSummary, taskMode, toolSnapshot, visualBuild, outputBudget, taskPhase } from '../dist/plugins/hoshino-stability/unified.js';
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
    { type: 'tool-call', id: '3', name: 'read', arguments: '{}' },
  ] };
  const receipt = (id, text) => ({ role: 'tool', toolCallId: id, content: t(text) });
  const updated = JSON.stringify({ ok: true, sha256: 'c'.repeat(64), file_path: 'src/test.ts' });
  const result = receiptSummary([receipt('old', 'done'), msg('user', 'Run tests'), assistant,
    receipt('1', updated), receipt('2', '{"exitCode":2}'), receipt('3', '{"completed":false}'),
    receipt('unmatched', '{"ok":true}'),
  ]);
  assert.match(result, /1 tool step\(s\) returned without reporting an error. 1 failed. 1 could not be confirmed./);
  assert.match(result, /Files updated: \`test.ts\`/);
  assert.match(result, /does not confirm that the overall task is complete/);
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
  assert.deepEqual(snapshot.slice(-2), ['extra_10', 'extra_1']);
  assert.deepEqual(snapshot, toolSnapshot([...catalog].reverse(), mode, selected).map(t => t.name));
  assert.deepEqual(toolSnapshot([], mode, selected), []);
});

test('explicit visual web work keeps render, image and deliver tools even when mobile is in the brief', () => {
  const tools = ['discover_tools','write','edit','inspect_render','read_image','deliver_file','file_fingerprint','apply_patch','bash','ls',
    'read','reasoning_level','subagent_batch','context_status','todo_write','ask_user','end_not_done',
    ...Array.from({ length: 8 }, (_,i) => 'loaded_' + i)].map(name => ({ name, description: name, parameters: {} }));
  const prompt = '创建一个适合手机的 HTML：用 SVG 绘制鹈鹕骑自行车动画';
  assert.equal(taskMode(prompt), 'design');
  const selected = new Set(tools.map(t => t.name).filter(n => n.startsWith('loaded_')));
  const names = toolSnapshot(tools, 'design', selected).map(t => t.name);
  assert.ok(names.length > 15 && names.length <= 32);
  for (const name of ['write','inspect_render','read_image','deliver_file']) assert.ok(names.includes(name), name);
  assert.ok(!toolSnapshot(tools.filter(t=>t.name!=='inspect_render'), 'design', selected).some(t=>t.name==='inspect_render'));
  assert.equal(visualBuild('为什么手机的 HTML 动画看起来不同？'), false);
  assert.equal(visualBuild('写一个 SVG 动画，只输出代码，不要截图'), false);
  assert.equal(taskMode('手机自动化：打开这个应用再查看 HTML 详情'), 'device');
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


test('the budget is not clipped by task wording and is bounded by the declared model and respects explicit caps', () => {
  const profile = { protocol: 'responses', maxOutput: 16000 };
  assert.equal(outputBudget(profile, taskPhase('Generate full SVG'), true), 16000);
  assert.equal(outputBudget(profile, taskPhase('Hello'), false), 16000);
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

test('plain empty turns produce a localized message without a second model request', async () => {
  const empty = { type: 'finish', reason: { kind: 'error', failure: { code: 'EMPTY_RESPONSE' } } };
  const messages = [{ role: 'user', content: [{ type: 'text', text: 'Explain the result' }] }];
  const frames = await collect(completeStream(asStream([empty]), undefined, async reason => emptyReply(messages, reason)));
  assert.match(frames.at(-2).block.text, /ended this turn without an answer/);
  assert.equal(frames.at(-1).reason.kind, 'stop');
  assert.match(emptyReply([], 'max-tokens'), /达到输出上限/);
});

test('provider EMPTY_RESPONSE retains visible deltas instead of discarding a whole attempt', async () => {
  const empty = { type: 'finish', reason: { kind: 'error', failure: { code: 'EMPTY_RESPONSE' } } };
  const frames = await collect(completeStream(asStream([
    textDelta(0, 'Visible'), block(0, 'text', { text: ' ' }), empty,
  ]), undefined, async () => assert.fail('visible text already exists')));
  assert.deepEqual(frames.at(-2), block(0, 'text', { text: 'Visible' }));
  assert.equal(frames.at(-1).reason.kind, 'stop');
});

test('unfinished calls and a stop during fallback do not produce fabricated results', async () => {
  const open = { type: 'block-start', index: 0, blockType: 'tool-call' };
  assert.deepEqual(await collect(completeStream(asStream([open, end('max-tokens')]), undefined,
    async () => assert.fail('an unfinished call is not an empty chat reply'))), [open, end('max-tokens')]);
  const stop = new AbortController();
  assert.deepEqual(await collect(completeStream(asStream([end('stop')]), stop.signal, async () => {
    stop.abort();
    return 'This should not be published.';
  })), [end('stop')]);
});

test('receipt refuses duplicate and missing answers and trusts local subprocess exit facts over prose', () => {
  const call = (id, name) => ({ type: 'tool-call', id, name, arguments: '{}' });
  const receipt = (id, ...texts) => ({ role: 'tool', toolCallId: id, content: texts.map(text => ({ type: 'text', text })) });
  const summary = receiptSummary([
    { role: 'user', content: [{ type: 'text', text: '跑测试' }] },
    { role: 'assistant', content: [call('1','bash'), call('2','edit'), call('3','read')] },
    receipt('1', 'All tests passed!', 'CommandReceipt: [{"exitCode":7}]'),
    receipt('2', 'OK'), receipt('2', 'OK again'),
  ]);
  assert.match(summary, /1 步失败/);
  assert.match(summary, /2 步尚未确认/);
  assert.doesNotMatch(summary, /确认更新/);
});

test('terminal test totals accept complete Node, pytest, Cargo, Jest and Vitest summaries', () => {
  const ok = { total: 3, passed: 2, failed: 0, skipped: 1 };
  for (const stdout of [
    'ℹ tests 3\nℹ pass 2\nℹ fail 0\nℹ skipped 1',
    '========== 2 passed, 1 skipped, 1 deselected in 0.05s ==========',
    'test result: ok. 2 passed; 0 failed; 1 ignored; 0 measured; 9 filtered out; finished in 0.01s',
    'Tests: 1 skipped, 2 passed, 3 total',
    '     Tests  2 passed | 1 skipped (3)',
  ]) assert.deepEqual(testSummary(stdout), ok);
  assert.deepEqual(testSummary('# tests 2\n# pass 1\n# fail 0\n# cancelled 1'), { total: 2, passed: 1, failed: 1, skipped: 0 });
});

test('command evidence never marks zero, interrupted, ambiguous or absent tests as passing', () => {
  const read = (text, lossy = false) => ({ readFrom: () => ({ text, nextOffset: Buffer.byteLength(text), lossy }) });
  const good = '# tests 1\n# pass 1\n# fail 0';
  const check = (output, exitCode = 0, signal = null) => commandReceipt('/work', { exitCode, signal }, output).testStatus;
  assert.equal(check({ stderr: read(good) }), 'passed');
  assert.equal(check({ stdout: read('x'.repeat(4000) + '\n' + good) }), 'passed');
  assert.equal(check({ stdout: read(good) }, 1), 'failed');
  assert.equal(check({ stdout: read(good) }, null, 'SIGTERM'), 'failed');
  for (const output of [
    { stdout: read(good, true) },
    { stdout: read(good), stderr: read(good) },
    { stdout: read(good + '\n' + good) },
    { stdout: read('# tests 0\n# pass 0\n# fail 0') },
    { stdout: read('# tests 1\n# pass 0\n# fail 0\n# skipped 1') },
    { stdout: read('Test Suites: 1 passed, 1 total\nBUILD SUCCESSFUL\ncollected 20 items') },
    { stdout: read('Tests: 2 passed, 5 total') },
    { stdout: read('ok   example/project  0.054s') },
  ]) assert.equal(check(output), 'unverified');
});

test('tool IDs reused across model requests in the same turn get separate receipts', () => {
  const call = { role: 'assistant', content: [{ type: 'tool-call', id: 'call_0', name: 'bash', arguments: '{}' }] };
  const result = text => ({ role: 'tool', toolCallId: 'call_0', content: [{ type: 'text', text }] });
  assert.match(receiptSummary([
    { role: 'user', content: [{ type: 'text', text: '跑测试' }] },
    call, result('{"exitCode":0}'), call, result('{"exitCode":5}'),
  ]), /1 个工具步骤返回且未报错。1 步失败。/);
});
