// M3.5 layer 4: isolated workspaces for subagents that write.
// A writing subagent gets its own copy of the project: a `git worktree` when the folder is a git repository and git
// is installed, otherwise a plain copy with a hash manifest. The session bound to it may only write inside it
// (enforced by the unified PreToolUse hook). Merging back checks every file the copy changed against the base as it
// was when the copy was made; a base file that changed meanwhile is a conflict and nothing is overwritten.
import { execFile } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { cp, mkdir, readFile, readdir, rm, stat, lstat } from 'node:fs/promises';
import { join, relative, sep, isAbsolute, resolve } from 'node:path';
import { atomicWrite } from './core.js';

const run = (cmd: string, args: string[], cwd: string) => new Promise<{ code: number; out: string; err: string }>(done =>
  execFile(cmd, args, { cwd, timeout: 60_000, maxBuffer: 8 * 1024 * 1024 }, (error, out, err) =>
    done({ code: error ? (typeof (error as any).code === 'number' ? (error as any).code : 127) : 0, out: String(out), err: String(err) })));

export interface Worktree { id: string; base: string; path: string; mode: 'git' | 'copy'; task: string; createdAt: number; sessions: string[]; manifest?: Record<string, string>; branch?: string; merged?: boolean }
const SKIP = /^(?:\.git|node_modules|\.hoshino|hoshino-isolated|build|dist|\.gradle)$/;
const MAX_FILES = 20_000, MAX_BYTES = 512 * 1024 * 1024;

async function hashTree(root: string): Promise<Record<string, string>> {
  const out: Record<string, string> = {}; let files = 0, bytes = 0;
  const walk = async (dir: string) => {
    for (const entry of await readdir(dir, { withFileTypes: true })) {
      if (SKIP.test(entry.name)) continue;
      const full = join(dir, entry.name);
      if (entry.isDirectory()) await walk(full);
      else if (entry.isFile()) {
        const info = await stat(full); files++; bytes += info.size;
        if (files > MAX_FILES || bytes > MAX_BYTES) throw new Error('Folder too large for an isolated copy (over 20,000 files or 512 MiB). Pick a smaller folder.');
        out[relative(root, full).split(sep).join('/')] = createHash('sha256').update(await readFile(full)).digest('hex');
      }
    }
  };
  await walk(root); return out;
}

export class Worktrees {
  private items = new Map<string, Worktree>();
  constructor(private readonly root: string, private readonly stateFile: string) {}
  async load() { try { for (const w of JSON.parse(await readFile(this.stateFile, 'utf8')) as Worktree[]) this.items.set(w.id, w); } catch (e) { if ((e as NodeJS.ErrnoException)?.code !== 'ENOENT') throw e; } }
  private save() { return atomicWrite(this.stateFile, JSON.stringify([...this.items.values()].map(({ manifest, ...w }) => ({ ...w, manifest })), null, 1)); }
  list() { return [...this.items.values()].map(({ manifest, ...w }) => w); }
  get(id: string) { const w = this.items.get(id); if (!w) throw new Error('Unknown isolated workspace: ' + id); return w; }
  /** The isolated workspace a session is bound to, if any. */
  forSession(sessionId: string) { return [...this.items.values()].find(w => !w.merged && w.sessions.includes(sessionId)); }

  async create(base: string, task: string): Promise<Worktree> {
    const info = await lstat(base); if (!info.isDirectory()) throw new Error('Base must be a folder.');
    const inside = relative(base, this.root); if (inside && !inside.startsWith('..') && !isAbsolute(inside) && !inside.startsWith('hoshino-isolated')) throw new Error('The isolation folder cannot live inside the base.');
    const id = randomUUID().slice(0, 8); const path = join(this.root, id);
    await mkdir(this.root, { recursive: true });
    const top = await run('git', ['rev-parse', '--show-toplevel'], base);
    let w: Worktree;
    if (top.code === 0 && resolve(top.out.trim()) === resolve(base)) {
      const branch = 'hoshino/iso-' + id;
      const add = await run('git', ['worktree', 'add', '-b', branch, path, 'HEAD'], base);
      if (add.code !== 0) throw new Error('git worktree failed: ' + add.err.trim().slice(0, 300));
      // Carry uncommitted base changes into the worktree so the subagent starts from what the user sees.
      const diff = await run('git', ['diff', 'HEAD', '--binary'], base);
      if (diff.out.trim()) {
        const patch = join(this.root, id + '.base.patch'); await atomicWrite(patch, diff.out);
        const applied = await run('git', ['apply', '--whitespace=nowarn', patch], path); await rm(patch, { force: true });
        if (applied.code !== 0) { await run('git', ['worktree', 'remove', '--force', path], base); throw new Error('Could not carry uncommitted changes into the worktree: ' + applied.err.slice(0, 200)); }
      }
      w = { id, base, path, mode: 'git', task, createdAt: Date.now(), sessions: [], branch, manifest: await hashTree(base) };
    } else {
      const manifest = await hashTree(base);
      await cp(base, path, { recursive: true, filter: src => !SKIP.test(src.split(sep).at(-1) ?? '') || src === base });
      w = { id, base, path, mode: 'copy', task, createdAt: Date.now(), sessions: [], manifest };
    }
    this.items.set(id, w); await this.save(); return w;
  }
  async bind(id: string, sessionId: string) { const w = this.get(id); if (!w.sessions.includes(sessionId)) w.sessions.push(sessionId); await this.save(); return w; }

  /** Files the isolated copy changed relative to its starting point, and base files that changed meanwhile. */
  async diff(id: string) {
    const w = this.get(id);
    const now = await hashTree(w.path); const start = w.manifest ?? {}; const base = await hashTree(w.base);
    const changed = [...new Set([...Object.keys(now), ...Object.keys(start)])].filter(f => now[f] !== start[f]).sort();
    const conflicts = changed.filter(f => base[f] !== start[f]);
    return { changed, conflicts, removed: changed.filter(f => !(f in now)) };
  }
  /** Copy changed files back. Refuses (writes nothing) when any changed file also changed in the base. */
  async merge(id: string) {
    const w = this.get(id); const { changed, conflicts, removed } = await this.diff(id);
    if (conflicts.length) return { merged: false, changed, conflicts };
    for (const f of changed) {
      const target = join(w.base, f); const rel = relative(w.base, target);
      if (!rel || rel.startsWith('..') || isAbsolute(rel)) throw new Error('Refusing path outside the base: ' + f);
      if (removed.includes(f)) await rm(target, { force: true });
      else await atomicWrite(target, await readFile(join(w.path, f)));
    }
    w.merged = true; await this.save();
    return { merged: true, changed, conflicts: [] as string[] };
  }
  async discard(id: string) {
    const w = this.get(id);
    if (w.mode === 'git') { const r = await run('git', ['worktree', 'remove', '--force', w.path], w.base); if (r.code !== 0) await rm(w.path, { recursive: true, force: true }); if (w.branch) await run('git', ['branch', '-D', w.branch], w.base); }
    else await rm(w.path, { recursive: true, force: true });
    this.items.delete(id); await this.save();
  }
}
