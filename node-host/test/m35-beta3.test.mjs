// M3.5 beta.3: empty optional tool arguments are "not given" (all tools, unified layer); the kernel reports why a
// configured model cannot be used instead of DSH's generic "Select an available model before sending a message."
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, readFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { dropEmptyOptionals, normalizeToolArguments } from '../dist/plugins/hoshino-stability/core.js';
import * as plugin from '../dist/plugins/hoshino-stability/index.js';
import { HookBus, SeamTaps } from '../dist/plugins/hoshino-unified/core.js';
import { apply as applyPhone, STEP_SCHEMA } from '../dist/plugins/android-phone/index.js';
import { checkSteps } from '../dist/plugins/android-phone/steps.js';
import { usableProviders, buildProviderRoutes } from '../dist/plugins/android-api/routes.js';
import AndroidCredentials from '../dist/plugins/android-credentials/index.js';

const DO_STEPS = { type: 'object', properties: { steps: { type: 'array', items: STEP_SCHEMA }, script: { type: 'string' }, goal: { type: 'string' }, app_label: { type: 'string' } } };

test('empty string, null and [] optional arguments are dropped; required ones stay as written', () => {
  const schema = { type: 'object', required: ['file_path', 'new_string'], properties: { file_path: { type: 'string' }, new_string: { type: 'string' }, note: { type: 'string' }, tags: { type: 'array', items: { type: 'string' } }, limit: { type: 'number' } } };
  const r = dropEmptyOptionals({ file_path: 'a.txt', new_string: '', note: '', tags: [], limit: null }, schema);
  assert.deepEqual(r.value, { file_path: 'a.txt', new_string: '' });
  assert.equal(r.dropped, 3);
  // Values that carry meaning are untouched: 0, false, non-empty strings, {}.
  assert.deepEqual(dropEmptyOptionals({ file_path: 'b', new_string: 'x', limit: 0, note: ' ', flag: false, extra: {} }, schema).value, { file_path: 'b', new_string: 'x', limit: 0, note: ' ', flag: false, extra: {} });
});

test('nested objects and arrays of objects are normalized with their own schema (phone_do_steps steps[].resource_id)', () => {
  const args = { steps: [{ action: 'tap', resource_id: '', ref: 'e12', target: null, expect: { text: '', quiet: true, app: null } }], script: '', goal: '', app_label: '设置' };
  const { value } = dropEmptyOptionals(args, DO_STEPS);
  assert.deepEqual(value, { steps: [{ action: 'tap', ref: 'e12', expect: { quiet: true } }], app_label: '设置' });
});

test('strict-mode style full argument list (every optional present as null / "") reduces to what was really given', () => {
  // OpenAI strict function calling makes optional fields required + nullable; models then send every key.
  const full = { steps: null, script: 'tap 设置\nback', goal: null, app_label: null };
  assert.equal(normalizeToolArguments(JSON.stringify(full), DO_STEPS), JSON.stringify({ script: 'tap 设置\nback' }));
  // Nothing to drop, not JSON, not an object, or no schema: the text is left exactly as it was.
  assert.equal(normalizeToolArguments('{"script":"back"}', DO_STEPS), undefined);
  assert.equal(normalizeToolArguments('{"script":', DO_STEPS), undefined);
  assert.equal(normalizeToolArguments('[1]', DO_STEPS), undefined);
  assert.equal(normalizeToolArguments('{"a":""}', undefined), undefined);
});

async function loadStability() {
  const home = await mkdtemp(join(tmpdir(), 'b3-'));
  const handlers = {}; const tools = {};
  const ctx = {
    androidBridge: { bootstrap: { home, selfHome: home }, call: async () => ({}) },
    on: (ev, fn) => { (handlers[ev] ??= []).push(fn); }, tools: { register: d => { tools[d.name] = d; } },
    webServer: { register: () => {} }, effect: f => f(), connection: { admit: () => ({}) },
    agents: { get: () => undefined }, llm: { stream: () => { throw Error('unexpected reroute'); } }, logger: { warn() {} },
  };
  const bus = new HookBus(); const taps = new SeamTaps();
  ctx.hoshinoUnified = { hooks: bus, taps, tap: (c, seam, fn, meta) => taps.attach(c, seam, fn, meta), component: () => () => {} };
  await plugin.apply(ctx);
  return { handlers, tools };
}
const collect = async it => { const out = []; for await (const c of it) out.push(c); return out; };

