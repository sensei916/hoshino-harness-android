// M3.5 unified kernel layer — pure parts (no Cordis, no Android), unit-tested in node-host/test/m35-unified.test.mjs.
//
// One registry for the six layers, one lifecycle hook bus (PreToolUse / PostToolUse / OnError / PreCompaction / OnStop),
// one switch table, and the shared guards the layers need: an operation-key ledger (side effects never replay),
// a single-holder lease table (one task drives the virtual screen at a time), and long-artifact drafts
// (write to a draft, validate the structure, publish atomically; a cut-off draft keeps its finished chunks).

import { createHash } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { atomicWrite, msg } from './artifacts.js';

// ------------------------------------------------------------------------------------------------ layers
export type LayerId = 'prefix' | 'dialect' | 'lifecycle' | 'agents' | 'signals' | 'executors' | 'quota' | 'mesh';
export const LAYERS: Array<{ id: LayerId; order: number; title: string }> = [
  { id: 'prefix', order: 1, title: '前缀编译器与工具快照' },
  { id: 'dialect', order: 2, title: 'ModelProfile 方言层' },
  { id: 'lifecycle', order: 3, title: '生命周期钩子与对话记录守卫' },
  { id: 'agents', order: 4, title: '子代理与技能引擎' },
  { id: 'signals', order: 5, title: '确定性工具信号与渲染自检' },
  { id: 'executors', order: 6, title: '双核执行器与本地工坊' },
  { id: 'quota', order: 7, title: '账户与额度' },
  { id: 'mesh', order: 8, title: '远程算力' },
];
export interface Component {
  id: string; layer: LayerId; title: string; files: string[];
  /** Switch id in the shared table, when the user/AI may turn it off. */
  switch?: string;
  /** Live numbers for kernel_status; never throws. */
  status?: () => Record<string, unknown>;
  landed: boolean; note?: string;
}
export class LayerRegistry {
  private components = new Map<string, Component>();
  register(c: Component) { if (!LAYERS.some(l => l.id === c.layer)) throw new Error('Unknown layer: ' + c.layer); this.components.set(c.id, c); return () => { this.components.delete(c.id); }; }
  list() { return [...this.components.values()]; }
  snapshot(switches: Switches) {
    return LAYERS.map(layer => ({
      layer: layer.order, id: layer.id, title: layer.title,
      components: this.list().filter(c => c.layer === layer.id).map(c => {
        let live: Record<string, unknown> | undefined;
        try { live = c.status?.(); } catch (error) { live = { error: error instanceof Error ? error.message.slice(0, 120) : 'status failed' }; }
        return { id: c.id, title: c.title, landed: c.landed, files: c.files, ...(c.switch ? { switch: c.switch, enabled: switches.get(c.switch) } : {}), ...(c.note ? { note: c.note } : {}), ...(live ? { live } : {}) };
      }),
    }));
  }
}

// ------------------------------------------------------------------------------------------------ switches
export class Switches {
  private values = new Map<string, boolean>();
  private defaults = new Map<string, { value: boolean; title: string }>();
  private watchers = new Map<string, Array<(on: boolean) => void>>();
  constructor(public path?: string) {}
  /** Run `fn` now and whenever the switch changes. */
  watch(id: string, fn: (on: boolean) => void) { (this.watchers.get(id) ?? this.watchers.set(id, []).get(id)!).push(fn); fn(this.get(id)); }
  define(id: string, title: string, value = true) { this.defaults.set(id, { value, title }); }
  get(id: string): boolean { return this.values.get(id) ?? this.defaults.get(id)?.value ?? true; }
  list() { return [...this.defaults.entries()].map(([id, d]) => ({ id, title: d.title, enabled: this.get(id), default: d.value })); }
  async set(id: string, value: boolean) {
    if (!this.defaults.has(id)) throw new Error('Unknown switch: ' + id + '. Known: ' + [...this.defaults.keys()].join(', '));
    this.values.set(id, value);
    for (const fn of this.watchers.get(id) ?? []) fn(value);
    if (this.path) await atomicWrite(this.path, JSON.stringify(Object.fromEntries(this.values), null, 2));
  }
  async load() {
    if (!this.path) return;
    try { const data = JSON.parse(await readFile(this.path, 'utf8')); for (const [k, v] of Object.entries(data)) if (typeof v === 'boolean') { this.values.set(k, v); for (const fn of this.watchers.get(k) ?? []) fn(v); } }
    catch (error) { if ((error as NodeJS.ErrnoException)?.code !== 'ENOENT') throw error; }
  }
}

// ------------------------------------------------------------------------------------------------ hook bus
export type HookEvent = 'PreToolUse' | 'PostToolUse' | 'OnError' | 'PreCompaction' | 'OnStop';
export const HOOK_EVENTS: HookEvent[] = ['PreToolUse', 'PostToolUse', 'OnError', 'PreCompaction', 'OnStop'];
export interface ToolUse { name: string; args: Record<string, any>; sessionId: string; callId?: string }
export interface PostToolUse extends ToolUse { ok: boolean; text: string }
export type PreDecision = { deny: string; code: string } | void;
type Handler = (payload: any) => unknown;
interface Entry { name: string; layer: LayerId; order: number; handler: Handler; calls: number; errors: number; lastError?: string }

