// M3.5 layer 6: optional external executor — a thin client for a Codex App Server the user runs themselves.
// Nothing is bundled into the APK. The user points Hoshino at either
//   - a WebSocket the app server listens on (for example on their own computer on the same network), or
//   - an executable already installed inside the on-device Linux environment (spawned as `<bin> app-server`, stdio).
// One protocol version is accepted (PROTOCOL below). thread / turn / item events become unified progress, approval
// requests become the app's one approval sheet, the connection is closed after an idle period, and every finished
// turn can be written as a portable handoff record (hoshino-m2/handoff.ts) so work moves between executors at turn
// boundaries.
import { spawn, type ChildProcessWithoutNullStreams } from 'node:child_process';

export const PROTOCOL = 'codex-app-server/v2';
/** The only server→client requests we answer; anything else is refused with JSON-RPC -32601 and reported. */
export const APPROVAL_METHODS: Record<string, 'command' | 'file'> = {
  'item/commandExecution/requestApproval': 'command',
  'item/fileChange/requestApproval': 'file',
};
export interface ItemSummary { id: string; type: string; status?: string; text?: string; command?: string; exitCode?: number; files?: string[] }
export interface ExecutorHooks {
  approve(request: { kind: 'command' | 'file'; command?: string; cwd?: string; reason?: string; files?: string[] }): Promise<boolean>;
  progress(line: string): void;
}
export interface TurnResult { threadId: string; turnId: string; status: string; message: string; items: ItemSummary[]; refused: string[] }

interface Transport { send(line: string): void; onLine(fn: (line: string) => void): void; onClose(fn: (why: string) => void): void; close(): void }

function stdioTransport(bin: string, cwd: string): Transport {
  const child: ChildProcessWithoutNullStreams = spawn(bin, ['app-server'], { cwd, stdio: ['pipe', 'pipe', 'pipe'] });
  let buffer = ''; const lines: Array<(l: string) => void> = []; const closes: Array<(w: string) => void> = []; let stderr = '';
  child.stdout.setEncoding('utf8').on('data', (d: string) => { buffer += d; for (let i = buffer.indexOf('\n'); i >= 0; i = buffer.indexOf('\n')) { const l = buffer.slice(0, i); buffer = buffer.slice(i + 1); if (l.trim()) lines.forEach(f => f(l)); } });
  child.stderr.setEncoding('utf8').on('data', (d: string) => { stderr = (stderr + d).slice(-600); });
  child.on('error', e => closes.forEach(f => f('无法启动：' + e.message)));
  child.on('exit', code => closes.forEach(f => f(`进程退出（${code}）${stderr ? '：' + stderr.trim().slice(-200) : ''}`)));
  return { send: l => child.stdin.write(l + '\n'), onLine: f => lines.push(f), onClose: f => closes.push(f), close: () => child.kill() };
}
function wsTransport(url: string): Transport {
  const WS = (globalThis as any).WebSocket; if (!WS) throw new Error('This runtime has no WebSocket client.');
  const ws = new WS(url); const lines: Array<(l: string) => void> = []; const closes: Array<(w: string) => void> = []; const queue: string[] = [];
  ws.onopen = () => { for (const l of queue.splice(0)) ws.send(l); };
  ws.onmessage = (e: any) => { for (const l of String(e.data).split('\n')) if (l.trim()) lines.forEach(f => f(l)); };
  ws.onclose = (e: any) => closes.forEach(f => f(`连接关闭（${e?.code ?? ''}）`));
  ws.onerror = () => closes.forEach(f => f('连接失败，请确认电脑上的服务已启动且同一网络可达'));
  return { send: l => ws.readyState === 1 ? ws.send(l) : queue.push(l), onLine: f => lines.push(f), onClose: f => closes.push(f), close: () => ws.close() };
}

export class CodexAppServer {
  private transport?: Transport;
  private nextId = 1;
  private pending = new Map<number, { resolve: (v: any) => void; reject: (e: Error) => void }>();
  private listeners = new Set<(method: string, params: any) => void>();
  private idleTimer?: NodeJS.Timeout;
  private closedReason = '';
  serverInfo: any;
  lastUsed = 0;
  constructor(readonly endpoint: string, private readonly cwd: string, private readonly idleMs = 10 * 60_000, private readonly makeTransport?: (endpoint: string) => Transport) {}
  get connected() { return !!this.transport; }