test('llm/stream: a tool call with empty optionals reaches DSH normalized, for every tool, even with repair switched off', async () => {
  const { handlers, tools } = await loadStability();
  await tools.stability.execute({ action: 'set_settings', settings: { repair: { enabled: false } } }, {});
  const options = { provider: 'p', model: 'gpt-6.2', sessionId: 's1', messages: [{ role: 'user', id: 'u1', content: [{ type: 'text', text: '打开设置' }], source: { kind: 'user' } }],
    tools: [{ name: 'phone_do_steps', description: 'd', parameters: DO_STEPS }, { name: 'config', description: 'c', parameters: { type: 'object', required: ['name'], properties: { name: { type: 'string' }, value: { type: 'string' } } } }] };
  const chunks = await collect(handlers['llm/stream'][0](options, () => (async function* () {
    yield { type: 'block-end', index: 0, block: { type: 'tool-call', id: 'c1', name: 'phone_do_steps', arguments: JSON.stringify({ steps: [{ action: 'tap', resource_id: '', ref: 'e3' }], script: '', goal: '', app_label: '设置' }) } };
    yield { type: 'block-end', index: 1, block: { type: 'tool-call', id: 'c2', name: 'config', arguments: '{"name":"modes.json","value":""}' } };
    yield { type: 'block-end', index: 2, block: { type: 'tool-call', id: 'c3', name: 'config', arguments: '{"name":"modes.json"}' } };
  })()));
  assert.deepEqual(JSON.parse(chunks[0].block.arguments), { steps: [{ action: 'tap', ref: 'e3' }], app_label: '设置' });
  // A one-of / "write when given" check elsewhere (hoshino-m2 config) no longer mistakes value:"" for a write.
  assert.deepEqual(JSON.parse(chunks[1].block.arguments), { name: 'modes.json' });
  assert.equal(chunks[2].block.arguments, '{"name":"modes.json"}', 'untouched when nothing is empty');
  const status = JSON.parse(await tools.stability.execute({ action: 'status' }, {}));
  assert.equal(status.counters.argsNormalized, 2);
});

function phonePlugin() {
  const tools = new Map(); const calls = [];
  const ctx = { on() {}, mobilePolicy: { options: new Map() }, tools: { register: t => tools.set(t.name, t) },
    androidBridge: { call: async (method, body) => { calls.push({ method, body: structuredClone(body) }); return { ok: true, screen: 'done' }; } },
    attachments: {}, llm: {}, agents: {}, systemPrompt: { context: () => {} } };
  applyPhone(ctx);
  return { tools, calls };
}
const exec = { agent: { id: 'sess-1' }, signal: new AbortController().signal };

test('phone_do_steps: steps with script:"" and goal:"" runs the steps; an empty resource_id is not a target', async () => {
  const { tools, calls } = phonePlugin();
  await tools.get('phone_do_steps').execute({ steps: [{ action: 'tap', resource_id: '', ref: 'e7' }], script: '', goal: '', app_label: '设置' }, exec);
  const steps = calls.find(c => c.method === 'phone' || c.body?.steps)?.body?.steps ?? calls.at(-1).body.steps;
  assert.deepEqual(steps, [{ action: 'tap', ref: 'e7' }]);
  await assert.rejects(tools.get('phone_do_steps').execute({ script: '', goal: '' }, exec), /Supply one of steps, script or goal/);
  await assert.rejects(tools.get('phone_do_steps').execute({ steps: [{ action: 'back' }], script: 'back' }, exec), /only one of steps, script or goal \(got steps, script\)/);
  // A type step keeps its text even when it is empty (Android reports what is wrong with it).
  assert.deepEqual(checkSteps([{ action: 'type', text: '', ref: '', expect: { text: '' } }]), [{ action: 'type', text: '' }]);
});

test('one malformed provider is left out instead of making every provider unavailable', () => {
  const good = { id: 'relay', type: 'openai-compatible', baseURL: 'https://api.example.cn/v1', apiKey: 'KEY_RELAY', models: ['gpt-6.2-sol'], metadata: { models: [{ id: 'gpt-6.2-sol', reasoning: true }] } };
  const skipped = [];
  const kept = usableProviders([{ ...good, id: 'Bad Id' }, { ...good, id: 'empty', models: [] }, good, { ...good }], (id, why) => skipped.push(`${id}:${why}`));
  assert.deepEqual(kept.map(p => p.id), ['relay']);
  assert.equal(skipped.length, 3);
  assert.ok(buildProviderRoutes(kept).map.relay);
  assert.throws(() => buildProviderRoutes([{ ...good, id: 'Bad Id' }, good]), /Invalid provider configuration/, 'the strict builder itself is unchanged');
});

test('android-credentials raises the reason Android gives for an empty credential; a key still resolves normally', async () => {
  const answers = { KEY_A: { value: 'sk-1', source: 'android-keystore' }, KEY_OPENAI_CODEX: { value: '', source: 'chatgpt-sign-in', error: '连不上 ChatGPT 授权服务，请检查网络后重试' }, KEY_B: { value: '', source: 'android-keystore' } };
  const creds = Object.create(AndroidCredentials.prototype);
  creds.ctx = { androidBridge: { call: async (_m, body) => answers[body.ref] } };
  assert.equal((await creds.resolve('KEY_A')).value, 'sk-1');
  await assert.rejects(creds.resolve('KEY_OPENAI_CODEX'), /连不上 ChatGPT 授权服务/);
  assert.equal((await creds.resolve('KEY_B')).value, '', 'no reason given: still answered as not set');
  assert.deepEqual(await creds.describe('KEY_OPENAI_CODEX'), { configured: false, source: 'android-keystore', writable: false });
});

