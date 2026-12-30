import { classifyEndpoint, DriverProtocolError, type DriverInputItem, type DriverOptions,
  verifyLocalExecutable, allowedForDriver, isSupportedVersion, MIN_SERVER_VERSION, redactError,
  type ExecutorHooks, type TurnResult, type ItemSummary } from './driver-protocol.js';
import { wsTransport } from './driver-transport.js';
import { DriverProbe } from './driver-probe.js';
import { labelOf } from './driver-messages.js';

export function secureServer(endpoint: string, cwd: string, token = '', preferredToolStyle?: 'typed' | 'flat') {
  const cls = classifyEndpoint(endpoint);
  if (cls.kind === 'remote-wss') {
    if (!token || /\s/.test(token)) throw new DriverProtocolError('B 远端 wss:// 连接需要独立访问令牌', 'TRANSPORT');
    return new CodexAppServer(endpoint, cwd, 600_000, (_ep, opts) => wsTransport(endpoint, token, opts), preferredToolStyle);
  }
  if (cls.kind === 'local-ws') {
    if (token && /\s/.test(token)) throw new DriverProtocolError('访问令牌不能包含空白字符', 'TRANSPORT');
    return new CodexAppServer(endpoint, cwd, 600_000, (_ep, opts) => wsTransport(endpoint, token || undefined, opts), preferredToolStyle);
  }
  throw new DriverProtocolError(cls.reason ?? 'B 远端连接需要独立认证的 wss 地址', 'TRANSPORT');
}

