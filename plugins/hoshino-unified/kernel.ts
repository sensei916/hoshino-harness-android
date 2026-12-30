// M3.5 unified kernel: the one process-wide instance every Hoshino plugin registers with.
// It lives at module scope so any plugin can import it regardless of Cordis load order; the hoshino-unified Cordis
// plugin binds it to dsh's original seams (tools/pre-execute, tools/post-execute, agent/request-finish,
// agent/turn-stopping) and exposes it as the `hoshinoUnified` service plus the kernel_status / kernel_switch tools.
import type { Sessions } from './sessions.js';
import { LazyPluginManifest } from './lazy.js';
import { HookBus, LayerRegistry, LeaseTable, OpLedger, SeamTaps, Switches, type LayerId, type SeamBinder, type TapSeam } from './core.js';

export interface ExecutorApproval { sessionId: string; kind: 'command' | 'file' | 'tool'; title: string; command?: string; cwd?: string; files?: string[]; reason?: string }
export interface Executor {
  id: string; title: string; kind: 'native' | 'external';
  status(): Record<string, unknown>;
}
/** The approval / progress / handoff seams every executor shares (set by the Cordis plugin once the bridge is up). */
export interface ExecutorSeams {
  approve(request: ExecutorApproval, signal?: AbortSignal): Promise<boolean>;
  progress(sessionId: string, text: string): void;
  handoff(args: { goal: string; completed: Array<{ id: string; evidence: string }>; attachments?: string[] }): Promise<{ path: string; id: string }>;
}

class UnifiedKernel {
  readonly switches = new Switches();
  readonly layers = new LayerRegistry();
  readonly hooks = new HookBus(this.switches);
  readonly ledger = new OpLedger();
  readonly leases = new LeaseTable();
  readonly taps = new SeamTaps();
  readonly lazy = new LazyPluginManifest();
  readonly executors = new Map<string, Executor>();
  seams?: ExecutorSeams;
  sessions?: Sessions;
  bound = false;
  registerExecutor(e: Executor) { this.executors.set(e.id, e); return () => { this.executors.delete(e.id); }; }
  /** Register dsh-seam middleware through the kernel, bound on the caller's own context (same position, same disposal). */
  tap(ctx: SeamBinder, seam: TapSeam, handler: (...args: any[]) => any, meta: { name: string; layer: LayerId; component: string; options?: unknown }) { return this.taps.attach(ctx, seam, handler, meta); }
  /** Shorthand used by other plugins: declare a component of a layer, with an optional switch. */
  component(id: string, layer: LayerId, title: string, files: string[], extra: { switch?: [string, string, boolean?]; status?: () => Record<string, unknown>; landed?: boolean; note?: string } = {}) {
    if (extra.switch) this.switches.define(extra.switch[0], extra.switch[1], extra.switch[2] ?? true);
    return this.layers.register({ id, layer, title, files, landed: extra.landed ?? true, ...(extra.switch ? { switch: extra.switch[0] } : {}), ...(extra.status ? { status: extra.status } : {}), ...(extra.note ? { note: extra.note } : {}) });
  }
}

const KEY = Symbol.for('hoshino.unified-kernel');
/** Shared across every copy of this module in the process (hot reload keeps one kernel). */
export const kernel: UnifiedKernel = ((globalThis as any)[KEY] ??= new UnifiedKernel());
export type { UnifiedKernel };