test('source: DSH model check and the one-of check are where the report says', async () => {
  const controller = await readFile(new URL('../node_modules/@deepseek-ai/dsh-api-session-controller/lib/index.js', import.meta.url), 'utf8');
  assert.match(controller, /Select an available model before sending a message\./);
  const piAi = await readFile(new URL('../node_modules/@deepseek-ai/dsh-llm-pi-ai/lib/index.js', import.meta.url), 'utf8');
  assert.match(piAi, /error\.code === "MISSING_CREDENTIAL"\) return \[\]/);
});

test('real kernel: a provider whose credential failed answers model-unavailable with the Android reason; a bad sibling no longer takes the others down', { timeout: 120000 }, async t => {
  const { createServer } = await import('node:http'); const { spawn } = await import('node:child_process'); const { once } = await import('node:events'); const { mkdir, rm } = await import('node:fs/promises');
  const listen = async s => { s.listen(0, '127.0.0.1'); await once(s, 'listening'); return s.address().port; };
  const root = await mkdtemp(join(tmpdir(), 'b3k-')); const ws = join(root, 'w'); await mkdir(ws);
  const providers = [
    { id: 'Bad Id', type: 'openai-compatible', baseURL: 'https://x.example/v1', apiKey: 'KEY_BAD', models: ['m'] },
    { id: 'relay', type: 'openai-compatible', baseURL: 'https://api.example.cn/v1', apiKey: 'KEY_RELAY', models: ['gpt-6.2-sol'], metadata: { models: [{ id: 'gpt-6.2-sol', reasoning: true }] } },
    { id: 'openai-codex', type: 'openai-codex', baseURL: 'https://api.openai.com/v1', apiKey: 'KEY_OPENAI_CODEX', models: ['gpt-6.2-sol'], metadata: { models: [{ id: 'gpt-6.2-sol', reasoning: true }] } },
  ];
  const creds = { KEY_RELAY: { value: 'sk-relay', source: 't' }, KEY_OPENAI_CODEX: { value: '', source: 'chatgpt-sign-in', error: '连不上 ChatGPT 授权服务，请检查网络后重试' } };
  let ready; const kernelReady = new Promise(r => ready = r);
  const cb = createServer(async (req, res) => { let raw = ''; for await (const b of req) raw += b; const body = raw ? JSON.parse(raw) : {}; let result = {};
    if (req.url === '/providers') result = providers; if (req.url === '/credential') result = creds[body.ref] ?? { value: '', source: 't' }; if (req.url === '/ready') ready(body);
    res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(result)); });
  const cbPort = await listen(cb); let logs = '';
  const child = spawn(process.execPath, ['dist/node-host/src/main.js'], { stdio: ['pipe', 'pipe', 'pipe'] });
  child.stdout.on('data', b => logs += b); child.stderr.on('data', b => logs += b);
  child.stdin.end(JSON.stringify({ callbackPort: cbPort, callbackToken: 'x', workspace: ws, home: join(root, 'home') }) + '\n');
  t.after(async () => { if (child.exitCode === null) { const stopped = once(child, 'exit'); child.kill(); await stopped; } cb.closeAllConnections(); await new Promise(r => cb.close(r)); await rm(root, { recursive: true, force: true }); });
  const info = await Promise.race([kernelReady, new Promise((_, j) => setTimeout(() => j(new Error('kernel not ready: ' + logs)), 90000).unref())]);
  const base = `http://127.0.0.1:${info.port}`;
  const cookie = (await fetch(`${base}/mobile/connect?token=${info.token}`, { redirect: 'manual' })).headers.get('set-cookie').split(';')[0];
  const rpc = async (method, request) => (await (await fetch(`${base}/api/${method}`, { method: 'POST', headers: { Cookie: cookie, 'Content-Type': 'application/json' }, body: JSON.stringify({ type: 'client-request', rpcId: crypto.randomUUID(), method, payload: { args: { request } } }) })).json()).result;
  const sessionId = (await rpc('session/create', { cwd: ws })).value.sessionId;
  assert.equal((await rpc('session/selectModel', { sessionId, provider: 'relay', model: 'gpt-6.2-sol', reasoningEffort: 'high' })).ok, true, logs);
  const refused = await rpc('session/selectModel', { sessionId, provider: 'openai-codex', model: 'gpt-6.2-sol', reasoningEffort: 'high' });
  assert.equal(refused.ok, false); assert.equal(refused.error.code, 'session/model-unavailable');
  assert.equal(refused.error.message, '连不上 ChatGPT 授权服务，请检查网络后重试');
  assert.match(logs, /provider Bad Id left out/);
});
