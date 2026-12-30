import { installTimeline } from './timeline.js';
import { installStudio } from './studio.js';
import { join, relative, resolve, isAbsolute } from 'node:path';
import { readFile } from 'node:fs/promises';
import type { Context } from '../../node-host/src/platform.js';
import { DispatchFence } from './dispatch.js';
import { digest, Sessions } from './sessions.js';
import { kernel } from './kernel.js';
import { Drafts, atomicWrite } from './core.js';
import { Worktrees } from './worktree.js';
import { classifyEndpoint, CodexAppServer, DriverProtocolError, PROTOCOL, redactError, secureServer,
  type DriverProbeResult } from './codex.js';

const FILE_WRITE = new Set(['write', 'edit', 'apply_patch','ast_edit']);

const LEASE_MS = 90_000;

export async function prepareDriver(ctx: Context) {
  const studioRuntime=installStudio(ctx);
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
  kernel.switches.define('embeddedCodex', '内置 Codex 自动融合', true);
  kernel.switches.define('externalExecutor', '外部执行器（用户自备的 Codex App Server）', false);
  await Promise.all([kernel.switches.load(), kernel.ledger.load(), worktrees.load()]).catch(error => ctx.logger.warn('unified state load: %s', error instanceof Error ? error.message.slice(0, 160) : 'error'));

  installTimeline(ctx,studioRuntime,worktrees,home,workspace);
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

  // ---------------------------------------------------------------- external executor & B-mode gate state
  const executorConfig = join(home, 'config', 'executor.json');
  const delegated = new Set<CodexAppServer>();
  const disconnectDelegates = () => { for (const server of delegated) server.close(); delegated.clear(); };
  let endpoint = '';
  let probeState: DriverProbeResult | null = null;
  let lastTurnError = '';
  let savedSha256: string | undefined;
  // The credential never leaves Android storage here. Only the committed slot is addressable.
  let versions: Record<string, string> = {};
  const versionFor = (target: string) => versions[digest(target)] ?? '';
  const validVersion = (v: unknown) => typeof v === 'string' && /^(clear|[A-F0-9]{32})$/.test(v);
  try {
    const saved = JSON.parse(await readFile(executorConfig, 'utf8'));
    if (saved.versions) {
      for (const [key, v] of Object.entries(saved.versions)) {
        if (!/^[a-f0-9]{64}$/.test(key) || !validVersion(v)) throw Error('执行器配置版本无效');
      }
      versions = saved.versions;
    }
    endpoint = String(saved?.endpoint ?? '');
    if (typeof saved?.sha256 === 'string') savedSha256 = saved.sha256;
    if (saved?.probe && typeof saved.probe === 'object' && saved.probe.endpoint === endpoint) {
      probeState = saved.probe as DriverProbeResult;
    }
  } catch { endpoint = ''; }

  let configEpoch = 0, probeSequence = 0;
  let configLifetime = new AbortController();
  let configWrites = Promise.resolve();
  const serializeConfig = <T>(write: () => Promise<T>) => {
    const job = configWrites.then(write);
    configWrites = job.then(() => undefined, () => undefined);
    return job;
  };
  const configureEndpoint = (target: string, sha256?: string, version?: string) => serializeConfig(async () => {
    const previousVersion = versionFor(target);
    if (version !== undefined) {
      if (!validVersion(version)) throw Error('执行器配置版本无效');
      if (version !== 'clear' && !await checkHasToken(target, version)) throw Error('执行器凭据未就绪');
    }
    const next = version === undefined ? versions : { ...versions, [digest(target)]: version };
    await atomicWrite(executorConfig, JSON.stringify({ endpoint: target, protocol: PROTOCOL, sha256, versions: next }), {});
    versions = next;
    configEpoch++;
    configLifetime.abort();
    configLifetime = new AbortController();
    endpoint = target;
    savedSha256 = sha256;
    probeState = null;
    lastTurnError = '';
    disconnectDelegates();
    return { previousVersion, credentialVersion: versionFor(target) };
  });
  const saveProbe = (epoch: number, seq: number, result: DriverProbeResult) => serializeConfig(async () => {
    const current = () => {
      if (epoch !== configEpoch || seq !== probeSequence || result.endpoint !== endpoint) throw Error('配置或检测已更新，请重新检测');
    };
    current();
    if (!result.ok) probeState = result;
    if (endpoint) await atomicWrite(executorConfig, JSON.stringify({ endpoint, protocol: PROTOCOL, sha256: savedSha256, versions, probe: result }), {validate: current});
    current();
    probeState = result;
  });

  const checkHasToken = async (target: string, credentialVersion = versionFor(target)): Promise<boolean> => {
    if (credentialVersion === 'clear') return false;
    const cls = classifyEndpoint(target);
    if (cls.kind !== 'remote-wss' && cls.kind !== 'local-ws') return false;
    try {
      const res = await ctx.androidBridge.call<{ hasToken?: boolean; token?: string }>('executor-auth', { endpoint: target, credentialVersion, checkOnly: true }, AbortSignal.timeout(10_000));
      if (typeof res?.hasToken === 'boolean') return res.hasToken;
      return typeof res?.token === 'string' && res.token.trim().length > 0;
    } catch {
      return false;
    }
  };

  const needsCredential = (target: string) => classifyEndpoint(target).requiresToken || !!versionFor(target) && versionFor(target) !== 'clear';
  if (probeState?.ok && needsCredential(endpoint) && !await checkHasToken(endpoint)) probeState = null;

  const serverFor = async (target = endpoint, signal?: AbortSignal): Promise<CodexAppServer> => {
    const epoch = configEpoch;
    const credentialVersion = versionFor(target);
    const authSignal = AbortSignal.any([configLifetime.signal, AbortSignal.timeout(10_000), ...(signal ? [signal] : [])]);
    const cls = classifyEndpoint(target);
    if (!cls.eligibleForB) throw new DriverProtocolError(cls.reason ?? 'B 需要本机程序、回环或加密认证连接', 'TRANSPORT');
    const style = probeState && probeState.endpoint === target ? probeState.dynamicToolStyle : undefined;
    const stamp=(remote:CodexAppServer)=>{
      remote.clientVersion=ctx.androidBridge.release.info.appVersion;
      return remote;
    };
    if (cls.kind === 'local-stdio') return stamp(new CodexAppServer(target, workspace, 600_000, undefined, style));
    let token = '';
    try {
      const res = credentialVersion === 'clear' ? {} :
        await ctx.androidBridge.call<{ token?: string }>('executor-auth', { endpoint: target, credentialVersion }, authSignal);
      token = String(res?.token ?? '').trim();
    } catch (error) {
      if (cls.requiresToken || credentialVersion) throw new DriverProtocolError('读取 Keystore 访问令牌失败', 'TRANSPORT');
    }
    authSignal.throwIfAborted();
    if (epoch !== configEpoch) throw new DriverProtocolError('配置已更新，请重试', 'TRANSPORT');
    if (needsCredential(target) && !token) {
      throw new DriverProtocolError('远端 wss:// 连接缺少独立访问令牌，请先在下方填写并保存令牌', 'TRANSPORT');
    }
    return stamp(await secureServer(target, workspace, token, style));
  };

  const probeB = async (): Promise<DriverProbeResult> => {
    const epoch = configEpoch, target = endpoint, seq = ++probeSequence;
    const cls = classifyEndpoint(target);
    let result: DriverProbeResult;
    try {
      const server = await serverFor(target);
      result = await server.probe();
    } catch (error) {
      const reason = redactError(error);
      result = {
        ok: false, endpoint: target, transport: cls.kind, serverVersion: null, userAgent: '',
        model: null, modelProvider: null, approvalPolicy: null, sandbox: null,
        checkedAt: Date.now(), latencyMs: 0, reason,
        checks: [{ id: 'transport', label: '传输与鉴权', ok: false, detail: reason }],
      };
    }
    await saveProbe(epoch, seq, result);
    return result;
  };

  const available = () => {
    if (!endpoint) return false;
    const cls = classifyEndpoint(endpoint);
    if (!cls.eligibleForB) return false;
    return probeState?.ok === true && probeState.endpoint === endpoint;
  };

  const gateReason = () => {
    if (!endpoint) return '请先在下方填写本机路径、ws://127.0.0.1:端口 或带令牌的 wss:// 地址以开启 B 模式';
    const cls = classifyEndpoint(endpoint);
    if (!cls.eligibleForB) return cls.reason ?? '当前地址不符合 B 模式安全要求';
    if (probeState && probeState.endpoint === endpoint) return probeState.reason;
    return '已配置 B 模式地址，开启开关或点击「检测 B 门禁」后自动完成 6 项协议与无审批自由度校验';
  };

  const sessions = kernel.sessions = new Sessions(join(home, 'state', 'kernel292'), available,
    new DispatchFence(async (sessionId, dispatch_id, signal) => {
      if (!dispatch_id) return false;
      const reply = await ctx.androidBridge.call<{drained?:boolean}>('phone', {action:'drain', sessionId, dispatch_id}, signal);
      return reply.drained === true;
    }));
  const servers = new Map<string, CodexAppServer>();
  const steered = new Map<string, string>();
  return {
    ctx, sessions, worktrees, workspace, steered, servers, serverFor,
    available, saveProbe, delegated, disconnectDelegates, drafts, inWorkspace, home,
    checkHasToken, needsCredential, gateReason, probeB, configureEndpoint, FILE_WRITE, LEASE_MS,
    get configEpoch() { return configEpoch; },
    get endpoint() { return endpoint; },
    get lastTurnError() { return lastTurnError; },
    set lastTurnError(value: typeof lastTurnError) { lastTurnError = value; },
    get probeState() { return probeState; },
    set probeState(value: typeof probeState) { probeState = value; },
    get probeSequence() { return probeSequence; },
    set probeSequence(value: typeof probeSequence) { probeSequence = value; },
  };
}

export type DriverBinding = Awaited<ReturnType<typeof prepareDriver>>;
