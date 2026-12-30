import { createHash, randomUUID } from 'node:crypto';
import { mkdir, readFile, rename, writeFile, rm, stat, readdir, realpath, lstat, open } from 'node:fs/promises';
import { constants as FS, renameSync } from 'node:fs';
import { dirname, join, relative, resolve, isAbsolute, sep } from 'node:path';

export const msg = (error: unknown) => (error instanceof Error ? error.message : String(error)).slice(0, 200);

// ------------------------------------------------------------------------------------------------ atomic files
export async function atomicWrite(path: string, data: string | Buffer, commit?: {validate?: () => void}) {
  await mkdir(dirname(path), { recursive: true });
  const tmp = join(dirname(path), `.${randomUUID()}.tmp`);
  try {
    await writeFile(tmp, data, { mode: 0o600, flush: !!commit });
    if (commit) { commit.validate?.(); renameSync(tmp, path); }
    else await rename(tmp, path);
  }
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
