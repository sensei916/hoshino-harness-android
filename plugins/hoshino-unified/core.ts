// M3.5 unified kernel layer — pure parts (no Cordis, no Android), unit-tested in node-host/test/m35-unified.test.mjs.
//
// One registry for the six layers, one lifecycle hook bus (PreToolUse / PostToolUse / OnError / PreCompaction / OnStop),
// one switch table, and the shared guards the layers need: an operation-key ledger (side effects never replay),
// a single-holder lease table (one task drives the virtual screen at a time), and long-artifact drafts
// (write to a draft, validate the structure, publish atomically; a cut-off draft keeps its finished chunks).
import { createHash, randomUUID } from 'node:crypto';
import { mkdir, readFile, rename, writeFile, rm, stat, readdir, realpath, lstat, open } from 'node:fs/promises';
import { constants as FS } from 'node:fs';
import { dirname, join, relative, resolve, isAbsolute, sep } from 'node:path';

// ------------------------------------------------------------------------------------------------ layers
export type LayerId = 'prefix' | 'dialect' | 'lifecycle' | 'agents' | 'signals' | 'executors';
export const LAYERS: Array<{ id: LayerId; order: number; title: string }> = [
  { id: 'prefix', order: 1, title: '前缀编译器与工具快照' },
  { id: 'dialect', order: 2, title: 'ModelProfile 方言层' },
  { id: 'lifecycle', order: 3, title: '生命周期钩子与对话记录守卫' },
  { id: 'agents', order: 4, title: '子代理与技能引擎' },
  { id: 'signals', order: 5, title: '确定性工具信号与渲染自检' },
  { id: 'executors', order: 6, title: '可选外部执行器桥' },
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
export const TAP_SEAMS = ['tools/pre-execute', 'tools/execute', 'tools/post-execute', 'agent/pre-step', 'agent/turn-stopping', 'agent/request', 'agent/request-error', 'agent/inbox/claimed', 'agent/disposed', 'session/event', 'fs/write-intent', 'fs/edit-intent'] as const;
export type TapSeam = typeof TAP_SEAMS[number];
export interface TapMeta { name: string; layer: LayerId; component: string; options?: unknown }
interface TapEntry { seam: TapSeam; name: string; layer: LayerId; component: string; calls: number; errors: number; lastError?: string }
export type SeamBinder = { on(seam: string, handler: (...args: any[]) => any, options?: unknown): unknown };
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
    const disposer = meta.options === undefined ? target.on(seam, wrapped) : target.on(seam, wrapped, meta.options);
    return () => { const i = this.entries.indexOf(entry); if (i >= 0) this.entries.splice(i, 1); if (typeof disposer === 'function') (disposer as () => void)(); };
  }
  list(component?: string) { return this.entries.filter(e => !component || e.component === component); }
  describe() { return TAP_SEAMS.map(seam => ({ seam, taps: this.entries.filter(e => e.seam === seam).map(e => ({ name: e.name, layer: e.layer, component: e.component, calls: e.calls, errors: e.errors, ...(e.lastError ? { lastError: e.lastError } : {}) })) })).filter(s => s.taps.length); }
}
const msg = (error: unknown) => (error instanceof Error ? error.message : String(error)).slice(0, 200);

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
  private scoped(tool: string, key: string) { return tool + '\u0000' + key; }
  async load() {
    if (this.loaded || !this.path) { this.loaded = true; return; }
    this.loaded = true;
    try { for (const r of JSON.parse(await readFile(this.path, 'utf8')) as OpRecord[]) if (Date.now() - r.at < this.ttlMs) this.records.set(this.scoped(r.tool, r.key), r); }
    catch (error) { if ((error as NodeJS.ErrnoException)?.code !== 'ENOENT') throw error; }
  }
  find(tool: string, key: string) { const r = this.records.get(this.scoped(tool, key)); return r && Date.now() - r.at < this.ttlMs ? r : undefined; }
  async complete(rec: Omit<OpRecord, 'at'>) {
    this.records.set(this.scoped(rec.tool, rec.key), { ...rec, receipt: rec.receipt.slice(0, 600), at: Date.now() });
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
  release(resource: string, holder: string) { const cur = this.leases.get(resource); if (cur?.holder === holder) { this.leases.delete(resource); return true; } return false; }
  releaseAll(holder: string) { let n = 0; for (const [k, l] of this.leases) if (l.holder === holder) { this.leases.delete(k); n++; } return n; }
  list() { const t = this.now(); return [...this.leases.values()].filter(l => l.until > t); }
}
/** Tools that act on the agent's virtual screen (android-phone). Reading it (observe/view/query) needs no lease. */
export const VIRTUAL_SCREEN_TOOL = /^phone_(tap|long_press|type_text|clear_text|scroll|swipe|back|press_key|launch_app|do_steps)$/;

