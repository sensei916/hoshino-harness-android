import { type ExecutorHooks, type Transport, DriverProtocolError, redactError, PROTOCOL,
  type DriverOptions, type ToolResponse } from './driver-protocol.js';
import { wsTransport, stdioTransport, probeLoopbackReadyz } from './driver-transport.js';
import { forbiddenRequest } from './driver-messages.js';

export abstract class DriverRpc {
  protected abstract dispatchOne(message: any, hooks: ExecutorHooks, transport: Transport): Promise<void>;
  // A startup notification may identify an interrupt target. Only the RPC reply authorizes tools.
  protected startNotice?: (thread: string, turn: string) => void;
  protected transport?: Transport;
  private nextId = 1;
  protected pending = new Map<string, { method: string; resolve: (v: any) => void; reject: (e: Error) => void }>();
  protected listeners = new Set<(method: string, params: any) => void>();
  private idleTimer?: NodeJS.Timeout;
  private closedReason = '';
  protected probing = false;
  protected probeApprovalSeen = false;
  private includeJsonRpc = true;
  protected sentCapabilities = false;
  protected transportOpened = false;
  protected openLatencyMs?: number;
  protected rxMethods: string[] = [];
  protected lastServerError = '';
  dynamicToolStyle: 'typed' | 'flat';
  clientVersion = 'dev';
  serverInfo: any;
  lastUsed = 0;

  constructor(
    readonly endpoint: string,
    protected readonly cwd: string,
    private readonly idleMs = 10 * 60_000,
    protected readonly makeTransport?: (endpoint: string, opts?: { connectTimeoutMs?: number }) => Transport,
    preferredToolStyle: 'typed' | 'flat' = 'typed',
  ) {
    this.dynamicToolStyle = preferredToolStyle;
  }

  private handshake?: Promise<any>;
  get connected() { return !!this.transport && !this.handshake; }

  protected wire(payload: Record<string, unknown>): string {
    return JSON.stringify(this.includeJsonRpc ? { jsonrpc: '2.0', ...payload } : payload);
  }

  async connect(
    hooks: ExecutorHooks,
    experimental = false,
    opts?: { connectTimeoutMs?: number; initTimeoutMs?: number },
  ) {
    if (this.transport) return this.handshake ?? this.serverInfo;
    const initTimeoutMs = Math.max(1000, opts?.initTimeoutMs ?? 30_000);
    const connectTimeoutMs = Math.max(1000, opts?.connectTimeoutMs ?? Math.min(initTimeoutMs, 12_000));
    const t = this.makeTransport
      ? this.makeTransport(this.endpoint, { connectTimeoutMs })
      : /^wss?:\/\//.test(this.endpoint)
        ? wsTransport(this.endpoint, undefined, { connectTimeoutMs })
        : stdioTransport(this.endpoint, this.cwd);
    this.transport = t;
    this.includeJsonRpc = true;
    const handshake = this.initialize(t, hooks, experimental, connectTimeoutMs, initTimeoutMs);
    if (this.transport === t) this.handshake = handshake;
    try { return await handshake; }
    finally { if (this.handshake === handshake) this.handshake = undefined; }
  }

