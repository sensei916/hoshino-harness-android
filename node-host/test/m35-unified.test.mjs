// M3.5 unified kernel layer: hook bus, switches, operation keys, virtual-screen lease, long-artifact drafts,
// isolated workspaces and the external-executor protocol client.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, writeFile, readFile, mkdir, readdir } from 'node:fs/promises';
import { existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { execFileSync } from 'node:child_process';
import { HookBus, Switches, OpLedger, LeaseTable, LayerRegistry, Drafts, validateStructure, kindFor, opKeyOf, VIRTUAL_SCREEN_TOOL, HOOK_EVENTS } from '../dist/plugins/hoshino-unified/core.js';
import { Worktrees } from '../dist/plugins/hoshino-unified/worktree.js';
import { CodexAppServer, PROTOCOL } from '../dist/plugins/hoshino-unified/codex.js';
import { kernel } from '../dist/plugins/hoshino-unified/kernel.js';

const tmp = () => mkdtemp(join(tmpdir(), 'hoshino-m35-'));

test('hook bus: five lifecycle events, first deny wins, a throwing PreToolUse handler fails closed, switches gate handlers', async () => {
  assert.deepEqual(HOOK_EVENTS, ['PreToolUse', 'PostToolUse', 'OnError', 'PreCompaction', 'OnStop']);
  const sw = new Switches(); sw.define('guard', 'g', true);
  const bus = new HookBus(sw); const seen = [];
  bus.on('PreToolUse', u => { seen.push('a:' + u.name); }, { name: 'a', layer: 'lifecycle', order: 2 });
  bus.on('PreToolUse', u => u.name === 'bad' ? { deny: 'no', code: 'X' } : undefined, { name: 'b', layer: 'lifecycle', order: 1, switch: 'guard' });
  assert.deepEqual(await bus.pre({ name: 'bad', args: {}, sessionId: 's' }), { deny: 'no', code: 'X' });
  assert.deepEqual(seen, [], 'lower order runs first and stops the chain');
  await sw.set('guard', false);
  assert.equal(await bus.pre({ name: 'bad', args: {}, sessionId: 's' }), undefined);
  bus.on('PreToolUse', () => { throw new Error('boom'); }, { name: 'c', layer: 'agents', order: 3 });
  assert.equal((await bus.pre({ name: 'x', args: {}, sessionId: 's' })).code, 'HOOK_FAILED');
  bus.on('OnStop', () => { throw new Error('observer failed'); }, { name: 'd', layer: 'agents' });
  assert.deepEqual(await bus.emit('OnStop', {}), ['d: observer failed']);
  const d = bus.describe().find(e => e.event === 'OnStop').handlers[0];
  assert.equal(d.errors, 1);
  await assert.rejects(() => sw.set('nope', true), /Unknown switch/);
});

test('switches persist and notify watchers', async () => {
  const dir = await tmp(); const path = join(dir, 'unified.json');
  const a = new Switches(path); a.define('x', 'X', true); const seen = []; a.watch('x', v => seen.push(v));
  await a.set('x', false);
  const b = new Switches(path); b.define('x', 'X', true); await b.load();
  assert.equal(b.get('x'), false); assert.deepEqual(seen, [true, false]);
});

test('layer registry snapshot lists eight layers, components, live status and switch state', () => {
  const reg = new LayerRegistry(); const sw = new Switches(); sw.define('r', 'R', false);
  reg.register({ id: 'c1', layer: 'dialect', title: 'T', files: ['f.ts'], landed: true, switch: 'r', status: () => ({ n: 1 }) });
  reg.register({ id: 'c2', layer: 'signals', title: 'U', files: [], landed: false, status: () => { throw new Error('bad'); } });
  const snap = reg.snapshot(sw);
  assert.equal(snap.length, 8);
  assert.deepEqual(snap.find(l => l.id === 'dialect').components[0], { id: 'c1', title: 'T', landed: true, files: ['f.ts'], switch: 'r', enabled: false, live: { n: 1 } });
  assert.match(snap.find(l => l.id === 'signals').components[0].live.error, /bad/);
  assert.throws(() => reg.register({ id: 'x', layer: 'nope', title: '', files: [], landed: true }), /Unknown layer/);
});

test('process-wide kernel instance is shared', async () => {
  const again = await import('../dist/plugins/hoshino-unified/kernel.js?copy=2');
  assert.equal(again.kernel, kernel);
});

test('operation keys: a finished side effect is never replayed, per tool, and survives restart', async () => {
  assert.equal(opKeyOf({ operation_id: 'click-1234' }), 'click-1234');
  assert.equal(opKeyOf({ op_key: 'x' }), undefined, 'too short');
  const dir = await tmp(); const path = join(dir, 'ops.json');
  const a = new OpLedger(path); await a.load();
  await a.complete({ key: 'send-0001', tool: 'browser_session', sessionId: 's', receipt: 'clicked' });
  const b = new OpLedger(path); await b.load();
  assert.equal(b.find('browser_session', 'send-0001').receipt, 'clicked');
  assert.equal(b.find('phone_tap', 'send-0001'), undefined);
});

test('virtual screen lease: one holder at a time, renew, expiry and release', () => {
  let now = 1000; const t = new LeaseTable(() => now);
  assert.equal(t.acquire('vs', 'A', 100).ok, true);
  const blocked = t.acquire('vs', 'B', 100); assert.equal(blocked.ok, false); assert.equal(blocked.heldBy.holder, 'A');
  now = 1050; assert.equal(t.acquire('vs', 'A', 100).ok, true, 'renew');
  now = 1149; assert.equal(t.acquire('vs', 'B', 100).ok, false);
  now = 1151; assert.equal(t.acquire('vs', 'B', 100).ok, true, 'expired lease is taken over');
  assert.equal(t.releaseAll('B'), 1); assert.equal(t.list().length, 0);
  assert.ok(VIRTUAL_SCREEN_TOOL.test('phone_tap') && VIRTUAL_SCREEN_TOOL.test('phone_do_steps') && !VIRTUAL_SCREEN_TOOL.test('phone_location') && !VIRTUAL_SCREEN_TOOL.test('phone_observe'));
});

test('structure validation returns compact codes', () => {
  assert.deepEqual(validateStructure('html', '<!doctype html><html><body><p>a<p>b<br><img src=x></body></html>'), []);
  assert.deepEqual(validateStructure('html', '<html><body><div>cut'), ['UNCLOSED:html']);
  assert.deepEqual(validateStructure('html', '<html><body><div class="a'), ['TRUNCATED_TAG', 'UNCLOSED:html']);
  assert.deepEqual(validateStructure('html', '<html><script>if (a<b) x()</script></html>'), []);
  assert.deepEqual(validateStructure('svg', '<svg viewBox="0 0 10 10"><g><circle r="1"/></g></svg>'), []);
  assert.deepEqual(validateStructure('svg', '<svg viewBox="0 0 10 10"><g><circle r="1"/></svg>'), ['TAG_MISMATCH:svg']);
  assert.deepEqual(validateStructure('svg', '<div/>'), ['SVG_ROOT_MISSING']);
  assert.match(validateStructure('json', '{"a":')[0], /^JSON_INVALID/);
  assert.deepEqual(validateStructure('markdown', '# t\n```js\nx\n'), ['FENCE_UNCLOSED']);
  assert.deepEqual(validateStructure('code', 'function f() { return "}"; }'), []);
  assert.deepEqual(validateStructure('code', 'function f() { if (x) {'), ['BRACKET_UNCLOSED:{']);
  assert.deepEqual(validateStructure('text', ''), ['EMPTY']);
  assert.equal(kindFor('a/b.HTM'), 'html'); assert.equal(kindFor('x.kt'), 'code'); assert.equal(kindFor('x.bin', 'json'), 'json');
});

test('drafts: chunked writing, idempotent continuation, no publish on bad structure, atomic publish, effects never repeat', async () => {
  const dir = await tmp(); const drafts = new Drafts(join(dir, 'drafts')); const target = join(dir, 'out', 'page.html');
  await mkdir(join(dir, 'out')); await writeFile(target, 'OLD');
  const m = await drafts.begin('out/page.html', 'html');
  await drafts.append(m.id, 0, '<html><body><h1>Title</h1>');
  // the reply was cut off: the same chunk arrives again on continuation and is skipped
  assert.equal((await drafts.append(m.id, 0, '<html><body><h1>Title</h1>')).skipped, true);
  await assert.rejects(() => drafts.append(m.id, 2, 'x'), /Next chunk is seq 1/);
  const early = await drafts.publish(m.id, target);
  assert.deepEqual(early.issues, ['UNCLOSED:html']); assert.equal(await readFile(target, 'utf8'), 'OLD', 'target untouched');
  assert.equal((await drafts.effect(m.id, 'upload-cover', 'uploaded')).duplicate, false);
  assert.equal((await drafts.effect(m.id, 'upload-cover', 'again')).duplicate, true);
  const resume = await drafts.resume(m.id);
  assert.equal(resume.nextSeq, 1); assert.deepEqual(resume.effectsDone, ['upload-cover']); assert.match(resume.tail, /Title/);
  await drafts.append(m.id, 1, '<p>body</p></body></html>');
  const done = await drafts.publish(m.id, target);
  assert.deepEqual(done.issues, []); assert.equal(await readFile(target, 'utf8'), '<html><body><h1>Title</h1><p>body</p></body></html>');
  assert.equal((await readdir(join(dir, 'out'))).filter(n => n.endsWith('.tmp')).length, 0);
  await assert.rejects(() => drafts.append(m.id, 2, 'more'), /already published/);
  assert.equal((await drafts.list()).length, 1);
  await assert.rejects(() => drafts.meta('../../etc'), /Unknown draft id/);
});

test('isolated workspace (copy mode): writes stay in the copy; merge refuses conflicts and applies clean changes', async () => {
  const dir = await tmp(); const base = join(dir, 'proj'); await mkdir(base);
  await writeFile(join(base, 'a.txt'), 'A'); await writeFile(join(base, 'b.txt'), 'B');
  const wt = new Worktrees(join(dir, 'hoshino-isolated'), join(dir, 'state.json')); await wt.load();
  const w = await wt.create(base, 'edit a');
  assert.equal(w.mode, 'copy');
  await wt.bind(w.id, 'child-1'); assert.equal(wt.forSession('child-1').id, w.id);
  await writeFile(join(w.path, 'a.txt'), 'A2'); await writeFile(join(w.path, 'c.txt'), 'C');
  await writeFile(join(w.path, 'b.txt'), 'B2'); await writeFile(join(base, 'b.txt'), 'B-user');
  const d = await wt.diff(w.id);
  assert.deepEqual(d.changed, ['a.txt', 'b.txt', 'c.txt']); assert.deepEqual(d.conflicts, ['b.txt']);
  const refused = await wt.merge(w.id);
  assert.equal(refused.merged, false); assert.equal(await readFile(join(base, 'a.txt'), 'utf8'), 'A', 'nothing written on conflict');
  await writeFile(join(w.path, 'b.txt'), 'B');
  await writeFile(join(base, 'b.txt'), 'B');
  const ok = await wt.merge(w.id);
  assert.equal(ok.merged, true);
  assert.equal(await readFile(join(base, 'a.txt'), 'utf8'), 'A2'); assert.equal(await readFile(join(base, 'c.txt'), 'utf8'), 'C');
  assert.equal(wt.forSession('child-1'), undefined, 'merged copies no longer bind');
  const reloaded = new Worktrees(join(dir, 'hoshino-isolated'), join(dir, 'state.json')); await reloaded.load();
  assert.equal(reloaded.list()[0].merged, true);
  await reloaded.discard(w.id); assert.equal(existsSync(w.path), false);
});

test('isolated workspace (git mode): a real worktree on its own branch, carrying uncommitted changes', async t => {
  try { execFileSync('git', ['--version']); } catch { t.skip('git not installed'); return; }
  const dir = await tmp(); const base = join(dir, 'repo'); await mkdir(base);
  const git = (...a) => execFileSync('git', a, { cwd: base, env: { ...process.env, GIT_AUTHOR_NAME: 't', GIT_AUTHOR_EMAIL: 't@x', GIT_COMMITTER_NAME: 't', GIT_COMMITTER_EMAIL: 't@x' } }).toString();
  git('init', '-q'); await writeFile(join(base, 'f.txt'), 'one\n'); git('add', '.'); git('commit', '-qm', 'init');
  await writeFile(join(base, 'f.txt'), 'two\n');
  const wt = new Worktrees(join(dir, 'hoshino-isolated'), join(dir, 'state.json'));
  const w = await wt.create(base, 'task');
  assert.equal(w.mode, 'git'); assert.match(w.branch, /^hoshino\/iso-/);
  assert.equal(await readFile(join(w.path, 'f.txt'), 'utf8'), 'two\n');
  await writeFile(join(w.path, 'g.txt'), 'new\n');
  assert.deepEqual((await wt.diff(w.id)).changed, ['g.txt']);
  assert.equal((await wt.merge(w.id)).merged, true);
  assert.equal(await readFile(join(base, 'g.txt'), 'utf8'), 'new\n');
  await wt.discard(w.id);
  assert.doesNotMatch(git('worktree', 'list'), /hoshino-isolated/);
});

/** A scripted app server on the other end of an in-memory transport. */
function fakeServer(script) {
  let toClient; const closes = []; const sent = [];
  const transport = { send: line => { const m = JSON.parse(line); sent.push(m); script(m, out => setImmediate(() => toClient(JSON.stringify(out)))); }, onLine: f => { toClient = f; }, onClose: f => closes.push(f), close: () => closes.forEach(f => f('closed')) };
  return { transport, sent };
}

test(`external executor speaks ${PROTOCOL}: thread/turn/item mapping, approvals through the shared sheet, unknown requests refused`, async () => {
  const approvals = []; const progress = [];
  const { transport, sent } = fakeServer((m, reply) => {
    if (m.method === 'initialize') reply({ id: m.id, result: { userAgent: 'codex/test' } });
    if (m.method === 'thread/start') reply({ id: m.id, result: { thread: { id: 'th_1' } } });
    if (m.method === 'turn/start') {
      reply({ id: m.id, result: { turn: { id: 'tu_1' } } });
      reply({ method: 'item/started', params: { threadId: 'th_1', item: { id: 'it_1', type: 'commandExecution', command: ['npm', 'test'] } } });
      reply({ id: 900, method: 'item/commandExecution/requestApproval', params: { threadId: 'th_1', command: ['npm', 'test'], cwd: '/w', reason: 'run tests' } });
      reply({ id: 901, method: 'account/login', params: {} });
    }
    if (m.id === 900 && m.result) {
      reply({ method: 'item/completed', params: { threadId: 'th_1', item: { id: 'it_1', type: 'commandExecution', command: ['npm', 'test'], exitCode: 0 } } });
      reply({ method: 'item/completed', params: { threadId: 'th_1', item: { id: 'it_2', type: 'agentMessage', text: 'All tests pass.' } } });
      reply({ method: 'turn/completed', params: { threadId: 'th_1', turn: { id: 'tu_1', status: 'completed' } } });
    }
  });
  const server = new CodexAppServer('ws://pc.local:4500', '/w', 60_000, () => transport);
  const hooks = { approve: async r => { approvals.push(r); return true; }, progress: l => progress.push(l) };
  const result = await server.runTurn('run the tests', hooks);
  assert.equal(result.status, 'completed'); assert.equal(result.threadId, 'th_1'); assert.equal(result.message, 'All tests pass.');
  assert.deepEqual(approvals, [{ kind: 'command', command: 'npm test', cwd: '/w', reason: 'run tests', files: undefined }]);
  assert.deepEqual(sent.find(m => m.id === 900).result, { decision: 'accept' });
  assert.equal(sent.find(m => m.id === 901).error.code, -32601);
  assert.deepEqual(result.refused, ['account/login']);
  assert.equal(result.items.find(i => i.id === 'it_1').exitCode, 0);
  assert.ok(progress.some(l => l.includes('npm test') && l.includes('退出码 0')));
  assert.ok(sent.some(m => m.method === 'initialized'));
  server.close(); assert.equal(server.connected, false);
});

test('external executor: a declined approval is sent as decline; a failed handshake reports the locked protocol', async () => {
  const { transport, sent } = fakeServer((m, reply) => {
    if (m.method === 'initialize') reply({ id: m.id, result: {} });
    if (m.method === 'thread/start') reply({ id: m.id, result: { thread: { id: 't' } } });
    if (m.method === 'turn/start') { reply({ id: m.id, result: { turn: { id: 'u' } } }); reply({ id: 7, method: 'item/fileChange/requestApproval', params: { threadId: 't', changes: { 'a.ts': {} } } }); }
    if (m.id === 7) reply({ method: 'turn/completed', params: { threadId: 't', turn: { status: 'interrupted' } } });
  });
  const s = new CodexAppServer('ws://x', '/w', 60_000, () => transport);
  const r = await s.runTurn('g', { approve: async req => { assert.deepEqual(req.files, ['a.ts']); return false; }, progress: () => {} });
  assert.equal(r.status, 'interrupted'); assert.deepEqual(sent.find(m => m.id === 7).result, { decision: 'decline' });
  const bad = fakeServer((m, reply) => { if (m.method === 'initialize') reply({ id: m.id, error: { code: -32601, message: 'Method not found' } }); });
  const s2 = new CodexAppServer('ws://y', '/w', 60_000, () => bad.transport);
  await assert.rejects(() => s2.connect({ approve: async () => true, progress: () => {} }), new RegExp(PROTOCOL.replace('/', '\\/')));
});
