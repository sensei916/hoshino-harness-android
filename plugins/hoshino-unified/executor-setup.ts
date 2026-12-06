// M3.5 beta.2: setup helpers for the optional external executor. Nothing is bundled: the user gives a download address
// and the SHA-256 they expect; the file is only made executable and usable after the hash matches.
import { createHash } from 'node:crypto';
import { chmod, mkdir, rename, rm, open } from 'node:fs/promises';
import { dirname } from 'node:path';

export const MAX_EXECUTOR_BYTES = 512 * 1024 * 1024;
export const SHA256_RE = /^[0-9a-f]{64}$/;

export function normalizeSha256(value: unknown): string {
  const hex = String(value ?? '').trim().toLowerCase().replace(/^sha256[:=]/, '');
  if (!SHA256_RE.test(hex)) throw new Error('SHA-256 校验值应为 64 位十六进制');
  return hex;
}

/** Only https addresses (or http on this device / the local network host the user typed) are accepted. */
export function checkDownloadUrl(raw: unknown): URL {
  let url: URL;
  try { url = new URL(String(raw ?? '').trim()); } catch { throw new Error('下载地址无效'); }
  if (url.protocol === 'https:') return url;
  if (url.protocol === 'http:' && /^(127\.0\.0\.1|localhost|\[::1\])$/.test(url.hostname)) return url;
  throw new Error('下载地址需要以 https:// 开头');
}

export interface DownloadResult { path: string; bytes: number; sha256: string }
/**
 * Stream the file to `<dest>.part`, hashing as it goes. On a hash mismatch, a size overflow or any network error the
 * partial file is deleted and the error is thrown; the destination is replaced atomically only after the hash matches.
 */
export async function downloadVerified(rawUrl: unknown, expected: unknown, dest: string, fetchImpl: typeof fetch = fetch, signal?: AbortSignal): Promise<DownloadResult> {
  const url = checkDownloadUrl(rawUrl);
  const want = normalizeSha256(expected);
  await mkdir(dirname(dest), { recursive: true });
  const part = dest + '.part';
  const hash = createHash('sha256');
  let bytes = 0;
  const file = await open(part, 'w');
  try {
    const res = await fetchImpl(url, { redirect: 'follow', signal });
    if (!res.ok || !res.body) throw new Error(`下载失败：HTTP ${res.status}`);
    const declared = Number(res.headers.get('content-length') ?? 0);
    if (declared > MAX_EXECUTOR_BYTES) throw new Error('文件超过 512 MB，未下载');
    for await (const chunk of res.body as any as AsyncIterable<Uint8Array>) {
      bytes += chunk.byteLength;
      if (bytes > MAX_EXECUTOR_BYTES) throw new Error('文件超过 512 MB，已停止下载');
      hash.update(chunk);
      await file.write(chunk);
    }
    await file.close();
    const got = hash.digest('hex');
    if (got !== want) throw new Error(`校验不一致：下载到的文件 SHA-256 是 ${got}，与填写的 ${want} 不同，文件已删除`);
    await chmod(part, 0o755);
    await rename(part, dest);
    return { path: dest, bytes, sha256: got };
  } catch (error) {
    await file.close().catch(() => undefined);
    await rm(part, { force: true });
    throw error;
  }
}