export class HookBus {
  private entries = new Map<HookEvent, Entry[]>();
  constructor(private readonly switches?: Switches) {}
  on(event: HookEvent, handler: Handler, meta: { name: string; layer: LayerId; order?: number; switch?: string }) {
    if (!HOOK_EVENTS.includes(event)) throw new Error('Unknown hook: ' + event);
    const list = this.entries.get(event) ?? [];
    const entry: Entry = { name: meta.name, layer: meta.layer, order: meta.order ?? 100, calls: 0, errors: 0,
      handler: meta.switch && this.switches ? (p: any) => this.switches!.get(meta.switch!) ? handler(p) : undefined : handler };
    list.push(entry); list.sort((a, b) => a.order - b.order); this.entries.set(event, list);
    return () => { const l = this.entries.get(event) ?? []; const i = l.indexOf(entry); if (i >= 0) l.splice(i, 1); };
  }
  /** PreToolUse: the first handler that denies wins; a handler that throws denies (fail closed) with its message. */
  async pre(payload: ToolUse): Promise<PreDecision> {
    for (const e of this.entries.get('PreToolUse') ?? []) {
      e.calls++;
      try { const d = await e.handler(payload) as PreDecision; if (d && typeof d === 'object' && 'deny' in d) return d; }
      catch (error) { e.errors++; e.lastError = msg(error); return { deny: `${e.name} 检查失败：${e.lastError}`, code: 'HOOK_FAILED' }; }
    }
  }
  /** Observer events: every handler runs; failures are counted and reported, never swallowed silently. */
  async emit(event: Exclude<HookEvent, 'PreToolUse'>, payload: unknown): Promise<string[]> {
    const failures: string[] = [];
    for (const e of this.entries.get(event) ?? []) {
      e.calls++;
      try { await e.handler(payload); } catch (error) { e.errors++; e.lastError = msg(error); failures.push(`${e.name}: ${e.lastError}`); }
    }
    return failures;
  }
  describe() { return HOOK_EVENTS.map(event => ({ event, handlers: (this.entries.get(event) ?? []).map(e => ({ name: e.name, layer: e.layer, calls: e.calls, errors: e.errors, ...(e.lastError ? { lastError: e.lastError } : {}) })) })); }
}
// ------------------------------------------------------------------------------------------------ seam taps
/** dsh seams that older Hoshino middleware still needs beyond the five lifecycle events (wrap-style execute, args
 *  rewriting pre-execute, step/stop/error policies). Registering through the kernel keeps the exact dsh position the
 *  caller had (it is bound on the caller's own Cordis context, so load order and disposal are unchanged) while the
 *  kernel owns the registry: every tap is listed in kernel_status with its calls and errors. Errors are counted and
 *  rethrown unchanged — a tap never swallows a failure. */
export const TAP_SEAMS = ['tools/pre-execute', 'tools/execute', 'tools/post-execute', 'agent/pre-step', 'agent/turn-stopping', 'agent/request', 'agent/request-finish', 'agent/inbox/claimed', 'agent/disposed', 'session/event', 'fs/write-intent', 'fs/edit-intent'] as const;
export type TapSeam = typeof TAP_SEAMS[number];
export interface TapMeta { name: string; layer: LayerId; component: string; options?: unknown }
interface TapEntry { seam: TapSeam; name: string; layer: LayerId; component: string; calls: number; errors: number; lastError?: string }
export type SeamBinder = { on(seam: TapSeam, handler: (...args: any[]) => any, options?: {prepend?:boolean}): unknown };
export class SeamTaps {
  private entries: TapEntry[] = [];
  attach(target: SeamBinder, seam: TapSeam, handler: (...args: any[]) => any, meta: TapMeta) {
    if (!TAP_SEAMS.includes(seam)) throw new Error('Unknown seam: ' + seam);
    const entry: TapEntry = { seam, name: meta.name, layer: meta.layer, component: meta.component, calls: 0, errors: 0 };
    this.entries.push(entry);
    const fail = (error: unknown) => { entry.errors++; entry.lastError = msg(error); throw error; };
    const wrapped = (...args: any[]) => {
      entry.calls++;
      try { const r = handler(...args); return r && typeof (r as any).then === 'function' ? (r as Promise<unknown>).catch(fail) : r; }
      catch (error) { return fail(error); }
    };
    const disposer = meta.options === undefined ? target.on(seam, wrapped) : target.on(seam, wrapped, typeof meta.options === 'boolean' ? {prepend:meta.options} : meta.options as {prepend?:boolean});
    return () => { const i = this.entries.indexOf(entry); if (i >= 0) this.entries.splice(i, 1); if (typeof disposer === 'function') (disposer as () => void)(); };
  }
  list(component?: string) { return this.entries.filter(e => !component || e.component === component); }
  describe() { return TAP_SEAMS.map(seam => ({ seam, taps: this.entries.filter(e => e.seam === seam).map(e => ({ name: e.name, layer: e.layer, component: e.component, calls: e.calls, errors: e.errors, ...(e.lastError ? { lastError: e.lastError } : {}) })) })).filter(s => s.taps.length); }
}

