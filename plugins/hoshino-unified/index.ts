// M3.5 unified kernel layer (Cordis plugin). dsh + Cordis stay the only resident kernel; this plugin is the single
// entry the six Hoshino layers register through. It binds the shared hook bus to dsh's original seams (no fork) and
// gives the AI one tool to read every layer's state and switches (kernel_status) and one to flip a switch
// (kernel_switch, approval like any other write). It also hosts the shared guards: operation keys (no replays),
// the virtual-screen lease, isolated workspaces for writing subagents, long-artifact drafts, and the optional
// external executor (a Codex App Server the user runs themselves).
import { defineTool } from '@deepseek-ai/dsh-tools';
import { join, relative, resolve, isAbsolute } from 'node:path';
import { readFile } from 'node:fs/promises';
import type { Context } from '../../node-host/src/platform.js';
import { kernel } from './kernel.js';
import { artifactTarget, Drafts, kindFor, opKeyOf, VIRTUAL_SCREEN_TOOL, atomicWrite, type ToolUse } from './core.js';
import { Worktrees } from './worktree.js';
import { CodexAppServer, PROTOCOL } from './codex.js';
import { downloadVerified } from './executor-setup.js';

export const name = 'hoshino-unified';
export const inject = ['androidBridge', 'tools', 'agents', 'webServer', 'connection'];
declare module '@deepseek-ai/cordis' { interface Context { hoshinoUnified: typeof kernel; hoshinoStudioIsolation: { ensure(sid:string, name:string):Promise<string> } } }

const text = { schema: { type: 'string' } as const, render: (_: unknown, value: string) => [{ type: 'text' as const, text: value }] };
const FILE_WRITE = new Set(['write', 'edit', 'apply_patch']);
const LEASE_MS = 90_000;

