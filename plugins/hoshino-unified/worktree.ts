// M3.5 layer 4: isolated workspaces for subagents that write.
// A writing subagent gets its own copy of the project: a `git worktree` when the folder is a git repository and git
// is installed, otherwise a plain copy with a hash manifest. The session bound to it may only write inside it
// (enforced by the unified PreToolUse hook). Merging back checks every file the copy changed against the base as it
// was when the copy was made; a base file that changed meanwhile is a conflict and nothing is overwritten.
import { execFile } from 'node:child_process';
import { createHash, randomUUID } from 'node:crypto';
import { copyFile, chmod, realpath, mkdir, readFile, readdir, rm, stat, lstat } from 'node:fs/promises';
import { dirname, join, relative, sep, isAbsolute, resolve } from 'node:path';
import { atomicWrite } from './core.js';

const run = (cmd: string, args: string[], cwd: string) => new Promise<{ code: number; out: string; err: string }>(done =>
  execFile(cmd, args, { cwd, timeout: 60_000, maxBuffer: 8 * 1024 * 1024 }, (error, out, err) =>
    done({ code: error ? (typeof (error as any).code === 'number' ? (error as any).code : 127) : 0, out: String(out), err: String(err) })));

export interface Worktree { id: string; base: string; path: string; mode: 'git' | 'copy'; task: string; createdAt: number; sessions: string[]; manifest?: Record<string, string>; branch?: string; merged?: boolean; baseHead?:string; owned?:string[]; contracts?:string[]; cohort?:string; frozen?:boolean }
const SKIP = /^(?:\.git|node_modules|\.hoshino|hoshino-isolated|build|dist|\.gradle)$/;
export const privatePath=(name:string)=>name.split('/').some(x=>/^(?:\.env(?:\..*)?|\.aws|\.gnupg|\.ssh|\.npmrc|\.netrc|local\.properties|secrets?|credentials(?:\.json)?|.*\.(?:pem|key|p12|jks|keystore|pfx))$/i.test(x));
export function ownedBy(w:Worktree,path:string){
  const match=(prefix:string)=>path===prefix||path.startsWith(prefix+'/');
  return !w.frozen&&!w.merged&&!privatePath(path)&&(!w.owned||w.owned.some(match))&&!w.contracts?.some(match);
}
async function safeParent(base:string,file:string){
  const dir=dirname(file);
  let prefix=base;
  for(const part of relative(base,dir).split(sep).filter(Boolean)){
    if(part==='..')throw Error('路径离开了工作副本');
    prefix=join(prefix,part);
    const info=await lstat(prefix).catch((e:any)=>{if(e.code!=='ENOENT')throw e;return null;});
    if(!info)continue;
    if(!info.isDirectory()||await realpath(prefix)!==prefix)throw Error('拒绝经链接写入工作副本');
  }
}
async function transfer(base:string,folder:string,manifest:Record<string,string>,missingOnly:boolean){
  for(const f of Object.keys(manifest)){
    const from=join(base,f),to=join(folder,f);
    await safeParent(folder,to);
    const present=await lstat(to).catch((e:any)=>{if(e.code!=='ENOENT')throw e;return null;});
    if(present&&!present.isFile())throw Error('副本含冲突的链接或目录');
    if(present&&missingOnly)continue;
    await mkdir(dirname(to),{recursive:true});await copyFile(from,to);
  }
}
const MAX_FILES = 20_000, MAX_BYTES = 512 * 1024 * 1024;

