// M3.5 unified kernel layer (Cordis plugin). dsh + Cordis stay the only resident kernel; this plugin is the single
// entry the six Hoshino layers register through. It binds the shared hook bus to dsh's original seams (no fork) and
// gives the AI one tool to read every layer's state and switches (kernel_status) and one to flip a switch
// (kernel_switch, approval like any other write). It also hosts the shared guards: operation keys (no replays),
// the virtual-screen lease, isolated workspaces for writing subagents, long-artifact drafts, and the optional
// Codex App Server driver (B mode, open once its live 6-gate capability check passes) plus external_executor delegation.

import { defineTool } from '@deepseek-ai/dsh-tools';
import { join, relative, resolve, isAbsolute } from 'node:path';
import type { Context } from '../../node-host/src/platform.js';
import { type Driver } from './sessions.js';
import { kernel } from './kernel.js';
import { artifactTarget, kindFor } from './core.js';
import { classifyEndpoint, CodexAppServer, MIN_SERVER_VERSION, PROTOCOL, redactError, SERVER_VERSION } from './codex.js';
import { downloadVerified } from './executor-setup.js';

import { prepareDriver } from './driver-settings.js';
import { attachDriverLane } from './driver-lane.js';

export const name = 'hoshino-unified';

export const inject = ['androidBridge', 'tools', 'agents', 'webServer', 'connection'];

declare module '@deepseek-ai/cordis' { interface Context { hoshinoUnified: typeof kernel; hoshinoStudioIsolation: { ensure(sid:string, name:string):Promise<string> } } }

const text = { schema: { type: 'string' } as const, render: (_: unknown, value: string) => [{ type: 'text' as const, text: value }] };