export async function apply(ctx: Context) {
  const bootstrap = ctx.androidBridge.bootstrap;
  const workspace = bootstrap.workspace;
  const home = bootstrap.selfHome ?? join(bootstrap.home, 'hoshino');
  kernel.switches.path = join(home, 'config', 'unified.json');
  kernel.ledger.path = join(home, 'state', 'operation-keys.json');
  const drafts = new Drafts(join(workspace, 'hoshino-drafts'));
  const worktrees = new Worktrees(join(workspace, 'hoshino-isolated'), join(home, 'state', 'isolated.json'));
  // Studio copies do not enter the ordinary agent-visible worktree list, and cannot be merged by another role.
  const studioTrees = new Worktrees(join(workspace, 'hoshino-isolated', 'studio'), join(home, 'custom-agents', '_isolation.json'));
  let studioLoaded:Promise<void>|undefined;
  ctx.provide('hoshinoStudioIsolation', {async ensure(sid, name) {
    await (studioLoaded ??= studioTrees.load());
    const found=studioTrees.forSession(sid); if(found) return found.path;
    const item=await studioTrees.create(workspace, '角色独立工作区：'+name.slice(0,64));
    await studioTrees.bind(item.id,sid);return item.path;
  }});
  const inWorkspace = (p: string) => {
    const full = isAbsolute(p) ? resolve(p) : resolve(workspace, p);
    const rel = relative(workspace, full);
    if (rel.startsWith('..') || isAbsolute(rel)) throw new Error('Path must be inside the workspace: ' + p);
    return full;
  };

  // ---------------------------------------------------------------- switches of the shared guards
  kernel.switches.define('opKeys', '副作用操作键防重放', true);
  kernel.switches.define('virtualScreenLease', '虚拟屏单租约互斥', true);
  kernel.switches.define('isolationGuard', '写子代理只能写自己的隔离副本', true);
  kernel.switches.define('externalExecutor', '外部执行器（用户自备的 Codex App Server）', false);
  await Promise.all([kernel.switches.load(), kernel.ledger.load(), worktrees.load()]).catch(error => ctx.logger.warn('unified state load: %s', error instanceof Error ? error.message.slice(0, 160) : 'error'));

  // ---------------------------------------------------------------- shared seams for every executor
  kernel.seams = {
    approve: async (r, signal) => {
      const res = await ctx.androidBridge.call<{ approved: boolean }>('approve', { kind: 'tool', sessionId: r.sessionId, tool: r.title, command: r.command ?? '', path: r.cwd, arguments: { files: r.files ?? [], reason: r.reason ?? '' } }, signal);
      return !!res?.approved;
    },
    progress: (sessionId, line) => { void ctx.androidBridge.call('context-notice', { sessionId, kind: 'executor', text: line.slice(0, 600) }, AbortSignal.timeout(10_000)).catch(() => undefined); },
    // The portable handoff record is owned by hoshino-m2 (export-handoff); reached through its Cordis service.
    handoff: async args => { const m2 = ctx.get('mobileM2' as any) as { invoke(a: string, b: unknown): Promise<any> } | undefined; if (!m2) throw new Error('Handoff service not ready'); return m2.invoke('export-handoff', args); },
  };
  kernel.registerExecutor({ id: 'dsh', title: '内置内核（DSH）', kind: 'native', status: () => ({ resident: true }) });

  // ---------------------------------------------------------------- bind the bus to dsh's seams
  const useOf = (exec: any): ToolUse => ({ name: String(exec.name), args: (exec.arguments ?? {}) as Record<string, any>, sessionId: String(exec.agent?.id ?? ''), callId: exec.callId ?? exec.id });
  ctx.on('tools/pre-execute', async (exec: any, next: () => Promise<any>) => {
    // LazyPluginManifest: the first call to a tool of a not-yet-loaded module loads it before the call is dispatched.
    try { await kernel.lazy.ensureTool(String(exec.name)); }
    catch (error) { return { kind: 'deny', reason: (error instanceof Error ? error.message : String(error)) + '。可以稍后用 kernel_activate 重试，或换一种做法。', info: { name: 'HoshinoUnified', code: 'LAZY_ACTIVATION_FAILED' } }; }
    const decision = await kernel.hooks.pre(useOf(exec));
    if (decision) return { kind: 'deny', reason: decision.deny, info: { name: 'HoshinoUnified', code: decision.code } };
    return next();
  }, { prepend: true } as any);
  ctx.on('tools/post-execute', async (exec: any, result: any, next: () => Promise<any>) => {
    const decision = await next();
    const content = Array.isArray(result?.content) ? result.content : [];
    const failures = await kernel.hooks.emit('PostToolUse', { ...useOf(exec), ok: !result?.isError, text: content.filter((b: any) => b?.type === 'text').map((b: any) => String(b.text)).join('\n').slice(0, 4000) });
    if (failures.length) ctx.logger.warn('PostToolUse hook failed: %s', failures.join('; ').slice(0, 300));
    return decision;
  });
  ctx.on('agent/request-error', async (payload: any, next: () => Promise<any>) => {
    await kernel.hooks.emit('OnError', { sessionId: String(payload?.agent?.id ?? ''), code: payload?.failure?.code, status: payload?.failure?.status, message: String(payload?.failure?.message ?? '').slice(0, 300) });
    return next();
  });
  ctx.on('agent/turn-stopping', async ({ agent }: any) => { await kernel.hooks.emit('OnStop', { sessionId: String(agent?.id ?? '') }); });
  ctx.on('agent/disposed', ({ agent }: any) => { kernel.leases.releaseAll(String(agent?.id ?? '')); });
  kernel.bound = true;
  ctx.effect(() => () => { kernel.bound = false; });

  // ---------------------------------------------------------------- built-in hooks
  const off: Array<() => void> = [];
  off.push(kernel.hooks.on('PreToolUse', async (u: ToolUse) => {
    const key = opKeyOf(u.args); if (!key) return;
    const done = kernel.ledger.find(u.name, key);
    if (done) return { deny: `这一步（${u.name}，操作键 ${key}）已经执行过，不会重复执行。上次回执：${done.receipt || '（无文字回执）'}。需要再做一次就换一个新的操作键。`, code: 'OP_ALREADY_DONE' };
  }, { name: 'operation-key replay guard', layer: 'signals', order: 10, switch: 'opKeys' }));
  off.push(kernel.hooks.on('PostToolUse', async (u: any) => {
    const key = opKeyOf(u.args); if (!key || !u.ok) return;
    await kernel.ledger.complete({ key, tool: u.name, sessionId: u.sessionId, receipt: u.text });
  }, { name: 'operation-key ledger', layer: 'signals', switch: 'opKeys' }));
  off.push(kernel.hooks.on('PreToolUse', (u: ToolUse) => {
    if (!VIRTUAL_SCREEN_TOOL.test(u.name) || !u.sessionId) return;
    const got = kernel.leases.acquire('virtual-screen', u.sessionId, LEASE_MS);
    if (!got.ok) return { deny: `虚拟屏正被另一个任务使用（约 ${Math.ceil((got.heldBy.until - Date.now()) / 1000)} 秒后自动释放）。先做不需要屏幕的步骤，或等它结束后再试。`, code: 'VSCREEN_BUSY' };
  }, { name: 'virtual-screen lease', layer: 'agents', order: 20, switch: 'virtualScreenLease' }));
  off.push(kernel.hooks.on('OnStop', (p: any) => { kernel.leases.releaseAll(p.sessionId); }, { name: 'release leases at turn end', layer: 'agents' }));
  off.push(kernel.hooks.on('PreToolUse', (u: ToolUse) => {
    if (!FILE_WRITE.has(u.name)) return;
    const w = worktrees.forSession(u.sessionId); if (!w) return;
    const target = String(u.args.file_path ?? u.args.path ?? '');
    const full = isAbsolute(target) ? resolve(target) : resolve(w.path, target);
    const rel = relative(w.path, full);
    if (rel.startsWith('..') || isAbsolute(rel)) return { deny: `这个子任务只能写自己的隔离副本 ${w.path}（用该目录下的路径）。合并回原项目由主任务用 isolated_workspace merge 完成。`, code: 'ISOLATION_OUTSIDE' };
  }, { name: 'isolated workspace write guard', layer: 'agents', order: 15, switch: 'isolationGuard' }));
  ctx.effect(() => () => { off.splice(0).forEach(f => f()); });

  // ---------------------------------------------------------------- components owned here
  off.push(kernel.component('lifecycle-hooks', 'lifecycle', '统一生命周期钩子（PreToolUse / PostToolUse / OnError / PreCompaction / OnStop）', ['plugins/hoshino-unified/core.ts', 'plugins/hoshino-unified/index.ts'], { status: () => ({ bound: kernel.bound }) }));
  off.push(kernel.component('operation-keys', 'signals', '副作用操作键防重放', ['plugins/hoshino-unified/core.ts'], { status: () => ({ recorded: kernel.ledger.size }) }));
  off.push(kernel.component('artifact-drafts', 'signals', '长产物草稿、结构校验与原子发布', ['plugins/hoshino-unified/core.ts'], { status: () => ({ root: 'hoshino-drafts/' }) }));
  off.push(kernel.component('virtual-screen-lease', 'agents', '虚拟屏单租约', ['plugins/hoshino-unified/core.ts'], { status: () => ({ leases: kernel.leases.list().map(l => ({ holder: l.holder, secondsLeft: Math.ceil((l.until - Date.now()) / 1000) })) }) }));
  off.push(kernel.component('command-receipts', 'signals', '命令真实退出码回执', ['plugins/android-subprocess/receipt.ts', 'plugins/android-subprocess/index.ts']));
  off.push(kernel.component('render-inspect', 'signals', '渲染自检（inspect_render：SVG/HTML 几何与裁切错误码、渲染进程崩溃后重建一次、视觉复核压图）', ['app/src/main/java/app/hoshino/harness/core/OfflineRender.kt', 'app/src/main/java/app/hoshino/harness/core/M35Browser.kt'], { note: '渲染在系统 WebView 的独立渲染进程里完成；单独的 App 子进程 Worker 未做。' }));
  off.push(kernel.component('isolated-workspaces', 'agents', '写子代理隔离副本（git worktree / 拷贝）', ['plugins/hoshino-unified/worktree.ts'], { status: () => ({ open: worktrees.list().filter(w => !w.merged).length }) }));

  off.push(kernel.component('lazy-manifest', 'agents', '非首屏模块按需激活（子代理池、定时调度、长目标）', ['plugins/hoshino-unified/lazy.ts', 'node-host/src/main.ts'], { status: () => ({ modules: kernel.lazy.list().map(m => ({ id: m.id, state: m.state, ...(m.error ? { error: m.error } : {}) })) }), note: 'MCP 目录与唤醒、渲染仍随启动加载，未纳入按需激活。' }));

  // ---------------------------------------------------------------- external executor (optional)
  const executorConfig = join(home, 'config', 'executor.json');
  let codex: CodexAppServer | undefined;
  let endpoint = '';
  try { endpoint = String(JSON.parse(await readFile(executorConfig, 'utf8')).endpoint ?? ''); } catch { endpoint = ''; }
  kernel.registerExecutor({ id: 'codex-app-server', title: '外部执行器（Codex App Server）', kind: 'external',
    status: () => ({ enabled: kernel.switches.get('externalExecutor'), protocol: PROTOCOL, endpoint: endpoint ? endpoint.replace(/\/\/[^@/]*@/, '//***@') : null, connected: !!codex?.connected, idleSeconds: codex?.lastUsed ? Math.round((Date.now() - codex.lastUsed) / 1000) : null }) });
  off.push(kernel.component('external-executor', 'executors', '外部执行器桥（不随 App 打包，连用户自己的服务）', ['plugins/hoshino-unified/codex.ts'], { status: () => kernel.executors.get('codex-app-server')!.status(), note: '不内置任何二进制；设置页可填地址、测试连接，或从用户给的地址下载并校验 SHA-256。' }));
  ctx.effect(() => () => { codex?.close(); });

  // ---------------------------------------------------------------- tools
  ctx.tools.register(defineTool({ name: 'kernel_status',
    description: 'Show the unified kernel: its six layers with the components and files behind each, live counters, lifecycle hook handlers, dsh seam taps (watchdog, approval policy, turn policy) with call/error counts, switches, executors, leases and isolated workspaces. Read-only.',
    parameters: { layer: { type: 'string', description: 'Optional layer id to show only one: prefix, dialect, lifecycle, agents, signals, executors' } }, output: text,
    async execute(args: any) {
      const layers = kernel.layers.snapshot(kernel.switches).filter(l => !args.layer || l.id === args.layer);
      return JSON.stringify({ kernel: 'dsh + cordis (resident)', layers, hooks: kernel.hooks.describe(), lazyModules: kernel.lazy.list(), seamTaps: kernel.taps.describe(), switches: kernel.switches.list(),
        executors: [...kernel.executors.values()].map(e => ({ id: e.id, title: e.title, kind: e.kind, ...e.status() })) }, null, 1);
    } }) as any);
  ctx.tools.register(defineTool({ name: 'kernel_activate',
    description: 'Load an on-demand kernel module now (normally it loads by itself the first time one of its tools is called). Modules: subagents (subagent, fork_agent, list_subagent_models, interrupt_agent, list_agents, send_message), schedule (schedule_create, schedule_list, schedule_update, schedule_delete), goals (create_goal, get_goal, update_goal). Returns the module states; a failed load returns its real error.',
    parameters: { module: { type: 'string', required: true, description: 'subagents, schedule or goals' } }, output: text,
    async execute(args: any) { await kernel.lazy.activate(String(args.module ?? ''), 'kernel_activate'); return JSON.stringify({ ok: true, modules: kernel.lazy.list().map(m => ({ id: m.id, state: m.state })) }); } }) as any);
  ctx.tools.register(defineTool({ name: 'kernel_switch',
    description: 'Turn one unified-kernel switch on or off (ids from kernel_status). Takes effect immediately and is remembered.',
    parameters: { switch: { type: 'string', required: true }, enabled: { type: 'boolean', required: true } }, output: text,
    async execute(args: any) { await kernel.switches.set(String(args.switch), args.enabled === true); return JSON.stringify({ ok: true, switch: args.switch, enabled: kernel.switches.get(String(args.switch)) }); } }) as any);

  ctx.tools.register(defineTool({ name: 'artifact',
    description: 'Write a long file safely in chunks. begin(path, kind?) → draft_id; append(draft_id, seq, content) adds chunk seq 0,1,2… (a chunk already written is skipped, so a cut-off reply can simply continue); validate checks structure (HTML/SVG tags, JSON, Markdown fences, code brackets) and returns compact error codes; publish validates then atomically replaces the target (nothing is written when it fails); resume shows next seq, the tail and side effects already done; effect(draft_id, key, evidence) records a side effect so it is never repeated; list; discard.',
    parameters: { action: { type: 'string', enum: ['begin', 'append', 'validate', 'publish', 'resume', 'effect', 'list', 'discard'], required: true }, path: { type: 'string' }, kind: { type: 'string', enum: ['html', 'svg', 'json', 'markdown', 'code', 'text'] }, draft_id: { type: 'string' }, seq: { type: 'number' }, content: { type: 'string' }, key: { type: 'string' }, evidence: { type: 'string' }, force: { type: 'boolean', description: 'publish even with structure errors (only when the user asked for it)' } },
    output: text,
    async execute(args: any, exec) {
      const id = String(args.draft_id ?? '');
      const isolated = kernel.switches.get('isolationGuard') ? worktrees.forSession(String(exec.agent?.id ?? '')) : undefined;
      const target = async (path: string) => artifactTarget(isolated?.path ?? workspace,
        isAbsolute(path) ? path : resolve(workspace, path));
      switch (args.action) {
        case 'begin': { const path = await target(String(args.path ?? '')); const m = await drafts.begin(relative(workspace, path), kindFor(path, args.kind)); return JSON.stringify({ draft_id: m.id, target: m.target, kind: m.kind, next_seq: 0 }); }
        case 'append': { if (typeof args.content !== 'string' || !Number.isInteger(args.seq)) throw new Error('append needs seq (integer) and content'); const r = await drafts.append(id, args.seq, args.content); return JSON.stringify({ draft_id: id, seq: args.seq, skipped: r.skipped, ...(r.skipped && !r.sameContent ? { warning: 'This seq was already written with different content; the original is kept.' } : {}), next_seq: r.meta.chunks.length }); }
        case 'validate': return JSON.stringify({ draft_id: id, issues: await drafts.validate(id) });
        case 'publish': { const m = await drafts.meta(id); const r = await drafts.publish(id, await target(m.target), args.force === true); return JSON.stringify(r.meta.published && !r.already ? { published: m.target, sha256: r.meta.published.sha256, issues: r.issues } : r.already ? { published: m.target, sha256: r.meta.published?.sha256, already: true } : { published: false, issues: r.issues, hint: 'Fix with more chunks or discard; the target file was not touched.' }); }
        case 'resume': return JSON.stringify(await drafts.resume(id,target));
        case 'effect': { const r = await drafts.effect(id, String(args.key ?? ''), String(args.evidence ?? '')); return JSON.stringify({ draft_id: id, key: args.key, duplicate: r.duplicate, effects_done: r.meta.effects.map(e => e.key) }); }
        case 'list': return JSON.stringify((await drafts.list()).slice(0, 30).map(m => ({ draft_id: m.id, target: m.target, kind: m.kind, chunks: m.chunks.length, published: !!m.published })));
        case 'discard': await drafts.discard(id); return JSON.stringify({ discarded: id });
        default: throw new Error('Unknown action');
      }
    } }) as any);

  ctx.tools.register(defineTool({ name: 'isolated_workspace',
    description: 'Give a writing subagent its own copy of a project folder (git worktree when possible, otherwise a copy). create(path, task) → id and folder; bind(id, session_id) restricts that subagent\'s write/edit/apply_patch to its copy; diff(id) lists changed files and conflicts; merge(id) copies changes back only when the original did not change the same files; discard(id); list.',
    parameters: { action: { type: 'string', enum: ['create', 'bind', 'diff', 'merge', 'discard', 'list'], required: true }, path: { type: 'string' }, task: { type: 'string' }, id: { type: 'string' }, session_id: { type: 'string' } },
    output: text,
    async execute(args: any) {
      switch (args.action) {
        case 'create': { const w = await worktrees.create(inWorkspace(String(args.path ?? '.')), String(args.task ?? '').slice(0, 300)); return JSON.stringify({ id: w.id, folder: w.path, mode: w.mode, hint: 'Tell the subagent to work only in this folder, then bind its session id.' }); }
        case 'bind': return JSON.stringify((({ manifest, ...w }) => w)(await worktrees.bind(String(args.id), String(args.session_id ?? ''))));
        case 'diff': return JSON.stringify(await worktrees.diff(String(args.id)));
        case 'merge': return JSON.stringify(await worktrees.merge(String(args.id)));
        case 'discard': await worktrees.discard(String(args.id)); return JSON.stringify({ discarded: args.id });
        case 'list': return JSON.stringify(worktrees.list());
        default: throw new Error('Unknown action');
      }
    } }) as any);

  // Shared by the external_executor tool and the settings page (/mobile/executor): one code path, same errors.
  const downloadDir = join(home, 'executors');
  const executorControl = async (args: any, exec?: any) => {
    const sessionId = String(exec?.agent?.id ?? '');
    switch (args.action) {
      case 'status': return { ...kernel.executors.get('codex-app-server')!.status(), downloadDir };
      case 'disconnect': codex?.close(); codex = undefined; return { disconnected: true };
      case 'enable': await kernel.switches.set('externalExecutor', args.enabled === true); return { enabled: kernel.switches.get('externalExecutor') };
      case 'configure': {
        const e = String(args.endpoint ?? '').trim();
        if (!/^wss?:\/\/[^\s]+$/.test(e) && !/^\/[^\s]+$/.test(e)) throw new Error('地址需要是 ws://主机:端口（或 wss://），或者本机可执行文件的绝对路径');
        endpoint = e; codex?.close(); codex = undefined;
        await atomicWrite(executorConfig, JSON.stringify({ endpoint, protocol: PROTOCOL }));
        return { configured: true, protocol: PROTOCOL, enabled: kernel.switches.get('externalExecutor') };
      }
      case 'test': {
        if (!endpoint) throw new Error('还没有填写执行器地址');
        const probe = new CodexAppServer(endpoint, workspace, 30_000);
        const started = Date.now();
        try {
          const info = await probe.connect({ approve: async () => false, progress: () => undefined });
          return { ok: true, protocol: PROTOCOL, ms: Date.now() - started, server: info?.serverInfo ?? info?.userAgent ?? info ?? null };
        } finally { probe.close(); }
      }
      case 'download': {
        const name = String(args.name ?? 'codex').replace(/[^A-Za-z0-9._-]/g, '').slice(0, 64) || 'codex';
        const r = await downloadVerified(args.url, args.sha256, join(downloadDir, name), fetch, exec?.signal);
        if (args.use !== false) { endpoint = r.path; codex?.close(); codex = undefined; await atomicWrite(executorConfig, JSON.stringify({ endpoint, protocol: PROTOCOL, sha256: r.sha256 })); }
        return { downloaded: true, path: r.path, bytes: r.bytes, sha256: r.sha256, inUse: args.use !== false };
      }
      case 'run': {
        if (!kernel.switches.get('externalExecutor')) throw new Error('External executor is off. Ask the user to enable it (kernel_switch externalExecutor true) first.');
        if (!endpoint) throw new Error('No external executor configured yet (external_executor configure).');
        const goal = String(args.goal ?? '').trim(); if (!goal) throw new Error('run needs a goal');
        codex ??= new CodexAppServer(endpoint, workspace);
        const hooks = { approve: (r: any) => kernel.seams!.approve({ sessionId, kind: r.kind, title: r.kind === 'command' ? 'external_executor:command' : 'external_executor:file', command: r.command, cwd: r.cwd, files: r.files, reason: r.reason }, exec?.signal), progress: (line: string) => kernel.seams!.progress(sessionId, line) };
        const cwd = args.cwd ? inWorkspace(String(args.cwd)) : workspace;
        const result = await codex.runTurn(goal, hooks, { threadId: args.thread_id ? String(args.thread_id) : undefined, cwd, signal: exec?.signal });
        const completed = result.items.filter(i => i.status === 'completed' && i.id && /^[A-Za-z0-9._-]{1,64}$/.test(i.id)).slice(0, 30).map(i => ({ id: i.id, evidence: i.type === 'commandExecution' ? `${i.command ?? ''} → exit ${i.exitCode ?? '?'}` : i.type === 'fileChange' ? 'files: ' + (i.files ?? []).join(', ') : (i.text ?? i.type).slice(0, 300) }));
        let handoff: { path: string } | undefined;
        try { handoff = await kernel.seams!.handoff({ goal, completed }); } catch (error) { ctx.logger.warn('handoff write failed: %s', error instanceof Error ? error.message.slice(0, 160) : 'error'); }
        return { status: result.status, thread_id: result.threadId, turn_id: result.turnId, message: result.message.slice(0, 6000), steps: result.items.length, refused_requests: result.refused, handoff: handoff?.path ?? null };
      }
      default: throw new Error('Unknown action');
    }
  };
  ctx.tools.register(defineTool({ name: 'external_executor',
    description: `Optional external executor: a Codex App Server the user runs themselves (${PROTOCOL}; not bundled). status; configure(endpoint) with ws://host:port of the user's computer or the path of an installed executable; test checks the handshake; download(url, sha256, name?) fetches an executable from an address the user gave and keeps it only when its SHA-256 matches; run(goal, thread_id?) runs one turn there, with its approvals shown in the app's approval sheet and its steps as progress, then writes a portable handoff record; disconnect. Off until the user enables the externalExecutor switch (also in Settings).`,
    parameters: { action: { type: 'string', enum: ['status', 'configure', 'test', 'download', 'run', 'disconnect'], required: true }, endpoint: { type: 'string' }, url: { type: 'string' }, sha256: { type: 'string' }, name: { type: 'string' }, goal: { type: 'string' }, thread_id: { type: 'string' }, cwd: { type: 'string' } },
    output: text,
    async execute(args: any, exec: any) { if (args.action === 'enable') throw new Error('Only the user turns the executor on (Settings or kernel_switch with approval).'); return JSON.stringify(await executorControl(args, exec)); } }) as any);
  ctx.effect(() => ctx.webServer.register({ kind: 'exact', path: '/mobile/executor', handler: async (req: any, res: any) => {
    if (req.method !== 'POST' || 'rejection' in ctx.connection.admit(req)) { res.writeHead(403).end(); return; }
    try {
      let raw = ''; for await (const chunk of req) { raw += chunk; if (raw.length > 65536) throw Error('Request too large'); }
      const input = JSON.parse(raw || '{}');
      if (input.action === 'run') throw new Error('run is only available to the agent');
      const value = await executorControl(input);
      res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(value));
    } catch (error) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: (error instanceof Error ? error.message : String(error)).slice(0, 500) }));
    }
  } }) as any);

  ctx.provide('hoshinoUnified', kernel);
}