export async function hashTree(root: string): Promise<Record<string, string>> {
  const out: Record<string, string> = Object.create(null); let files = 0, bytes = 0;
  const walk = async (dir: string) => {
    for (const entry of await readdir(dir, { withFileTypes: true })) {
      if (SKIP.test(entry.name)||privatePath(entry.name)) continue;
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
  private writes=Promise.resolve();
  constructor(private readonly root: string, private readonly stateFile: string) {}
  async load() { try { for (const w of JSON.parse(await readFile(this.stateFile, 'utf8')) as Worktree[]) this.items.set(w.id, w); } catch (e) { if ((e as NodeJS.ErrnoException)?.code !== 'ENOENT') throw e; } }
  private save() { return this.writes=this.writes.catch(()=>{}).then(()=>atomicWrite(this.stateFile,JSON.stringify([...this.items.values()]))); }
  list() { return [...this.items.values()].map(({ manifest, ...w }) => w); }
  get(id: string) { const w = this.items.get(id); if (!w) throw new Error('Unknown isolated workspace: ' + id); return w; }
  /** The isolated workspace a session is bound to, if any. */
  forSession(sessionId: string) { return [...this.items.values()].find(w => !w.merged && w.sessions.includes(sessionId)); }

  async markMerged(ids:string[]){for(const id of ids)this.get(id).merged=true;await this.save();}
  async checkpoint(){await this.save();}
  async create(base: string, task: string): Promise<Worktree> {
    if(await realpath(base)!==resolve(base))throw Error('需要真实项目路径');
    const info = await lstat(base); if (!info.isDirectory()) throw new Error('Base must be a folder.');
    const inside = relative(base, this.root); if (inside && !inside.startsWith('..') && !isAbsolute(inside) && !inside.startsWith('hoshino-isolated')) throw new Error('The isolation folder cannot live inside the base.');
    const id = randomUUID().slice(0, 8); const path = join(this.root, id);
    await mkdir(this.root, { recursive: true });
    if(await realpath(this.root)!==resolve(this.root))throw Error('隔离目录不能指向链接');
    const top = await run('git', ['rev-parse', '--show-toplevel'], base);
    let w: Worktree;
    if (top.code === 0 && resolve(top.out.trim()) === resolve(base)) {
      const branch = 'hoshino/iso-' + id;
      const add = await run('git', ['worktree', 'add', '-b', branch, path, 'HEAD'], base);
      if (add.code !== 0) throw new Error('git worktree failed: ' + add.err.trim().slice(0, 300));
      // Carry uncommitted base changes into the worktree so the subagent starts from what the user sees.
      const diff = await run('git', ['diff', 'HEAD', '--binary'], base);
      if(diff.code!==0){await run('git',['worktree','remove','--force',path],base);throw Error('无法完整读取工作树差异');}
      if (diff.out.trim()) {
        const patch = join(this.root, id + '.base.patch'); await atomicWrite(patch, diff.out);
        const applied = await run('git', ['apply', '--whitespace=nowarn', patch], path); await rm(patch, { force: true });
        if (applied.code !== 0) { await run('git', ['worktree', 'remove', '--force', path], base); throw new Error('Could not carry uncommitted changes into the worktree: ' + applied.err.slice(0, 200)); }
      }
      const manifest=await hashTree(base);
      // Git diff omits untracked files. Leaving them absent made a later merge appear to delete user edits.
      await transfer(base,path,manifest,true);
      w = { id, base, path, mode: 'git', task, createdAt: Date.now(), sessions: [], branch, manifest,
        baseHead:(await run('git',['rev-parse','HEAD'],path)).out.trim() };
    } else {
      const manifest = await hashTree(base);
      await mkdir(path,{recursive:true});await transfer(base,path,manifest,false);
      w = { id, base, path, mode: 'copy', task, createdAt: Date.now(), sessions: [], manifest };
    }
    this.items.set(id, w); await this.save(); return w;
  }
  async bind(id: string, sessionId: string) { const w = this.get(id); if(!sessionId||w.merged||w.frozen)throw Error('写者会话无效');
    const previous=this.forSession(sessionId);
    if(previous&&previous.id!==id)throw Error('该会话已有写入副本');
    if(w.sessions.length&&!w.sessions.includes(sessionId))throw Error('该副本已由其他写者独占');
    if (!w.sessions.includes(sessionId)) w.sessions.push(sessionId); await this.save(); return w; }

  /** Files the isolated copy changed relative to its starting point, and base files that changed meanwhile. */
  async diff(id: string) {
    const w = this.get(id);
    const now = await hashTree(w.path); const start = w.manifest ?? {}; const base = await hashTree(w.base);
    const changed = [...new Set([...Object.keys(now), ...Object.keys(start)])].filter(f => now[f] !== start[f]).sort();
    const conflicts = changed.filter(f => base[f] !== start[f]||!ownedBy(w,f));
    return { changed, conflicts, removed: changed.filter(f => !(f in now)) };
  }
  /** Copy changed files back. Refuses (writes nothing) when any changed file also changed in the base. */
  async merge(id: string) {
    const w = this.get(id); const { changed, conflicts, removed } = await this.diff(id);
    if(w.owned)throw Error('请使用 worktree_swarm 完成合并前的交集测试');
    if (conflicts.length) return { merged: false, changed, conflicts };
    for(const f of changed){
      await safeParent(w.base,join(w.base,f));await safeParent(w.path,join(w.path,f));
      const s=await lstat(join(w.base,f)).catch((e:any)=>{if(e.code!=='ENOENT')throw e;return undefined;});
      if(s&&!s.isFile())throw Error('合并目标含链接或目录');
    }
    for (const f of changed) {
      const target = join(w.base, f); const rel = relative(w.base, target);
      if (!rel || rel.startsWith('..') || isAbsolute(rel)) throw new Error('Refusing path outside the base: ' + f);
      if (removed.includes(f)) await rm(target, { force: true });
      else {await atomicWrite(target, await readFile(join(w.path, f)));await chmod(target,(await lstat(join(w.path,f))).mode&0o777);}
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
