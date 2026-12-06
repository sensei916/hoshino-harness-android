import { createHash, randomUUID } from 'node:crypto';
import { createReadStream } from 'node:fs';
import { lstat, mkdir, writeFile } from 'node:fs/promises';
import { isAbsolute, join, relative, sep } from 'node:path';
import type { Data } from './config.js';

type ResolvePath = (path: string) => Promise<string>;

export async function writeHandoff(workspace: string, resolvePath: ResolvePath, args: Data, revision?: string) {
  const goal = String(args.goal ?? '').trim().slice(0, 4000);
  if (!goal) throw new Error('A handoff needs a task goal.');
  const completed = (Array.isArray(args.completed) ? args.completed : []).slice(0, 30).flatMap(row => {
    if (!row || typeof row.id !== 'string' || !/^[A-Za-z0-9._-]{1,64}$/.test(row.id) || typeof row.evidence !== 'string') return [];
    return [{ id: row.id, evidence: row.evidence.slice(0, 900), replay: false }];
  });
  if (new Set(completed.map(row => row.id)).size !== completed.length) throw new Error('Duplicate completed operation IDs.');
  const attachments = [];
  for (const supplied of (Array.isArray(args.attachments) ? args.attachments : []).slice(0, 16)) {
    if (typeof supplied !== 'string') throw new Error('Attachment paths must be strings.');
    const path = await resolvePath(supplied);
    const name = relative(workspace, path).split(sep).join('/');
    if (!name || isAbsolute(name) || name.startsWith('../') ||
        name.split('/').some(part => part.startsWith('.') || /^(?:signing|credentials?|secrets?|tokens?)$/i.test(part)) ||
        /\.(?:keystore|jks|pem|key)$/i.test(name)) throw new Error('Choose a non-credential attachment within the workspace.');
    const info = await lstat(path);
    if (!info.isFile() || info.size > 64 * 1024 * 1024) throw new Error('Attachment must be a regular workspace file up to 64 MiB.');
    const sha = createHash('sha256');
    for await (const chunk of createReadStream(path)) sha.update(chunk);
    const after = await lstat(path);
    if (after.ino !== info.ino || after.size !== info.size || after.mtimeMs !== info.mtimeMs) throw new Error('Attachment changed while recording the handoff.');
    attachments.push({ path: name, bytes: info.size, sha256: sha.digest('hex') });
  }
  const id = randomUUID();
  const record = { format: 'hoshino-handoff', version: 1, id, goal, completed, workspaceRevision: revision ?? null, attachments };
  const directory = await resolvePath('handoffs');
  await mkdir(directory, { recursive: true });
  const path = await resolvePath(join(directory, id + '.json'));
  await writeFile(path, JSON.stringify(record, null, 2) + '\n', { flag: 'wx', mode: 0o600 });
  return { path, id, completed: completed.length, attachments: attachments.length };
}
