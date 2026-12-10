// M3.5 beta.2: watchdog, approval policy and turn policy register their dsh middleware through the unified kernel.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { SeamTaps, TAP_SEAMS } from '../dist/plugins/hoshino-unified/core.js';
import { kernel } from '../dist/plugins/hoshino-unified/kernel.js';

// A minimal stand-in for a Cordis context: listeners run in registration order, middleware via next().
function fakeCtx() {
  const listeners = new Map();
  return {
    listeners,
    on(seam, fn, options) { const l = listeners.get(seam) ?? []; options?.prepend ? l.unshift(fn) : l.push(fn); listeners.set(seam, l); return () => { const i = l.indexOf(fn); if (i >= 0) l.splice(i, 1); }; },
    async run(seam, payload, core) { const l = listeners.get(seam) ?? []; const step = i => i < l.length ? l[i](payload, () => step(i + 1)) : core(); return step(0); },
  };
}

test('seam taps bind on the caller context in place, keep middleware order and pass results through unchanged', async () => {
  const taps = new SeamTaps(); const ctx = fakeCtx(); const order = [];
  ctx.on('tools/execute', async (e, next) => { order.push('direct-before'); return next(); });
  taps.attach(ctx, 'tools/execute', async (e, next) => { order.push('tap'); const r = await next(); return { ...r, wrapped: true }; }, { name: 'w', layer: 'lifecycle', component: 'watchdog-breaker' });
  ctx.on('tools/execute', async (e, next) => { order.push('direct-after'); return next(); });
  const r = await ctx.run('tools/execute', { name: 'bash' }, async () => ({ ok: 1 }));
  assert.deepEqual(order, ['direct-before', 'tap', 'direct-after']);
  assert.deepEqual(r, { ok: 1, wrapped: true });
  const d = taps.describe();
  assert.equal(d[0].seam, 'tools/execute'); assert.equal(d[0].taps[0].calls, 1); assert.equal(d[0].taps[0].component, 'watchdog-breaker');
});

test('seam taps count failures and rethrow them unchanged (sync and async), options such as prepend reach dsh', async () => {
  const taps = new SeamTaps(); const ctx = fakeCtx();
  const boom = new Error('policy exploded');
  taps.attach(ctx, 'tools/pre-execute', async () => { throw boom; }, { name: 'p', layer: 'lifecycle', component: 'approval-policy' });
  await assert.rejects(ctx.run('tools/pre-execute', {}, async () => 'core'), e => e === boom);
  taps.attach(ctx, 'agent/disposed', () => { throw new Error('sync fail'); }, { name: 's', layer: 'lifecycle', component: 'turn-policy', options: { prepend: true } });
  assert.throws(() => ctx.listeners.get('agent/disposed')[0]({}), /sync fail/);
  const p = taps.list('approval-policy')[0]; assert.equal(p.errors, 1); assert.equal(p.lastError, 'policy exploded');
  assert.equal(taps.list('turn-policy')[0].errors, 1);
});

test('seam taps reject unknown seams and dispose both the registry entry and the dsh listener', () => {
  const taps = new SeamTaps(); const ctx = fakeCtx();
  assert.throws(() => taps.attach(ctx, 'tools/whatever', () => {}, { name: 'x', layer: 'lifecycle', component: 'c' }), /Unknown seam/);
  const off = taps.attach(ctx, 'session/event', () => {}, { name: 'x', layer: 'lifecycle', component: 'c' });
  assert.equal(ctx.listeners.get('session/event').length, 1);
  off();
  assert.equal(ctx.listeners.get('session/event').length, 0); assert.equal(taps.list().length, 0);
  assert.ok(TAP_SEAMS.includes('tools/execute') && TAP_SEAMS.includes('agent/turn-stopping'));
});

