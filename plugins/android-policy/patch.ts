import { createHash } from 'node:crypto';

export const MAX_PATCH_BYTES = 2 * 1024 * 1024;
export const textSha256 = (text: string) => createHash('sha256').update(text, 'utf8').digest('hex');

export function planPatch(source: string, expected: string, before: string, after: string): string {
  if (!/^[a-f0-9]{64}$/i.test(expected) || textSha256(source) !== expected.toLowerCase()) {
    throw new Error('Patch conflict: the file changed. Read the new version before editing.');
  }
  if (!before || before === after) throw new Error('Provide a nonempty match and a different replacement.');
  const offset = source.indexOf(before);
  if (offset < 0 || source.indexOf(before, offset + 1) >= 0) throw new Error('Patch context must match exactly once.');
  const result = source.slice(0, offset) + after + source.slice(offset + before.length);
  if (Buffer.byteLength(result) > MAX_PATCH_BYTES) throw new Error('Patch would exceed the 2 MiB review limit.');
  return result;
}