// ------------------------------------------------------------------------------------------------ operation keys
/** Side-effect tools whose stable operation key makes a repeat a no-op. */
export const OP_KEY_FIELDS = ['operation_id', 'op_key', 'idempotency_key'] as const;
export function opKeyOf(args: Record<string, any> | undefined): string | undefined {
  for (const f of OP_KEY_FIELDS) { const v = args?.[f]; if (typeof v === 'string' && /^[A-Za-z0-9._:-]{4,128}$/.test(v)) return v; }
}
export interface OpRecord { key: string; tool: string; sessionId: string; at: number; receipt: string }
export class OpLedger {
  private records = new Map<string, OpRecord>();
  private loaded = false;
  constructor(public path?: string, private readonly ttlMs = 7 * 86400_000, private readonly max = 2000) {}
  private scoped(tool: string, key: string, sid: string) { return JSON.stringify([sid,tool,key]); }
  async load() {
    if (this.loaded || !this.path) { this.loaded = true; return; }
    this.loaded = true;
    try { for (const r of JSON.parse(await readFile(this.path, 'utf8')) as OpRecord[]) if (Date.now() - r.at < this.ttlMs) this.records.set(this.scoped(r.tool, r.key, r.sessionId), r); }
    catch (error) { if ((error as NodeJS.ErrnoException)?.code !== 'ENOENT') throw error; }
  }
  find(tool: string, key: string, sessionId?: string) { const r = sessionId === undefined ? [...this.records.values()].find(x => x.tool === tool && x.key === key) : this.records.get(this.scoped(tool, key, sessionId)); return r && Date.now() - r.at < this.ttlMs ? r : undefined; }
  fingerprints(sid:string){
    return [...this.records.values()].filter(r=>r.sessionId===sid).map(r=>createHash('sha256').update(JSON.stringify([r.tool,r.key])).digest('hex'));
  }
  async complete(rec: Omit<OpRecord, 'at'>) {
    this.records.set(this.scoped(rec.tool, rec.key, rec.sessionId), { ...rec, receipt: rec.receipt.slice(0, 600), at: Date.now() });
    while (this.records.size > this.max) this.records.delete(this.records.keys().next().value as string);
    if (this.path) await atomicWrite(this.path, JSON.stringify([...this.records.values()]));
  }
  get size() { return this.records.size; }
}

// ------------------------------------------------------------------------------------------------ leases
export interface Lease { resource: string; holder: string; until: number; acquiredAt: number }
export class LeaseTable {
  private leases = new Map<string, Lease>();
  constructor(private readonly now = () => Date.now()) {}
  /** Acquire or renew. Returns the blocking lease when another holder owns it. */
  acquire(resource: string, holder: string, ttlMs: number): { ok: true; lease: Lease } | { ok: false; heldBy: Lease } {
    const cur = this.leases.get(resource); const t = this.now();
    if (cur && cur.holder !== holder && cur.until > t) return { ok: false, heldBy: cur };
    const lease = { resource, holder, until: t + ttlMs, acquiredAt: cur?.holder === holder ? cur.acquiredAt : t };
    this.leases.set(resource, lease); return { ok: true, lease };
  }
  async whileHeld<T>(resource: string, holder: string, ttlMs: number, signal: AbortSignal, lost: () => void, task: () => Promise<T>) {
    const renew = () => {
      if (signal.aborted) return false;
      const current = this.leases.get(resource);
      if (current?.holder !== holder || current.until <= this.now()) {
        lost();
        return false;
      }
      return this.acquire(resource, holder, ttlMs).ok;
    };
    if (!renew()) throw Error('租约已失效，请重新观察');
    const timer = setInterval(renew, ttlMs / 3);
    timer.unref?.();
    const stopRenewal = () => clearInterval(timer);
    signal.addEventListener('abort', stopRenewal, { once: true });
    try { return await task(); }
    finally { signal.removeEventListener('abort', stopRenewal); stopRenewal(); renew(); }
  }
  release(resource: string, holder: string) { const cur = this.leases.get(resource); if (cur?.holder === holder) { this.leases.delete(resource); return true; } return false; }
  releaseAll(holder: string) { let n = 0; for (const [k, l] of this.leases) if (l.holder === holder) { this.leases.delete(k); n++; } return n; }
  list() { const t = this.now(); return [...this.leases.values()].filter(l => l.until > t); }
}
/** Tools that act on the agent's virtual screen (android-phone). Reading it (observe/view/query) needs no lease. */
export const VIRTUAL_SCREEN_TOOL = /^phone_(tap|long_press|type_text|clear_text|scroll|swipe|back|press_key|launch_app|do_steps|find|collect|finish|handoff|annotate)$/;
export { atomicWrite, type DraftKind, type DraftMeta, validateStructure, kindFor, artifactTarget, Drafts } from './artifacts.js';