  private async initialize(t: Transport, hooks: ExecutorHooks, experimental: boolean, connectTimeoutMs: number, initTimeoutMs: number) {
    const check = () => {
      if (this.transport !== t) throw new DriverProtocolError('握手期间连接已断开', 'TRANSPORT');
    };
    this.closedReason = '';
    this.transportOpened = false;
    this.openLatencyMs = undefined;
    this.rxMethods = [];
    this.lastServerError = '';
    t.onClose(why => { if (this.transport === t) this.disconnected(why); });
    t.onLine(line => { if (this.transport === t) void this.dispatch(line, hooks, t).catch(() => { if (this.transport === t) this.close(); }); });

    if (t.waitOpen) {
      try {
        const opened = await t.waitOpen(connectTimeoutMs);
        check();
        this.transportOpened = true;
        this.openLatencyMs = opened.openLatencyMs;
      } catch (error) {
        if (this.transport === t) this.close();
        throw new DriverProtocolError(redactError(error), 'TRANSPORT');
      }
    } else {
      this.transportOpened = true;
    }

    const baseClientInfo = { name: 'hoshino', title: 'Hoshino', version: this.clientVersion };
    const runInit = async (withCapabilities: boolean) => this.request(
      'initialize',
      {
        ...(withCapabilities ? { capabilities: { experimentalApi: true } } : {}),
        clientInfo: baseClientInfo,
      },
      initTimeoutMs,
    );

    try {
      let result: any;
      let capabilities = experimental;
      for (;;) {
        try {
          result = await runInit(capabilities);
          break;
        } catch (error) {
          // Only retry explicit invalid request/params errors. Each flag can be dropped once.
          const code = (error as { rpcCode?: number }).rpcCode;
          if (this.transport !== t || (code != null && code !== -32600 && code !== -32602)) throw error;
          const field = /unknown field\s+[`'"]?(jsonrpc|capabilities)\b/i.exec(redactError(error))?.[1]?.toLowerCase();
          if (field === 'jsonrpc' && this.includeJsonRpc) this.includeJsonRpc = false;
          else if (field === 'capabilities' && capabilities) capabilities = false;
          else throw error;
        }
      }
      check();
      this.notify('initialized');
      check();
      this.sentCapabilities = capabilities;
      this.serverInfo = result;
    } catch (error) {
      let detail = redactError(error);
      if (/initialize timed out/i.test(detail)) {
        const diag = t.diagnostics?.();
        const extras: string[] = [];
        if (this.openLatencyMs !== undefined) extras.push(`WS 已连接 ${this.openLatencyMs} ms`);
        if (diag) extras.push(`收包 ${diag.rxFrames} 帧`);
        if (this.rxMethods.length) extras.push(`已收事件: ${this.rxMethods.join(',')}`);
        if (this.lastServerError) extras.push(`服务端错误: ${this.lastServerError}`);
        const readyz = await probeLoopbackReadyz(this.endpoint);
        if (readyz) extras.push(`/readyz=${readyz}`);
        if (extras.length) {
          detail = `${detail}（${extras.join('；')}；请确认对端未休眠且为 ${PROTOCOL}）`;
        }
      }
      if (this.transport === t) this.close();
      if (error instanceof DriverProtocolError && !/initialize timed out/i.test(detail)) throw error;
      throw new DriverProtocolError('外部执行器握手失败（需要 ' + PROTOCOL + '）：' + detail, 'UNSUPPORTED_PROTOCOL');
    }
    this.touch();
    return this.serverInfo;
  }

  protected touch() {
    this.lastUsed = Date.now();
    clearTimeout(this.idleTimer);
    if (this.lane) return; // drive owns a total deadline, including long tool and takeover waits
    this.idleTimer = setTimeout(() => this.close(), this.idleMs);
    this.idleTimer.unref?.();
  }

  private disconnected(why: string) {
    clearTimeout(this.idleTimer);
    this.closedReason = why;
    this.transport = undefined;
    this.handshake = undefined;
    this.serverInfo = undefined;
    for (const p of this.pending.values()) p.reject(new DriverProtocolError(why, 'TRANSPORT'));
    this.pending.clear();
    this.lane?.stop.abort();
    this.lane?.fail(new DriverProtocolError(why, 'TRANSPORT'));
    this.listeners.forEach(f => f('hoshino/closed', {}));
    this.listeners.clear();
  }

  close() {
    const t = this.transport;
    this.disconnected('closed');
    t?.close();
  }

  private notify(method: string, params?: unknown) {
    this.transport?.send(this.wire(params === undefined ? { method } : { method, params }));
  }

  request<T = any>(method: string, params: unknown, timeoutMs = 60_000): Promise<T> {
    const t = this.transport;
    if (!t) return Promise.reject(new DriverProtocolError(this.closedReason || 'Not connected', 'TRANSPORT'));
    const id = this.nextId++;
    const key = String(id);
    return new Promise<T>((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(key);
        reject(new DriverProtocolError(method + ' timed out', 'TRANSPORT'));
      }, timeoutMs);
      timer.unref?.();
      const lane = method === 'turn/start' ? this.lane : undefined;
      this.pending.set(key, {
        method,
        resolve: v => {
          clearTimeout(timer);
          // The next line of the same WS frame can already be a tool call or turn/completed.
          if (lane && this.lane === lane) lane.turn = v?.turn?.id;
          resolve(v);
        },
        reject: e => { clearTimeout(timer); reject(e); },
      });
      try { t.send(this.wire({ method, id, params })); }
      catch (error) {
        clearTimeout(timer);
        this.pending.delete(key);
        reject(new DriverProtocolError(redactError(error), 'TRANSPORT'));
      }
    });
  }

  private async dispatch(line: string, hooks: ExecutorHooks, t: Transport) {
    let parsed: any;
    try { parsed = JSON.parse(line); } catch { return; }
    const messages = Array.isArray(parsed) ? parsed : [parsed];
    if (this.lane || hooks.noApproval || this.probing) {
      const forced = messages.find(m => m?.id != null && typeof m.method === 'string' && forbiddenRequest(m.method));
      // Never await a tool ahead of a revocation in the same JSON batch.
      if (forced && !this.probing) return this.dispatchOne(forced, hooks, t);
      if (forced) this.probeApprovalSeen = true;
    }
    for (const m of messages) {
      if (!m || typeof m !== 'object') continue;
      if (this.transport !== t) break;
      if (t.redact && (this.probing || m.error || m.method === 'error' || m.method === 'turn/completed')) {
        if (m.error?.message) m.error.message = t.redact(String(m.error.message));
        if (m.params?.error?.message) m.params.error.message = t.redact(String(m.params.error.message));
        if (m.params?.turn?.error?.message) m.params.turn.error.message = t.redact(String(m.params.turn.error.message));
      }
      await this.dispatchOne(m, hooks, t);
    }
  }

  protected lane?: {
    thread: string;
    turn?: string;
    options: DriverOptions;
    stop: AbortController;
    calls: Map<string, { key: string; response: Promise<ToolResponse> }>;
    finish: (status: string) => void;
    fail: (error: Error) => void;
    message: string;
    streamed: string;
    turnError?: string;
  };
}