  async connect(hooks: ExecutorHooks) {
    if (this.transport) return this.serverInfo;
    const t = this.makeTransport ? this.makeTransport(this.endpoint) : /^wss?:\/\//.test(this.endpoint) ? wsTransport(this.endpoint) : stdioTransport(this.endpoint, this.cwd);
    this.transport = t; this.closedReason = '';
    t.onClose(why => { this.closedReason = why; this.transport = undefined; for (const p of this.pending.values()) p.reject(new Error(why)); this.pending.clear(); });
    t.onLine(line => void this.dispatch(line, hooks));
    try {
      this.serverInfo = await this.request('initialize', { clientInfo: { name: 'hoshino', title: 'Hoshino', version: '0.3.2' } }, 20_000);
      this.notify('initialized', {});
    } catch (error) { this.close(); throw new Error('外部执行器握手失败（需要 ' + PROTOCOL + '）：' + (error as Error).message); }
    this.touch(); return this.serverInfo;
  }
  private touch() { this.lastUsed = Date.now(); clearTimeout(this.idleTimer); this.idleTimer = setTimeout(() => this.close(), this.idleMs); this.idleTimer.unref?.(); }
  close() { clearTimeout(this.idleTimer); const t = this.transport; this.transport = undefined; t?.close(); }

  private notify(method: string, params: unknown) { this.transport?.send(JSON.stringify({ method, params })); }
  request<T = any>(method: string, params: unknown, timeoutMs = 60_000): Promise<T> {
    const t = this.transport; if (!t) return Promise.reject(new Error(this.closedReason || 'Not connected'));
    const id = this.nextId++;
    return new Promise<T>((resolve, reject) => {
      const timer = setTimeout(() => { this.pending.delete(id); reject(new Error(method + ' timed out')); }, timeoutMs);
      this.pending.set(id, { resolve: v => { clearTimeout(timer); resolve(v); }, reject: e => { clearTimeout(timer); reject(e); } });
      t.send(JSON.stringify({ method, id, params }));
    });
  }
  private async dispatch(line: string, hooks: ExecutorHooks) {
    let m: any; try { m = JSON.parse(line); } catch { return; }
    if (m.id !== undefined && !m.method) {
      const p = this.pending.get(m.id); if (!p) return; this.pending.delete(m.id);
      if (m.error) p.reject(new Error(String(m.error.message ?? 'error'))); else p.resolve(m.result); return;
    }
    if (m.method && m.id !== undefined) {
      const kind = APPROVAL_METHODS[m.method];
      if (!kind) { this.transport?.send(JSON.stringify({ id: m.id, error: { code: -32601, message: 'Not supported by Hoshino (' + PROTOCOL + ')' } })); this.listeners.forEach(f => f('hoshino/refused', { method: m.method })); return; }
      const p = m.params ?? {};
      let ok = false;
      try { ok = await hooks.approve({ kind, command: Array.isArray(p.command) ? p.command.join(' ') : p.command, cwd: p.cwd, reason: p.reason, files: p.changes ? Object.keys(p.changes) : undefined }); }
      catch { ok = false; }
      this.transport?.send(JSON.stringify({ id: m.id, result: { decision: ok ? 'accept' : 'decline' } }));
      return;
    }
    if (m.method) { this.touch(); this.listeners.forEach(f => f(m.method, m.params ?? {})); }
  }

  /** Start (or continue) a thread and run one turn to completion. */
  async runTurn(goal: string, hooks: ExecutorHooks, opts: { threadId?: string; cwd?: string; signal?: AbortSignal; timeoutMs?: number } = {}): Promise<TurnResult> {
    await this.connect(hooks);
    const threadId = opts.threadId ?? (await this.request('thread/start', { cwd: opts.cwd ?? this.cwd }))?.thread?.id;
    if (!threadId) throw new Error('Server did not return a thread id.');
    const items = new Map<string, ItemSummary>(); const refused: string[] = []; let message = '';
    let turnId = '';
    const done = new Promise<string>((resolve, reject) => {
      const listener = (method: string, p: any) => {
        if (p?.threadId && p.threadId !== threadId) return;
        if (method === 'hoshino/refused') { refused.push(p.method); return; }
        if (method === 'item/started' || method === 'item/completed') {
          const it = p.item ?? {}; const s: ItemSummary = { id: String(it.id ?? ''), type: String(it.type ?? ''), status: method === 'item/completed' ? 'completed' : 'running' };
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
      opts.signal?.addEventListener('abort', () => { this.listeners.delete(listener); if (turnId) void this.request('turn/interrupt', { threadId, turnId }).catch(() => undefined); reject(new Error('Cancelled')); }, { once: true });
      setTimeout(() => { this.listeners.delete(listener); reject(new Error('Turn timed out')); }, opts.timeoutMs ?? 30 * 60_000).unref?.();
    });
    const started = await this.request('turn/start', { threadId, input: [{ type: 'text', text: goal }] });
    turnId = String(started?.turn?.id ?? '');
    const status = await done;
    return { threadId, turnId, status, message, items: [...items.values()], refused };
  }
}
const labelOf = (s: ItemSummary) => s.type === 'commandExecution' ? '运行命令 ' + (s.command ?? '').slice(0, 80) : s.type === 'fileChange' ? '修改文件 ' + (s.files ?? []).slice(0, 3).join('、') : s.type === 'agentMessage' ? '回复' : s.type || '步骤';