export class CodexAppServer extends DriverProbe {
  async drive(goal: string | DriverInputItem[], options: DriverOptions) {
    if (this.lane || this.transport) throw new DriverProtocolError('每个 B 回合须使用独立连接', 'TRANSPORT');
    if (!this.makeTransport) {
      const cls = classifyEndpoint(this.endpoint);
      if (!cls.eligibleForB) throw new DriverProtocolError(cls.reason ?? 'B 需要本机程序、回环或加密认证连接', 'TRANSPORT');
      if (cls.kind === 'local-stdio') await verifyLocalExecutable(this.endpoint);
    }
    if (options.tools.some(t => !allowedForDriver(t.name))) {
      throw new DriverProtocolError('驱动不可递归调用或暴露受限宿主工具', 'UNSUPPORTED_PROTOCOL');
    }
    options.signal.throwIfAborted();
    const stop = new AbortController();
    let finish!: (s: string) => void, fail!: (e: Error) => void;
    const done = new Promise<string>((ok, no) => { finish = ok; fail = no; });
    void done.catch(() => {});
    const lane: NonNullable<CodexAppServer['lane']> = {
      thread: '',
      options,
      stop,
      finish,
      fail,
      message: '',
      streamed: '',
      calls: new Map(),
    };
    this.lane = lane;
    let interruptDeadline: NodeJS.Timeout | undefined;
    let notified = '', interrupted = false;
    const interrupt = () => {
      const turnId = lane.turn || notified;
      if (!turnId || interrupted) return;
      interrupted = true;
      void this.request('turn/interrupt', { threadId: lane.thread, turnId }, 5000).catch(() => {});
      if (!lane.turn) this.close(); // resolve the hung start RPC
    };
    const cancel = () => {
      const error = new DriverProtocolError('B 已中止，未决动作须先核实', 'ABORTED');
      fail(error);
      stop.abort(error);
      if (lane.turn || notified) interrupt();
      else if (!lane.thread) this.close();
      else interruptDeadline = setTimeout(() => this.close(), 1000);
    };
    options.signal.addEventListener('abort', cancel, { once: true });
    const timer = setTimeout(() => {
      const error = new DriverProtocolError('B 回合超时，未决动作须先核实', 'TRANSPORT');
      fail(error);
      stop.abort(error);
      if (lane.turn || notified) interrupt();
      else this.close();
    }, options.timeoutMs ?? 30 * 60_000);
    timer.unref?.();
    try {
      const hello = await this.connect({ approve: async () => false, progress: options.progress }, true);
      const ver = isSupportedVersion(hello?.userAgent, hello?.cliVersion, hello?.serverInfo);
      if (!ver.ok) {
        throw new DriverProtocolError(`未验证的 App Server 版本（需要 >= ${MIN_SERVER_VERSION}）`, 'UNSUPPORTED_PROTOCOL');
      }
      stop.signal.throwIfAborted();
      const config = { approvalPolicy: 'never', sandbox: 'read-only' };
      const devInstructions = options.developerInstructions ||
        'Phone tools, phone files and phone commands run only via the supplied dynamic tools. Built-ins run on the server in read-only mode. Verify effects using readback. Never replay an unverified action.';
      let opened: any;
      if (options.threadId) {
        try {
          opened = await this.request('thread/resume', { ...config, threadId: options.threadId, developerInstructions: devInstructions });
        } catch (error) {
          const msg = redactError(error);
          if (/not found|unknown thread|no such thread|missing thread/i.test(msg)) {
            throw new DriverProtocolError('B 线程已不存在：' + msg, 'THREAD_NOT_FOUND');
          }
          throw new DriverProtocolError('B 续接线程失败：' + msg, 'TRANSPORT');
        }
      } else {
        const startedThread = await this.startThreadWithCompat(
          { ...config, developerInstructions: devInstructions },
          options.tools.map(t => ({
            name: t.name,
            description: '[Android host] ' + t.description,
            inputSchema: t.parameters,
          })),
          60_000,
          false,
        );
        opened = startedThread.opened;
      }
      if (opened?.approvalPolicy !== 'never') {
        throw new DriverProtocolError(`B 服务端强制审批策略，已拒绝`, 'APPROVAL_FORCED');
      }
      if (!opened?.thread?.id || (options.threadId && opened.thread.id !== options.threadId)) {
        throw new DriverProtocolError('B 线程标识不兼容', 'UNSUPPORTED_PROTOCOL');
      }
      stop.signal.throwIfAborted();
      lane.thread = opened.thread.id;
      options.bind?.(lane.thread);
      stop.signal.throwIfAborted();
      const input: DriverInputItem[] = Array.isArray(goal) ? goal : [{ type: 'text', text: goal }];
      this.startNotice = (thread, turn) => {
        if (thread !== lane.thread || notified || opened.thread.turns?.some?.((t: any) => t.id === turn)) return;
        notified = turn;
        if (stop.signal.aborted) interrupt();
      };
      const started = await this.request('turn/start', { threadId: lane.thread, input });
      this.startNotice = undefined;
      lane.turn = started?.turn?.id;
      if (!lane.turn) throw new DriverProtocolError('B 缺少回合标识', 'UNSUPPORTED_PROTOCOL');
      if (stop.signal.aborted) cancel();
      const status = await done;
      if (status !== 'completed') {
        const detail = lane.turnError ? `：${lane.turnError}` : '';
        throw new DriverProtocolError(`B 回合未完成（${status}${detail}），请先核实未决操作`, 'TURN_FAILED');
      }
      return {
        threadId: lane.thread,
        turnId: lane.turn,
        status,
        message: lane.message || lane.streamed,
        calls: lane.calls.size,
      };
    } catch (error) {
      if (stop.signal.reason instanceof DriverProtocolError) throw stop.signal.reason;
      throw error;
    } finally {
      this.startNotice = undefined;
      clearTimeout(interruptDeadline);
      clearTimeout(timer);
      options.signal.removeEventListener('abort', cancel);
      stop.abort();
      this.lane = undefined;
      this.close();
      // A tool that ignores cancellation must not hold the B worker indefinitely.
      if (lane.calls.size) {
        let limit: NodeJS.Timeout | undefined;
        try {
          await Promise.race([
            Promise.allSettled([...lane.calls.values()].map(x => x.response)),
            new Promise<void>(resolve => { limit = setTimeout(resolve, 1000); }),
          ]);
        } finally { clearTimeout(limit); }
      }
    }
  }