test('the process-wide kernel exposes tap() and the three migrated plugins no longer hook these dsh seams directly', () => {
  assert.equal(typeof kernel.tap, 'function');
  const src = p => readFileSync(new URL('../../plugins/' + p, import.meta.url), 'utf8');
  const policy = src('android-policy/index.ts'), turn = src('hoshino-turn-policy/index.ts'), stab = src('hoshino-stability/index.ts');
  for (const seam of ['tools/pre-execute', 'tools/execute', 'fs/write-intent', 'fs/edit-intent']) assert.ok(!policy.includes(`ctx.on('${seam}'`), 'android-policy still hooks ' + seam);
  for (const seam of ['tools/pre-execute', 'tools/execute', 'tools/post-execute', 'agent/pre-step', 'agent/turn-stopping', 'agent/request-error', 'session/event', 'agent/disposed']) assert.ok(!turn.includes(`ctx.on('${seam}'`), 'turn-policy still hooks ' + seam);
  assert.ok(!stab.includes(`ctx.on('tools/execute'`), 'watchdog still hooks tools/execute directly');
  for (const s of [policy, turn]) assert.match(s, /inject = \[[^\]]*'hoshinoUnified'/);
  assert.match(stab, /component: 'watchdog-breaker'/); assert.match(policy, /component\('approval-policy'/); assert.match(turn, /component\('turn-policy'/);
});

// ---------------------------------------------------------------- LazyPluginManifest
import { LazyPluginManifest, LazyActivationError } from '../dist/plugins/hoshino-unified/lazy.js';

test('lazy manifest: a module loads on the first call to one of its tools, once, and reports state', async () => {
  const m = new LazyPluginManifest(); let loads = 0;
  m.define({ id: 'goals', title: 'g', tools: ['create_goal', 'get_goal'], plugins: ['goal'], load: async () => { loads++; } });
  assert.equal(m.state('goals'), 'idle'); assert.equal(m.moduleForTool('get_goal'), 'goals');
  assert.equal(await m.ensureTool('read'), undefined, 'tools outside the manifest never trigger a load');
  assert.equal(await m.ensureTool('get_goal'), 'goals');
  assert.equal(await m.ensureTool('create_goal'), undefined, 'already active');
  assert.equal(loads, 1); assert.equal(m.state('goals'), 'active');
  const row = m.list()[0]; assert.equal(row.activatedBy, 'tool:get_goal'); assert.equal(row.attempts, 1); assert.ok(row.loadedMs >= 0);
});

test('lazy manifest: concurrent first calls share one load and all wait for it', async () => {
  const m = new LazyPluginManifest(); let loads = 0; let release;
  const gate = new Promise(r => { release = r; });
  m.define({ id: 'subagents', title: 's', tools: ['subagent', 'list_agents'], plugins: [], load: async () => { loads++; await gate; } });
  const calls = [m.ensureTool('subagent'), m.ensureTool('list_agents'), m.activate('subagents'), m.ensureTool('subagent')];
  await new Promise(r => setTimeout(r, 10));
  assert.equal(m.state('subagents'), 'loading'); assert.equal(loads, 1);
  release();
  await Promise.all(calls);
  assert.equal(loads, 1); assert.equal(m.state('subagents'), 'active');
});

test('lazy manifest: a failing load rejects every waiter with the real cause, is recorded, and can be retried', async () => {
  const m = new LazyPluginManifest(); let fail = true; let loads = 0;
  m.define({ id: 'schedule', title: 's', tools: ['schedule_list'], plugins: [], load: async () => { loads++; await new Promise(r => setTimeout(r, 5)); if (fail) throw new Error('ENOENT dsh-schedule'); } });
  const results = await Promise.allSettled([m.ensureTool('schedule_list'), m.ensureTool('schedule_list')]);
  assert.equal(loads, 1);
  for (const r of results) { assert.equal(r.status, 'rejected'); assert.ok(r.reason instanceof LazyActivationError); assert.match(r.reason.message, /ENOENT dsh-schedule/); assert.equal(r.reason.moduleId, 'schedule'); }
  assert.equal(m.state('schedule'), 'failed'); assert.match(m.list()[0].error, /ENOENT/);
  fail = false;
  await m.ensureTool('schedule_list');
  assert.equal(m.state('schedule'), 'active'); assert.equal(m.list()[0].attempts, 2); assert.equal(m.list()[0].error, undefined);
});

test('lazy manifest: idle warm-up only touches modules that opted in and reports failures; definitions are checked', async () => {
  const m = new LazyPluginManifest(); const loaded = [];
  m.define({ id: 'a', title: 'a', tools: ['ta'], plugins: [], warm: 'idle', load: async () => { loaded.push('a'); } });
  m.define({ id: 'b', title: 'b', tools: ['tb'], plugins: [], warm: 'idle', load: async () => { throw new Error('bad module'); } });
  m.define({ id: 'c', title: 'c', tools: ['tc'], plugins: [], load: async () => { loaded.push('c'); } });
  const out = await m.warm();
  assert.deepEqual(loaded, ['a']);
  assert.deepEqual(out.map(o => [o.id, o.ok]), [['a', true], ['b', false]]); assert.match(out[1].error, /bad module/);
  assert.equal(m.state('c'), 'idle');
  assert.throws(() => m.define({ id: 'd', title: 'd', tools: ['ta'], plugins: [], load: async () => {} }), /already belongs/);
  assert.throws(() => m.define({ id: 'a', title: 'a', tools: [], plugins: [], load: async () => {} }), /already defined/);
  await assert.rejects(m.activate('nope'), /Unknown lazy module/);
});

test('main.ts routes the off-screen modules through the manifest and no longer swallows warm-up errors', () => {
  const main = readFileSync(new URL('../src/main.ts', import.meta.url), 'utf8');
  assert.match(main, /lazyGroup\('subagents'/); assert.match(main, /lazyGroup\('schedule'/); assert.match(main, /lazyGroup\('goals'/);
  assert.ok(!main.includes("optional background initialization deferred"), 'old catch-all that hid the error is gone');
  assert.equal(typeof kernel.lazy.activate, 'function');
});

// ---------------------------------------------------------------- external executor: verified download
import { downloadVerified, normalizeSha256, checkDownloadUrl } from '../dist/plugins/hoshino-unified/executor-setup.js';
import { createHash } from 'node:crypto';
import { mkdtemp, readFile as rf, stat } from 'node:fs/promises';
import { existsSync as ex } from 'node:fs';
import { tmpdir } from 'node:os';
import { join as pj } from 'node:path';

const bodyFetch = (bytes, status = 200) => async () => new Response(status === 200 ? bytes : 'nope', { status, headers: { 'content-length': String(bytes.length) } });

test('executor download is kept only when the SHA-256 matches; the file becomes executable', async () => {
  const dir = await mkdtemp(pj(tmpdir(), 'hoshino-exec-')); const bytes = Buffer.from('#!/bin/sh\necho codex\n');
  const sha = createHash('sha256').update(bytes).digest('hex');
  const r = await downloadVerified('https://example.org/codex', 'SHA256:' + sha.toUpperCase(), pj(dir, 'codex'), bodyFetch(bytes));
  assert.equal(r.sha256, sha); assert.equal(r.bytes, bytes.length);
  assert.deepEqual(await rf(pj(dir, 'codex')), bytes);
  assert.equal((await stat(pj(dir, 'codex'))).mode & 0o111, 0o111);
  assert.ok(!ex(pj(dir, 'codex.part')));
});

test('executor download with a wrong hash, an HTTP error or a bad address leaves nothing behind and says why', async () => {
  const dir = await mkdtemp(pj(tmpdir(), 'hoshino-exec-')); const bytes = Buffer.from('payload');
  await assert.rejects(downloadVerified('https://example.org/x', 'a'.repeat(64), pj(dir, 'codex'), bodyFetch(bytes)), /校验不一致/);
  assert.ok(!ex(pj(dir, 'codex')) && !ex(pj(dir, 'codex.part')));
  await assert.rejects(downloadVerified('https://example.org/x', 'a'.repeat(64), pj(dir, 'codex'), bodyFetch(bytes, 404)), /HTTP 404/);
  assert.ok(!ex(pj(dir, 'codex.part')));
  assert.throws(() => checkDownloadUrl('http://example.org/x'), /https/);
  assert.equal(checkDownloadUrl('http://127.0.0.1:9/x').hostname, '127.0.0.1');
  assert.throws(() => normalizeSha256('xyz'), /64/);
  let called = false;
  await assert.rejects(downloadVerified('ftp://h/x', 'a'.repeat(64), pj(dir, 'c2'), async () => { called = true; }), /https/);
  assert.equal(called, false, 'nothing is fetched for a rejected address');
});

test('external_executor offers test/download to the AI, enable stays with the user, and nothing is bundled', () => {
  const src = readFileSync(new URL('../../plugins/hoshino-unified/index.ts', import.meta.url), 'utf8');
  assert.match(src, /enum: \['status', 'configure', 'test', 'download', 'run', 'disconnect'\]/);
  assert.match(src, /path: '\/mobile\/executor'/);
  assert.match(src, /Only the user turns the executor on/);
  assert.ok(!/codex-(linux|android)[^'"]*\.(tar|zip|gz)/.test(src), 'no built-in download address');
});

test('a conflicting lazy declaration is atomic; caller edits cannot alter its registry', () => {
  const manifest = new LazyPluginManifest();
  const tools = ['known'];
  manifest.define({id:'a', title:'A', tools, plugins:[], load:async()=>{}});
  tools.push('after');
  manifest.list()[0].tools.push('through-status');
  assert.deepEqual(manifest.list()[0].tools, ['known']);
  assert.throws(()=>manifest.define({id:'b',title:'B',tools:['fresh','known'],plugins:[],load:async()=>{}}), /already belongs/);
  assert.equal(manifest.moduleForTool('fresh'), undefined);
  assert.throws(()=>manifest.define({id:'c',title:'C',tools:['twice','twice'],plugins:[],load:async()=>{}}), /listed twice/);
  assert.equal(manifest.moduleForTool('twice'), undefined);
});

test('synchronous lazy load errors can be retried without leaving a rejected cached promise', async () => {
  const manifest = new LazyPluginManifest();
  let requests = 0;
  manifest.define({id:'a',title:'A',tools:['a_tool'],plugins:[],load:()=>{
    if (++requests === 1) throw Error('synchronous failure');
    return Promise.resolve();
  }});
  const first = manifest.activate('a'), second = manifest.activate('a');
  assert.equal(first, second);
  await assert.rejects(first, /synchronous failure/);
  assert.equal(manifest.state('a'), 'failed');
  await manifest.activate('a');
  assert.equal(manifest.state('a'), 'active');
  assert.equal(requests, 2);
});
