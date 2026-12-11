import type { Context } from '../../node-host/src/platform.js';
import { mkdir, readFile, rename, writeFile } from 'node:fs/promises';
import { dirname, resolve } from 'node:path';

const Id = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
export const name = 'hoshino-squad';
export const inject = ['androidBridge', 'hoshinoUnified', 'agents'];
export interface SquadPolicy {
  lock(id: string): Promise<void>;
  canPresent(id:string):boolean;
  locked(id: string | undefined): boolean;
}
declare module '@deepseek-ai/cordis' { interface Context { hoshinoSquadPolicy: SquadPolicy } }

export async function openSquadPolicy(path: string): Promise<SquadPolicy> {
  const ids = new Set<string>();
  let problem = false;
  try {
    const raw = await readFile(path, 'utf8');
    if (Buffer.byteLength(raw) > 32_000) throw Error('oversized squad policy');
    const decoded: unknown = JSON.parse(raw);
    if (!Array.isArray(decoded) || decoded.length > 512 || decoded.some(id => typeof id !== 'string' || !Id.test(id)))
      throw Error('invalid squad policy');
    for (const id of decoded) ids.add(id);
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== 'ENOENT') problem = true;
  }
  let queue: Promise<unknown> = Promise.resolve();
  return {
    canPresent(id){return !problem && ids.has(id);},
    locked(id) { return !!id && (problem || ids.has(id)); },
    lock(id) {
      const update = queue.then(async () => {
        if (problem || !Id.test(id)) throw Error('Review the local squad policy before using members');
        if (ids.has(id)) return;
        if (ids.size >= 512) throw Error('Too many retired or active member sessions');
        await mkdir(dirname(path), { recursive: true });
        const pending = path + '.tmp';
        await writeFile(pending, JSON.stringify([...ids, id]), { mode: 0o600 });
        await rename(pending, path);
        ids.add(id);
      });
      queue = update.catch(() => {});
      return update;
    },
  };
}

export async function apply(ctx: Context) {
  const root = ctx.androidBridge.bootstrap.selfHome ?? resolve(ctx.androidBridge.bootstrap.home, 'hoshino');
  const policy = await openSquadPolicy(resolve(root, 'squad-readonly-sessions.json'));
  ctx.provide('hoshinoSquadPolicy', policy);
  ctx.hoshinoUnified.tap(ctx, 'tools/pre-execute', async (exec, next) => {
    let agent: typeof exec.agent | undefined = exec.agent;
    for (let i=0; agent && i<8; i++) {
      if (policy.locked(agent.id)) {
        if(i===0 && policy.canPresent(agent.id) && exec.name==='render_interactive_ui') return next();
        return { kind: 'deny' as const, reason: 'A squad discussion session cannot run device, file or general agent tools' };
      }
      const parent = (agent.session.header as {parentSession?: unknown})?.parentSession;
      if (typeof parent !== 'string' || parent === agent.id) break;
      agent = (ctx.agents as any).get?.(parent);
      if (!agent && policy.locked(parent)) return { kind: 'deny' as const, reason: 'A squad discussion session has no tool access' };
    }
    return next();
  }, { name: 'squad no tools', layer: 'lifecycle', component: 'squad-readonly' });
}