  /** Start (or continue) a thread and run one turn to completion (legacy external_executor delegation). */
  async runTurn(
    goal: string,
    hooks: ExecutorHooks,
    opts: { threadId?: string; cwd?: string; signal?: AbortSignal; timeoutMs?: number } = {},
  ): Promise<TurnResult> {
    opts.signal?.throwIfAborted();
    const abortSetup = () => this.close();
    opts.signal?.addEventListener('abort', abortSetup, { once: true });
    let threadId = opts.threadId;
    const previousTurns = new Set<string>();
    try {
      await this.connect(hooks);
      opts.signal?.throwIfAborted();
      if (!threadId || hooks.noApproval) {
        const opened = await this.request(threadId ? 'thread/resume' : 'thread/start', {
          ...(threadId ? { threadId } : { cwd: opts.cwd ?? this.cwd }),
          ...(hooks.noApproval ? { approvalPolicy: 'never' } : {}),
        });
        if (hooks.noApproval && opened?.approvalPolicy !== 'never') throw new DriverProtocolError('外部委派要求无审批', 'APPROVAL_FORCED');
        if (threadId && threadId !== opened?.thread?.id) throw Error('外部委派线程不匹配');
        threadId = opened?.thread?.id;
        if (Array.isArray(opened?.thread?.turns)) for (const t of opened.thread.turns) previousTurns.add(t?.id);
      }
    } finally {
      opts.signal?.removeEventListener('abort', abortSetup);
    }
    if (!threadId) throw new Error('Server did not return a thread id.');
    const items = new Map<string, ItemSummary>();
    const refused: string[] = [];
    let message = '';
    let turnId = '';
    opts.signal?.throwIfAborted();
    let cleanup!: () => void;
    let cancelDeadline: NodeJS.Timeout | undefined;
    let notified = '', interrupted = false;
    const interrupt = () => {
      const id = turnId || notified;
      if (!id || interrupted) return;
      interrupted = true;
      void this.request('turn/interrupt', { threadId, turnId: id }).catch(() => undefined);
    };
    const done = new Promise<string>((resolve, reject) => {
      const listener = (method: string, p: any) => {
        if (method === 'hoshino/closed') { reject(new Error('外部执行器连接中断')); return; }
        if (p?.threadId && p.threadId !== threadId) return;
        if (turnId && (p?.turnId ?? p?.turn?.id) && (p.turnId ?? p.turn.id) !== turnId) return;
        if (method === 'hoshino/refused') { refused.push(p.method); return; }
        if (method === 'item/started' || method === 'item/completed') {
          const it = p.item ?? {};
          const s: ItemSummary = { id: String(it.id ?? ''), type: String(it.type ?? ''), status: method === 'item/completed' ? 'completed' : 'running' };
          if (it.command) s.command = Array.isArray(it.command) ? it.command.join(' ') : String(it.command);
          if (typeof it.exitCode === 'number') s.exitCode = it.exitCode;
          if (Array.isArray(it.changes)) s.files = it.changes.map((c: any) => String(c.path ?? '')).filter(Boolean);
          if (typeof it.text === 'string') { s.text = it.text.slice(0, 2000); if (it.type === 'agentMessage' && method === 'item/completed') message = it.text; }
          items.set(s.id, s);
          hooks.progress(method === 'item/started' ? `外部执行器 · ${labelOf(s)}` : `外部执行器 · ${labelOf(s)} 完成${s.exitCode !== undefined ? `（退出码 ${s.exitCode}）` : ''}`);
        }
        if (method === 'turn/completed') { this.listeners.delete(listener); resolve(String(p.turn?.status ?? 'completed')); }
      };
      this.listeners.add(listener);
      const cancel = () => {
        this.listeners.delete(listener);
        if (!turnId && !notified) {
          cancelDeadline = setTimeout(() => { reject(new Error('Cancelled')); this.close(); }, 1000);
          return;
        }
        interrupt();
        reject(new Error('Cancelled'));
        if (!turnId) this.close();
      };
      this.startNotice = (thread, turn) => {
        if (thread !== threadId || notified || previousTurns.has(turn)) return;
        notified = turn;
        if (opts.signal?.aborted) cancel();
      };
      opts.signal?.addEventListener('abort', cancel, { once: true });
      const timer = setTimeout(() => reject(new Error('Turn timed out')), opts.timeoutMs ?? 30 * 60_000);
      timer.unref?.();
      cleanup = () => {
        clearTimeout(timer);
        this.startNotice = undefined;
        clearTimeout(cancelDeadline);
        opts.signal?.removeEventListener('abort', cancel);
        this.listeners.delete(listener);
      };
    });
    try {
      const start = this.request('turn/start', { threadId, input: [{ type: 'text', text: goal }] })
        .then(started => {
          turnId = String(started?.turn?.id ?? '');
          if (opts.signal?.aborted) {
            interrupt();
            throw Error('Cancelled');
          }
        });
      const [, status] = await Promise.all([start, done]);
      return { threadId, turnId, status, message, items: [...items.values()], refused };
    } finally {
      cleanup();
    }
  }
}
export { SERVER_VERSION, MIN_SERVER_VERSION, PROTOCOL, allowedForDriver, type EndpointKind,
  type EndpointClassification, type GateCheck, type DriverProbeResult, type DriverErrorCode,
  DriverProtocolError, type DriverInputItem, type ToolResponse, type DriverOptions, APPROVAL_METHODS,
  type ItemSummary, type ExecutorHooks, type TurnResult, redactError, classifyEndpoint,
  verifyLocalExecutable, parseServerVersion, compareSemver, isSupportedVersion } from './driver-protocol.js';
