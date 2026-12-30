import { join, relative, resolve, isAbsolute } from 'node:path';
import { createUserMessage } from '@deepseek-ai/dsh-llm';
import { type Owner } from './sessions.js';
import { prepareTask } from './task.js';
import { kernel } from './kernel.js';
import { opKeyOf, VIRTUAL_SCREEN_TOOL, type ToolUse } from './core.js';
import { ownedBy } from './worktree.js';
import { extractUserImages, hostTurn } from './driver.js';
import { classifyEndpoint, DriverProtocolError, PROTOCOL, redactError } from './codex.js';

import type { DriverBinding } from './driver-settings.js';

export function attachDriverLane(binding: DriverBinding) {
  const {
    ctx, sessions, worktrees, workspace, steered, servers, serverFor,
    available, saveProbe, LEASE_MS, FILE_WRITE, delegated, disconnectDelegates,
  } = binding;

  // ---------------------------------------------------------------- bind the bus to dsh's seams
  ctx.on('llm/stream', (options: any, next: () => AsyncIterable<any>) => {
    if(ctx.get('hoshinoQuota')?.dsh.retrying(options))return next();
    const sid = options.sessionId;
    const owner = sid && sessions.current(sid);
    if(!options.purpose && owner?.driver==='A' && owner.step===1){
      const embedded=ctx.get('hoshinoCodex');
      if(embedded?.enabled){
        const cwd=worktrees.forSession(sid)?.path ?? ctx.agents.get(sid)?.session.header.cwd ?? workspace;
        return embedded.route(options,owner.signal,cwd,()=>extractUserImages(ctx,options.messages,owner.signal),next);
      }
    }
    if (options.purpose || owner?.driver !== 'B') return next();
    return (async function* () {
      const buffered = steered.get(sid);
      if (buffered) {
        steered.delete(sid);
        yield { type: 'text-delta', index: 0, text: buffered };
        yield { type: 'block-end', index: 0, block: { type: 'text', text: buffered } };
        yield { type: 'finish', reason: { kind: 'stop' } };
        return;
      }
      // Async push/pull queue for real-time token streaming from Codex App Server into DSH UI.
      const queue: Array<string | null> = [];
      let notify: (() => void) | undefined;
      const wake = () => { const fn = notify; notify = undefined; fn?.(); };
      const push = (chunk: string | null) => { queue.push(chunk); wake(); };
      let preSteerText = '';
      let postSteerText = '';
      let finalResult = '';
      let turnErr: unknown;
      let done = false;

      const turnEpoch = binding.configEpoch;
      const worker = (async () => {
        if (servers.has(sid)) throw new DriverProtocolError('已有活动回合', 'TRANSPORT');
        const server = await serverFor(binding.endpoint, owner.signal);
        owner.signal.throwIfAborted();
        if (sessions.current(sid) !== owner || turnEpoch !== binding.configEpoch || !available() || servers.has(sid)) throw new DriverProtocolError('执行器状态已变化', 'TRANSPORT');
        servers.set(sid, server);
        try {
          const userImages = await extractUserImages(ctx, options.messages, owner.signal);
          finalResult = await hostTurn(ctx, sessions, owner, server, {
            progress: line => kernel.seams?.progress(sid, line),
            userImages,
            onDelta: delta => {
              if (steered.has(sid)) {
                postSteerText += delta;
              } else {
                preSteerText += delta;
                push(delta);
              }
            },
          });
        } finally {
          servers.delete(sid);
          server.close();
        }
      })().catch(error => {
        turnErr = error;
      }).finally(() => {
        done = true;
        push(null);
      });

      while (!done || queue.length > 0) {
        while (queue.length > 0) {
          const item = queue.shift()!;
          if (item === null) break;
          yield { type: 'text-delta', index: 0, text: item };
        }
        if (!done) await new Promise<void>(r => { notify = r; });
      }
      await worker;

      if (turnErr) {
        // User Stop / kernel switch aborts cleanly without poisoning diagnostics or emitting bogus failure prose.
        if (owner.signal.aborted || (turnErr instanceof DriverProtocolError && turnErr.code === 'ABORTED')) {
          return;
        }
        const detail = redactError(turnErr);
        if (turnEpoch === binding.configEpoch) binding.lastTurnError = detail;
        owner.bError = detail;
        // Fail-closed revocation if the remote server broke the no-approval or experimental protocol contract mid-run.
        if (turnEpoch === binding.configEpoch && turnErr instanceof DriverProtocolError && (turnErr.code === 'APPROVAL_FORCED' || turnErr.code === 'UNSUPPORTED_PROTOCOL')) {
          const failedGate = turnErr.code === 'APPROVAL_FORCED' ? 'no_approval' : 'protocol';
          binding.probeState = {
            ...(binding.probeState ?? {
              endpoint: binding.endpoint,
              transport: classifyEndpoint(binding.endpoint).kind,
              serverVersion: null,
              userAgent: '',
              model: null,
              modelProvider: null,
              approvalPolicy: null,
              sandbox: null,
              latencyMs: 0,
              checks: [],
            }),
            ok: false,
            approvalPolicy: null,
            checks: (binding.probeState?.checks ?? []).map(c => c.id === failedGate ? { ...c, ok: false, detail } : c),
            checkedAt: Date.now(),
            reason: detail,
          };
          await saveProbe(turnEpoch, ++binding.probeSequence, binding.probeState).catch(() => undefined);
        }
        const pendingNote = sessions.pending(sid).length
          ? '未确认的手机/写入操作请先回读核实，未自动切核或重发。'
          : '未自动切核或重发。';
        const errText = `B 模式中断：${detail}。${pendingNote}`;
        if (!preSteerText) {
          yield { type: 'text-delta', index: 0, text: errText };
          yield { type: 'block-end', index: 0, block: { type: 'text', text: errText } };
        } else {
          const suffix = '\n\n' + errText;
          yield { type: 'text-delta', index: 0, text: suffix };
          yield { type: 'block-end', index: 0, block: { type: 'text', text: preSteerText + suffix } };
        }
        yield { type: 'finish', reason: { kind: 'stop' } };
        return;
      }

      if (turnEpoch === binding.configEpoch) binding.lastTurnError = '';
      if (steered.has(sid)) {
        const carry = postSteerText || finalResult;
        steered.set(sid, carry);
        const step1Text = preSteerText || '已按追加指令调整。';
        if (!preSteerText) yield { type: 'text-delta', index: 0, text: step1Text };
        yield { type: 'block-end', index: 0, block: { type: 'text', text: step1Text } };
        yield { type: 'finish', reason: { kind: 'stop' } };
        return;
      }

      let fullText = finalResult || preSteerText;
      if (preSteerText && finalResult && !finalResult.startsWith(preSteerText)) {
        const addendum = '\n\n' + finalResult;
        yield { type: 'text-delta', index: 0, text: addendum };
        fullText = preSteerText + addendum;
      } else if (fullText.startsWith(preSteerText) && fullText.length > preSteerText.length) {
        yield { type: 'text-delta', index: 0, text: fullText.slice(preSteerText.length) };
      } else if (!preSteerText && fullText) {
        yield { type: 'text-delta', index: 0, text: fullText };
      }
      yield { type: 'block-end', index: 0, block: { type: 'text', text: fullText } };
      yield { type: 'finish', reason: { kind: 'stop' } };
    })() as any;
  }, { prepend: true } as any);

  const admitted = new WeakMap<object, Owner>();
  ctx.on('agent/pre-step', async (p: any, next: () => Promise<any>) => {
    const owner = sessions.begin(p.agent.id, p.turn, p.signal);
    owner.step = p.step;
    const decision = await next();
    if (decision.kind !== 'enter' || owner.signal.aborted) return decision;
    const hint = prepareTask(sessions, owner, p);
    if (!hint) return decision;
    const reminder = createUserMessage({ source: { kind:'hoshino-turn-policy', form:'notice', summary:'任务进度' },
      content:[{type:'text', text:hint}] });
    return {...decision,messages:[...decision.messages,reminder]};
  }, {prepend:true} as any);
  ctx.on('session/event', (session:any,event:any) => {
    if(event.type==='turn/end'){
      steered.delete(session.id);
      sessions.revoke(session.id);
      kernel.leases.releaseAll(session.id);
    }
    if(event.type==='agent/inbox/spliced' && event.data.target==='next-step' &&
      event.data.inserted?.some((m:any)=>m.source?.kind==='user')){
      if(sessions.current(session.id)?.driver!=='B')return;
      const server=servers.get(session.id);
      if(!server?.turnId){sessions.revoke(session.id);return;}
      const delta=event.data.inserted.filter((m:any)=>m.source.kind==='user')
        .flatMap((m:any)=>m.content).filter((b:any)=>b.type==='text').map((b:any)=>b.text).join('\n');
      steered.set(session.id,'');
      void server.steer(delta).catch(()=>{steered.delete(session.id);sessions.revoke(session.id);});
    }
  });
  ctx.on('tools/execute', async (exec:any,next:()=>Promise<any>)=>{
    const owner=admitted.get(exec);
    if(!owner)return next();
    const signal=exec.signal;
    exec.signal=AbortSignal.any([signal,owner.signal]);
    try{
      return await sessions.execute(owner,exec,async()=>{
        if(!VIRTUAL_SCREEN_TOOL.test(exec.name)||!kernel.switches.get('virtualScreenLease'))return next();
        return kernel.leases.whileHeld('virtual-screen',owner.sid,LEASE_MS,exec.signal,
          ()=>{ if(sessions.current(owner.sid)===owner)sessions.revoke(owner.sid); },next);
      });
    }finally{exec.signal=signal;}
  },{prepend:true} as any);
  const useOf = (exec: any): ToolUse => ({ name: String(exec.name), args: (exec.arguments ?? {}) as Record<string, any>, sessionId: String(exec.agent?.id ?? ''), callId: exec.callId ?? exec.id });
  ctx.on('tools/pre-execute', async (exec: any, next: () => Promise<any>) => {
    const owner=sessions.current(exec.agent?.id);
    if(owner?.signal.aborted)return {kind:'deny',reason:'本回合已撤权，请等待最新指令'};
    if(owner)admitted.set(exec,owner);
    // LazyPluginManifest: the first call to a tool of a not-yet-loaded module loads it before the call is dispatched.
    try { await kernel.lazy.ensureTool(String(exec.name)); }
    catch (error) { return { kind: 'deny', reason: (error instanceof Error ? error.message : String(error)) + '。可以稍后用 kernel_activate 重试，或换一种做法。', info: { name: 'HoshinoUnified', code: 'LAZY_ACTIVATION_FAILED' } }; }
    const decision = await kernel.hooks.pre(useOf(exec));
    if (decision) return { kind: 'deny', reason: decision.deny, info: { name: 'HoshinoUnified', code: decision.code } };
    return next();
  }, { prepend: true } as any);
  ctx.on('tools/post-execute', async (exec: any, result: any, next: () => Promise<any>) => {
    const decision = await next();
    // Preserve the policy's actionable stop reason as the latest message. Keep the ledger intact.
    const owner = admitted.get(exec);
    if (owner && result?.error?.info?.code === 'SANDBOX_BUDGET_EXHAUSTED') owner.policyStep = owner.step;
    const content = Array.isArray(result?.content) ? result.content : [];
    const failures = await kernel.hooks.emit('PostToolUse', { ...useOf(exec), ok: !result?.isError, text: content.filter((b: any) => b?.type === 'text').map((b: any) => String(b.text)).join('\n').slice(0, 4000) });
    if (failures.length) ctx.logger.warn('PostToolUse hook failed: %s', failures.join('; ').slice(0, 300));
    return decision;
  });
  ctx.on('agent/request-finish', async (payload: any, next: () => Promise<any>) => {
    if (payload.reason?.kind !== 'error') return next();
    payload = { ...payload, failure:payload.reason.failure, provider:payload.config?.provider };
    await kernel.hooks.emit('OnError', { sessionId: String(payload?.agent?.id ?? ''), code: payload?.failure?.code, status: payload?.failure?.status, message: String(payload?.failure?.message ?? '').slice(0, 300) });
    const owner=sessions.current(payload.agent?.id);
    if(owner?.driver==='B'||owner?.driver==='A'&&owner.retries>=6)return;
    const action=await next();
    if(owner&&action?.kind==='retry')owner.retries++;
    return action;
  }, {prepend:true} as any);
  ctx.on('agent/turn-stopping', async ({ agent }: any) => { await kernel.hooks.emit('OnStop', { sessionId: String(agent?.id ?? '') }); });
  ctx.on('agent/disposed', ({ agent }: any) => { sessions.dispose(agent.id); kernel.leases.releaseAll(String(agent?.id ?? '')); });
  kernel.bound = true;
  ctx.effect(() => () => { kernel.bound = false; });

  // ---------------------------------------------------------------- built-in hooks
  const off: Array<() => void> = [];
  off.push(kernel.hooks.on('PreToolUse', async (u: ToolUse) => {
    const key = opKeyOf(u.args); if (!key) return;
    const done = kernel.ledger.find(u.name, key, u.sessionId);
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
    if (rel.startsWith('..') || isAbsolute(rel) || w.owned&&!ownedBy(w,rel)) return { deny: `这个子任务只能写自己的隔离副本 ${w.path}（用该目录下的路径）。合并回原项目由主任务用 isolated_workspace merge 完成。`, code: 'ISOLATION_OUTSIDE' };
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

  kernel.registerExecutor({
    id: 'codex-app-server',
    title: '外部执行器与 B 模式（Codex App Server）',
    kind: 'external',
    status: () => ({
      enabled: kernel.switches.get('externalExecutor'),
      protocol: PROTOCOL,
      endpoint: binding.endpoint ? binding.endpoint.replace(/\/\/[^@/]*@/, '//***@') : null,
      connected: [...delegated, ...servers.values()].some(server => server.connected),
      idleSeconds: delegated.size ? Math.round((Date.now() - Math.max(...[...delegated].map(s => s.lastUsed))) / 1000) : null,
      bModeAvailable: available(),
      defaultDriver: sessions.defaultDriver(),
      bServerVersion: binding.probeState?.endpoint === binding.endpoint ? binding.probeState.serverVersion : null,
    }),
  });
  off.push(kernel.component('external-executor', 'executors', 'Codex App Server（B 模式 + 可选外部委派，不随 App 打包）', ['plugins/hoshino-unified/codex.ts', 'plugins/hoshino-unified/driver.ts'], { status: () => kernel.executors.get('codex-app-server')!.status(), note: '不内置任何二进制；B 模式开放，须通过 6 项能力与无审批门禁。' }));
  ctx.effect(() => () => { disconnectDelegates(); for (const s of servers.values()) s.close(); servers.clear(); });
}
