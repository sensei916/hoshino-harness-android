// M3.5 beta.2 LazyPluginManifest: modules that are not needed for the first screen are listed here with the tools
// they provide and are loaded the first time something needs them (a tool call that names one of their tools, the
// kernel_activate tool, or an idle warm-up the module opts into). Activation is single-flight: concurrent first calls
// share one load. A failed load is recorded with its real error, reported to the caller, and may be retried; it is
// never swallowed or reported as success.

export type LazyState = 'idle' | 'loading' | 'active' | 'failed';
export interface LazyModule {
  id: string;
  title: string;
  /** Tool names this module registers once loaded; calling one triggers activation. */
  tools: string[];
  /** Plugin rows (for display only). */
  plugins: string[];
  /** Warm up in the background once the first screen is up (for modules whose tools must be visible to the model). */
  warm?: 'idle' | 'never';
  load: () => Promise<void>;
}
interface Entry { module: LazyModule; state: LazyState; pending?: Promise<void>; error?: string; loadedMs?: number; attempts: number; activatedBy?: string }

export class LazyActivationError extends Error {
  constructor(readonly moduleId: string, readonly cause: unknown) {
    super(`模块 ${moduleId} 加载失败：${cause instanceof Error ? cause.message : String(cause)}`.slice(0, 400));
    this.name = 'LazyActivationError';
  }
}

export class LazyPluginManifest {
  private entries = new Map<string, Entry>();
  private byTool = new Map<string, string>();
  constructor(private readonly now: () => number = () => Date.now()) {}
  define(module: LazyModule) {
    if (this.entries.has(module.id)) throw new Error('Lazy module already defined: ' + module.id);
    const names = new Set<string>();
    for (const tool of module.tools) {
      const owner = this.byTool.get(tool);
      if (owner) throw new Error(`Tool ${tool} already belongs to lazy module ${owner}`);
      if (names.has(tool)) throw new Error(`Tool ${tool} is listed twice by lazy module ${module.id}`);
      names.add(tool);
    }
    this.entries.set(module.id, { module: { ...module, tools: [...names], plugins: [...module.plugins] }, state: 'idle', attempts: 0 });
    for (const tool of names) this.byTool.set(tool, module.id);
    return this;
  }
  moduleForTool(tool: string) { return this.byTool.get(tool); }
  state(id: string) { return this.entries.get(id)?.state; }
  /** Load a module once. Concurrent callers share the same promise; failure rejects every waiter with the real cause. */
  activate(id: string, reason = 'manual'): Promise<void> {
    const entry = this.entries.get(id);
    if (!entry) return Promise.reject(new Error('Unknown lazy module: ' + id + ' (known: ' + [...this.entries.keys()].join(', ') + ')'));
    if (entry.state === 'active') return Promise.resolve();
    if (entry.pending) return entry.pending;
    entry.state = 'loading'; entry.attempts++; entry.error = undefined; entry.activatedBy = reason;
    const started = this.now();
    // Commit the shared promise before running user-provided load(), including synchronous throws.
    entry.pending = Promise.resolve().then(async () => {
      try {
        await entry.module.load();
        entry.state = 'active'; entry.loadedMs = this.now() - started;
      } catch (error) {
        entry.state = 'failed'; entry.error = (error instanceof Error ? error.message : String(error)).slice(0, 300);
        throw new LazyActivationError(id, error);
      } finally { entry.pending = undefined; }
    });
    return entry.pending;
  }
  /** Activate the module that owns this tool, if any and not yet active. Returns the module id that was (or is) loaded. */
  async ensureTool(tool: string): Promise<string | undefined> {
    const id = this.byTool.get(tool);
    if (!id || this.entries.get(id)!.state === 'active') return undefined;
    await this.activate(id, 'tool:' + tool);
    return id;
  }
  /** Background warm-up of modules that opted in. Returns per-module outcomes; failures are kept in status too. */
  async warm(): Promise<Array<{ id: string; ok: boolean; error?: string }>> {
    const ids = [...this.entries.values()].filter(e => e.module.warm === 'idle' && e.state === 'idle').map(e => e.module.id);
    return Promise.all(ids.map(id => this.activate(id, 'idle-warm').then(() => ({ id, ok: true }), (error: Error) => ({ id, ok: false, error: error.message }))));
  }
  list() {
    return [...this.entries.values()].map(e => ({ id: e.module.id, title: e.module.title, state: e.state, tools: [...e.module.tools], plugins: [...e.module.plugins], warm: e.module.warm ?? 'never', attempts: e.attempts,
      ...(e.loadedMs !== undefined ? { loadedMs: e.loadedMs } : {}), ...(e.activatedBy ? { activatedBy: e.activatedBy } : {}), ...(e.error ? { error: e.error } : {}) }));
  }
}