export async function apply(ctx: Context) {
  const binding = await prepareDriver(ctx);
  attachDriverLane(binding);
  const {
    worktrees, workspace, drafts, inWorkspace, home, checkHasToken, needsCredential,
    sessions, available, gateReason, probeB, disconnectDelegates, configureEndpoint, delegated,
  } = binding;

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
  const buildStatus = async (sid: string) => {
    const epoch = binding.configEpoch;
    const cls = classifyEndpoint(binding.endpoint);
    const hasToken = binding.endpoint ? await checkHasToken(binding.endpoint) : false;
    if (epoch !== binding.configEpoch) throw Error('配置已更新，请刷新状态');
    const canAutoProbe = cls.eligibleForB && (!needsCredential(binding.endpoint) || hasToken);
    return {
      ...kernel.executors.get('codex-app-server')!.status(),
      downloadDir,
      hasSession: !!sid,
      driver: sid ? sessions.driver(sid) : sessions.defaultDriver(),
      selectedDriver: sid ? sessions.selected(sid) : sessions.selectedDefault(),
      selectedDefault: sessions.selectedDefault(),
      defaultDriver: sessions.defaultDriver(),
      available: available() && canAutoProbe,
      canAutoProbe,
      endpointKind: cls.kind,
      eligibleForB: cls.eligibleForB,
      requiresToken: cls.requiresToken,
      hasToken,
      reason: gateReason(),
      lastTurnError: binding.lastTurnError || null,
      probe: binding.probeState && binding.probeState.endpoint === binding.endpoint ? binding.probeState : null,
      version: SERVER_VERSION,
      minVersion: MIN_SERVER_VERSION,
    };
  };

  const ensureBVerified = async () => {
    const epoch = binding.configEpoch;
    if (available() && (!needsCredential(binding.endpoint) || await checkHasToken(binding.endpoint)) && epoch === binding.configEpoch && available()) return;
    const result = await probeB();
    if (!result.ok) throw new Error(result.reason || 'B 模式门禁校验未通过');
  };

  const executorControl = async (args: any, exec?: any) => {
    const sessionId = String(exec?.agent?.id ?? '');
    switch (args.action) {
      case 'select': {
        if (exec) throw new Error('只能由用户切换内核');
        const sid = String(args.sessionId ?? '');
        const driver = String(args.driver ?? '') as Driver;
        if (driver === 'B') await ensureBVerified();
        const agent = ctx.agents.get(sid as any);
        await sessions.select(sid, driver, () => { if (agent?.status === 'running') agent.cancel({ kind: 'user' }, { keepInbox: true }); });
        return { driver: sessions.driver(sid), available: available(), probe: binding.probeState };
      }
      case 'set_default': {
        if (exec) throw new Error('只能由用户修改默认内核');
        const driver = String(args.driver ?? '') as Driver;
        if (driver === 'B') await ensureBVerified();
        sessions.setDefaultDriver(driver);
        return { defaultDriver: sessions.defaultDriver(), available: available(), probe: binding.probeState };
      }
      case 'probe': {
        if (exec) throw new Error('只能由用户触发 B 门禁检测');
        const result = await probeB();
        const sid = String(args.sessionId ?? '');
        const status = await buildStatus(sid);
        if (result !== binding.probeState || status.probe !== result) throw Error('检测已更新，请刷新状态');
        return { ...status, ok: result.ok };
      }
      case 'status': {
        const sid = exec ? sessionId : String(args.sessionId ?? '');
        return buildStatus(sid);
      }
      case 'disconnect': disconnectDelegates(); return { disconnected: true };
      case 'enable': await kernel.switches.set('externalExecutor', args.enabled === true); return { enabled: kernel.switches.get('externalExecutor') };
      case 'configure': {
        const e = String(args.endpoint ?? '').trim();
        if (!/^wss?:\/\/[^\s]+$/.test(e) && !/^\/[^\s]+$/.test(e)) throw new Error('地址需要是 ws://主机:端口（或 wss://），或者本机可执行文件的绝对路径');
        if (/^wss?:/.test(e)) {
          const url = new URL(e);
          if (url.username || url.password || url.search || url.hash) throw new Error('地址不能包含凭据、查询或片段');
        }
        const cls = classifyEndpoint(e);
        if (cls.kind === 'invalid') throw new Error(cls.reason ?? '地址无效');
        const committed = await configureEndpoint(e, undefined, exec ? undefined : args.credentialVersion);
        return {
          ...committed,
          configured: true,
          protocol: PROTOCOL,
          enabled: kernel.switches.get('externalExecutor'),
          endpointKind: cls.kind,
          eligibleForB: cls.eligibleForB,
          requiresToken: cls.requiresToken,
          available: false,
          reason: gateReason(),
        };
      }
      case 'test': {
        if (!binding.endpoint) throw new Error('还没有填写执行器地址');
        const cls = classifyEndpoint(binding.endpoint);
        if (cls.eligibleForB) {
          const result = await probeB();
          if (!result.ok) throw new Error(result.reason);
          return {
            ok: true,
            protocol: PROTOCOL,
            ms: result.latencyMs,
            server: result.userAgent || result.serverVersion || null,
            bModeReady: true,
            probe: result,
          };
        }
        const probe = new CodexAppServer(binding.endpoint, workspace, 30_000);
        probe.clientVersion=ctx.androidBridge.release.info.appVersion;
        const started = Date.now();
        try {
          const info = await probe.connect({ approve: async () => false, progress: () => undefined });
          return {
            ok: true,
            protocol: PROTOCOL,
            ms: Date.now() - started,
            server: info?.serverInfo ?? info?.userAgent ?? info ?? null,
            bModeReady: false,
            note: cls.reason,
          };
        } finally { probe.close(); }
      }
      case 'download': {
        const name = String(args.name ?? 'codex').replace(/[^A-Za-z0-9._-]/g, '').slice(0, 64) || 'codex';
        const r = await downloadVerified(args.url, args.sha256, join(downloadDir, name), fetch, exec?.signal);
        if (args.use !== false) {
          await configureEndpoint(r.path, r.sha256);
        }
        return { downloaded: true, path: r.path, bytes: r.bytes, sha256: r.sha256, inUse: args.use !== false };
      }
      case 'run': {
        if (!kernel.switches.get('externalExecutor')) throw new Error('External executor is off. Ask the user to enable it (kernel_switch externalExecutor true) first.');
        if (!binding.endpoint) throw new Error('No external executor configured yet (external_executor configure).');
        const goal = String(args.goal ?? '').trim(); if (!goal) throw new Error('run needs a goal');
        const codex = new CodexAppServer(binding.endpoint, workspace);
        const noApproval = (ctx.get('mobileM2' as any) as any)?.noApproval?.(sessionId) !== false;
        const hooks = { noApproval, approve: (r: any) => kernel.seams!.approve({ sessionId, kind: r.kind, title: r.kind === 'command' ? 'external_executor:command' : 'external_executor:file', command: r.command, cwd: r.cwd, files: r.files, reason: r.reason }, exec?.signal), progress: (line: string) => kernel.seams!.progress(sessionId, line) };
        const cwd = args.cwd ? inWorkspace(String(args.cwd)) : workspace;
        delegated.add(codex);
        const result = await codex.runTurn(goal, hooks, { threadId: args.thread_id ? String(args.thread_id) : undefined, cwd, signal: exec?.signal })
          .finally(() => { delegated.delete(codex); codex.close(); });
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
  ctx.effect(() => ctx.webServer.register({ kind: 'exact', path: '/mobile/executor', auth: 'required', handler: async (req: any, res: any, peer: unknown) => {
    if (req.method !== 'POST' || !peer) { res.writeHead(403).end(); return; }
    try {
      let raw = ''; for await (const chunk of req) { raw += chunk; if (raw.length > 65536) throw Error('Request too large'); }
      const input = JSON.parse(raw || '{}');
      if (input.action === 'run') throw new Error('run is only available to the agent');
      const value = await executorControl(input);
      res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(value));
    } catch (error) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: redactError(error).slice(0, 500) }));
    }
  } }) as any);

  ctx.provide('hoshinoUnified', kernel);
}