// ------------------------------------------------------------------------------------------------ atomic files
export async function atomicWrite(path: string, data: string | Buffer) {
  await mkdir(dirname(path), { recursive: true });
  const tmp = join(dirname(path), `.${randomUUID()}.tmp`);
  try { await writeFile(tmp, data, { mode: 0o600 }); await rename(tmp, path); }
  catch (error) { await rm(tmp, { force: true }); throw error; }
}

// ------------------------------------------------------------------------------------------------ long-artifact drafts
export type DraftKind = 'html' | 'svg' | 'json' | 'markdown' | 'code' | 'text';
export interface DraftMeta { id: string; target: string; kind: DraftKind; createdAt: number; chunks: Array<{ seq: number; bytes: number; sha256: string }>; effects: Array<{ key: string; evidence: string; at: number }>; published?: { at: number; sha256: string } ; note?: string }
const VOID = new Set(['area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta', 'source', 'track', 'wbr', '!doctype']);
/** Structural check. Returns compact error codes with a short location; empty = publishable. */
export function validateStructure(kind: DraftKind, text: string): string[] {
  const issues: string[] = [];
  if (!text.trim()) return ['EMPTY'];
  if (kind === 'json') { try { JSON.parse(text); } catch (e) { issues.push('JSON_INVALID:' + msg(e).slice(0, 80)); } return issues; }
  if (kind === 'html' || kind === 'svg') {
    const body = text.replace(/<!--[\s\S]*?-->/g, '').replace(/<(script|style)\b[^>]*>[\s\S]*?<\/\1\s*>/gi, '<$1></$1>').replace(/<!\[CDATA\[[\s\S]*?\]\]>/g, '');
    if (/<(script|style)\b[^>]*>(?![\s\S]*<\/\1\s*>)/i.test(body)) issues.push('UNCLOSED_RAW_BLOCK');
    const stack: string[] = [];
    const re = /<\/?([A-Za-z!][A-Za-z0-9:._-]*)([^<>]*?)(\/?)>/g; let m: RegExpExecArray | null;
    while ((m = re.exec(body))) {
      const name = m[1]!.toLowerCase(); const closing = m[0].startsWith('</');
      if (name.startsWith('!') || name.startsWith('?')) continue;
      if (kind === 'html' && VOID.has(name)) continue;
      if (m[3] === '/' && !closing) continue;
      if (!closing) { stack.push(name); continue; }
      if (stack.at(-1) === name) { stack.pop(); continue; }
      if (kind === 'html' && stack.includes(name)) { while (stack.length && stack.at(-1) !== name) stack.pop(); stack.pop(); continue; } // HTML allows implied closes (p, li, td…)
      issues.push('TAG_MISMATCH:' + name); break;
    }
    if (/<[A-Za-z][^>]*$/.test(body.trimEnd())) issues.push('TRUNCATED_TAG');
    const html = kind === 'html' && /<html\b/i.test(body);
    if (kind === 'svg' && !/^\s*(<\?xml[^>]*>\s*)?<svg\b/i.test(body)) issues.push('SVG_ROOT_MISSING');
    const required = kind === 'svg' ? ['svg'] : html ? ['html'] : [];
    if (!issues.some(i => i.startsWith('TAG_MISMATCH'))) for (const r of required) if (stack.includes(r)) issues.push('UNCLOSED:' + r);
    if (!issues.length && stack.length && kind === 'svg') issues.push('UNCLOSED:' + stack.at(-1));
    return issues;
  }
  if (kind === 'markdown') { if (((text.match(/^\s*(```|~~~)/gm) ?? []).length) % 2) issues.push('FENCE_UNCLOSED'); return issues; }
  if (kind === 'code') {
    const pairs: Record<string, string> = { ')': '(', ']': '[', '}': '{' }; const stack: string[] = [];
    const stripped = text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|[^:])\/\/.*$/gm, '$1').replace(/#.*$/gm, '').replace(/(["'`])(?:\\.|(?!\1)[^\\\n])*\1/g, '""');
    for (const ch of stripped) { if ('([{'.includes(ch)) stack.push(ch); else if (ch in pairs) { if (stack.pop() !== pairs[ch]) { issues.push('BRACKET_MISMATCH:' + ch); break; } } }
    if (!issues.length && stack.length) issues.push('BRACKET_UNCLOSED:' + stack.at(-1));
    return issues;
  }
  return issues;
}
export function kindFor(path: string, declared?: string): DraftKind {
  if (declared && ['html', 'svg', 'json', 'markdown', 'code', 'text'].includes(declared)) return declared as DraftKind;
  const ext = path.toLowerCase().split('.').at(-1) ?? '';
  if (ext === 'html' || ext === 'htm') return 'html'; if (ext === 'svg') return 'svg'; if (ext === 'json') return 'json';
  if (ext === 'md' || ext === 'markdown') return 'markdown';
  if (/^(ts|tsx|js|jsx|mjs|cjs|kt|kts|java|c|cc|cpp|h|hpp|rs|go|swift|css|scss|py|sh)$/.test(ext)) return 'code';
  return 'text';
}

/** Publish inside the selected workspace (or its assigned isolation root), not through links. */
export async function artifactTarget(root: string, path: string): Promise<string> {
  if (!path.trim() || path.includes('\0')) throw new Error('Invalid artifact target');
  const canonicalRoot = await realpath(root);
  const requested = resolve(root, path);
  const rel = relative(resolve(root), requested);
  if (!rel || rel === '..' || rel.startsWith('..' + sep) || isAbsolute(rel))
    throw new Error('Artifact target must be inside the current workspace');
  let current = canonicalRoot;
  for (const part of rel.split(sep)) {
    current = join(current, part);
    const info = await lstat(current).catch(error => {
      if (error?.code !== 'ENOENT') throw error;
      return undefined;
    });
    if (info?.isSymbolicLink()) throw new Error('Artifact targets cannot use symbolic links');
    if (info && (current === join(canonicalRoot, rel) ? !info.isFile() : !info.isDirectory()))
      throw new Error('Artifact target is not a writable regular file');
  }
  return current;
}

const DRAFT_LIMIT = 8 * 1024 * 1024;
const CHUNK_LIMIT = 512 * 1024;
// meta.json is replaced atomically and is the sole commit marker. A process kill
// after content is written but before metadata replacement leaves an uncommitted suffix.
function committedSize(m: DraftMeta): number {
  if (!Array.isArray(m.chunks) || m.chunks.length > 256) throw Error('Invalid saved draft index.');
  let total=0;
  for (const [i,c] of m.chunks.entries()) {
    if (c?.seq !== i || !Number.isSafeInteger(c.bytes) || c.bytes < 0 || c.bytes > CHUNK_LIMIT || !/^[a-f0-9]{64}$/i.test(c.sha256)) throw Error('Invalid saved draft chunk.');
    total+=c.bytes;
  }
  if(total>DRAFT_LIMIT)throw Error('Draft exceeds 8 MiB.');
  return total;
}
async function readPrefix(fd: Awaited<ReturnType<typeof open>>, size: number): Promise<Buffer> {
  const bytes=Buffer.allocUnsafe(size);
  for(let pos=0;pos<size;){
    const part=await fd.read(bytes,pos,size-pos,pos);
    if (!part.bytesRead) throw Error('Saved draft is incomplete; no file was replaced.');
    pos+=part.bytesRead;
  }
  return bytes;
}
async function matchesPublished(m:DraftMeta,path:string) {
  const expected=m.published?.sha256;
  if(!expected)return false;
  const size=committedSize(m);
  const fd=await open(path,FS.O_RDONLY|FS.O_NOFOLLOW|FS.O_NONBLOCK).catch(()=>undefined);
  if(!fd)return false;
  try{
    const before=await fd.stat({bigint:true});
    if(!before.isFile()||before.nlink!==1n||before.size!==BigInt(size))return false;
    const bytes=await readPrefix(fd,size);
    const after=await lstat(path,{bigint:true});
    return after.isFile()&&before.dev===after.dev&&before.ino===after.ino&&before.size===after.size&&before.ctimeNs===after.ctimeNs&&
      createHash('sha256').update(bytes).digest('hex')===expected;
  }catch{return false;}finally{await fd.close();}
}
export class Drafts {
  constructor(private readonly root: string) {}
  private readonly mutations = new Map<string, Promise<unknown>>();
  private async serialize<T>(id: string, fn: () => Promise<T>): Promise<T> {
    const pending = (this.mutations.get(id) ?? Promise.resolve()).catch(() => undefined).then(fn);
    this.mutations.set(id, pending);
    try { return await pending; } finally { if (this.mutations.get(id) === pending) this.mutations.delete(id); }
  }
  private dir(id: string) { if (!/^[a-f0-9-]{36}$/.test(id)) throw new Error('Unknown draft id'); return join(this.root, id); }
  async meta(id: string): Promise<DraftMeta> {
    try { return JSON.parse(await readFile(join(this.dir(id), 'meta.json'), 'utf8')); }
    catch (error) { if ((error as NodeJS.ErrnoException)?.code === 'ENOENT') throw new Error('Draft not found: ' + id); throw error; }
  }
  private save(m: DraftMeta) { return atomicWrite(join(this.dir(m.id), 'meta.json'), JSON.stringify(m, null, 2)); }
  async begin(target: string, kind: DraftKind, note?: string) {
    const id = randomUUID();
    const m: DraftMeta = { id, target, kind, createdAt: Date.now(), chunks: [], effects: [], ...(note ? { note: note.slice(0, 400) } : {}) };
    await mkdir(this.dir(id), { recursive: true }); await writeFile(join(this.dir(id), 'content'), ''); await this.save(m);
    return m;
  }
  /** Append chunk `seq` (0,1,2…). A chunk already written is skipped (idempotent continuation); a gap is refused. */
  append(id: string, seq: number, content: string) { return this.serialize(id, () => this.appendChunk(id, seq, content)); }
  private async appendChunk(id: string, seq: number, content: string) {
    const m = await this.meta(id);
    if (m.published) throw new Error('Draft already published; start a new one to change it.');
    const bytes = Buffer.byteLength(content);
    if (bytes > CHUNK_LIMIT) throw new Error('Write this artifact in smaller chunks (512 KiB per chunk).');
    const sha = createHash('sha256').update(content).digest('hex');
    const done = m.chunks.find(c => c.seq === seq);
    if (done) return { meta: m, skipped: true, sameContent: done.sha256 === sha };
    if (seq !== m.chunks.length) throw new Error(`Next chunk is seq ${m.chunks.length}; got ${seq}.`);
    const offset=committedSize(m);
    if (m.chunks.length >= 256 || offset + bytes > DRAFT_LIMIT) throw new Error('Draft exceeds 8 MiB or 256 chunks; split it into separate files.');
    const fd=await open(join(this.dir(id),'content'),FS.O_RDWR|FS.O_NOFOLLOW|FS.O_NONBLOCK);
    try{
      const st=await fd.stat();
      if(!st.isFile()||st.nlink!==1||st.size<offset||st.size>DRAFT_LIMIT)throw Error('Invalid or incomplete saved draft; no file was replaced.');
      // Replace only the uncommitted suffix of this private draft. Never touch the
      // destination, replay a finished chunk or repeat an already recorded action.
      if(st.size>offset)await fd.truncate(offset);
      const chunk=Buffer.from(content,'utf8');
      for(let pos=0;pos<chunk.length;){
        const part=await fd.write(chunk,pos,chunk.length-pos,offset+pos);
        if(!part.bytesWritten)throw Error('Could not save this chunk.');pos+=part.bytesWritten;
      }
    }finally{await fd.close();}
    m.chunks.push({ seq, bytes, sha256: sha }); await this.save(m);
    return { meta: m, skipped: false, sameContent: true };
  }
  private async verifiedContent(m: DraftMeta) {
    const size=committedSize(m);
    const fd=await open(join(this.dir(m.id),'content'),FS.O_RDONLY|FS.O_NOFOLLOW|FS.O_NONBLOCK);
    try{
      const st=await fd.stat();
      if(!st.isFile()||st.nlink!==1||st.size<size||st.size>DRAFT_LIMIT)throw Error('Invalid or incomplete saved draft; no file was replaced.');
      const bytes=await readPrefix(fd,size);
      let pos=0;
      for(const c of m.chunks){
        if(createHash('sha256').update(bytes.subarray(pos,pos+c.bytes)).digest('hex')!==c.sha256)throw Error('Saved chunk failed its checksum; no file was replaced.');
        pos+=c.bytes;
      }
      return bytes.toString('utf8');
    }finally{await fd.close();}
  }
  async content(id: string) {return this.verifiedContent(await this.meta(id));}
  async validate(id: string) { const m = await this.meta(id); return validateStructure(m.kind, await this.verifiedContent(m)); }
  /** Record a side effect in the same serialization domain as chunk publication. */
  effect(id: string, key: string, evidence: string) {return this.serialize(id, async()=>{
    const m = await this.meta(id);
    if (m.effects.some(e => e.key === key)) return { meta: m, duplicate: true };
    m.effects.push({ key, evidence: evidence.slice(0, 600), at: Date.now() }); await this.save(m);
    return { meta: m, duplicate: false };
  });}
  /** Validate, then atomically replace `resolvedTarget`. Nothing is written when validation fails. */
  publish(id: string, resolvedTarget: string, force = false) { return this.serialize(id, () => this.publishFile(id, resolvedTarget, force)); }
  private async publishFile(id: string, resolvedTarget: string, force: boolean) {
    const m = await this.meta(id);
    if (m.published) {
      if (!await matchesPublished(m,resolvedTarget)) throw Error('目标文件已被移动或修改，不能用旧记录说它仍是这个版本。没有覆盖任何文件。');
      return { meta: m, issues: [] as string[], already: true };
    }
    const text = await this.verifiedContent(m);
    const issues = validateStructure(m.kind, text);
    if (issues.length && !force) return { meta: m, issues, already: false };
    await atomicWrite(resolvedTarget, text);
    m.published = { at: Date.now(), sha256: createHash('sha256').update(text).digest('hex') }; await this.save(m);
    return { meta: m, issues, already: false };
  }
  async list() {
    let names: string[] = [];
    try { names = await readdir(this.root); } catch (error) { if ((error as NodeJS.ErrnoException)?.code !== 'ENOENT') throw error; }
    const out: DraftMeta[] = [];
    for (const n of names) if (/^[a-f0-9-]{36}$/.test(n)) { try { out.push(await this.meta(n)); } catch { /* half-created draft: skipped from the listing */ } }
    return out.sort((a, b) => b.createdAt - a.createdAt);
  }
  discard(id: string) {return this.serialize(id,async()=>{ await stat(this.dir(id)); await rm(this.dir(id), { recursive: true, force: true }); });}
  /** What a continuation needs: next seq, a tail to resume from, finished side effects. */
  resume(id: string, resolveTarget?:(path:string)=>Promise<string>) {return this.serialize(id, async()=>{
    const m = await this.meta(id), text=await this.verifiedContent(m);
    // Host resolves its own workspace path. An old record alone proves only a past save.
    const current=m.published && resolveTarget ? await resolveTarget(m.target).then(p=>matchesPublished(m,p),()=>false) : false;
    return { id, target: m.target, kind: m.kind, nextSeq: m.chunks.length, bytes: Buffer.byteLength(text), tail: text.slice(-600), effectsDone: m.effects.map(e => e.key), published: current,
      publication: !m.published?'draft':!resolveTarget?'not-checked':current?'current':'changed-or-unavailable', issues: validateStructure(m.kind, text) };
  });}
}
