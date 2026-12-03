#!/usr/bin/env node
import { createServer } from 'node:http';
import { createHash, randomUUID, timingSafeEqual } from 'node:crypto';
import { mkdir, open, readFile, readdir, unlink, writeFile } from 'node:fs/promises';
import { join } from 'node:path';

const max = 3 * 1024 * 1024;
const receiptPattern = /^[a-f0-9]{64}$/;
const header = Buffer.from('HOSHINO1');
const [root, tokenFile, rawPort] = process.argv.slice(2);
if (!root || !tokenFile || !/^\d{1,5}$/.test(rawPort ?? '') || Number(rawPort) > 65_535) {
  throw Error('Usage: node tools/paired-mailbox.mjs <private-directory> <token-file> <port>');
}
const token = (await readFile(tokenFile, 'utf8')).trim();
if (!/^[A-Za-z0-9._~-]{24,512}$/.test(token)) throw Error('Invalid access token');
const expected = Buffer.from('Bearer ' + token, 'utf8');
await mkdir(root, { recursive: true, mode: 0o700 });
const results = join(root, 'results');
await mkdir(results, { recursive: true, mode: 0o700 });
const pending = () => join(root, 'task.hoshino');
const receipt = packet => createHash('sha256').update(packet).digest('hex');

function valid(packet) {
  return packet.length >= 36 && packet.length <= max && packet.subarray(0, 8).equals(header);
}

async function readTask() {
  const file = await open(pending(), 'r').catch(error => {
    if (error.code === 'ENOENT') return undefined;
    throw error;
  });
  if (!file) return undefined;
  try {
    const status = await file.stat();
    if (status.size < 36 || status.size > max) throw Error('Invalid task size');
    const packet = await file.readFile();
    if (!valid(packet)) throw Error('Invalid task envelope');
    return packet;
  } finally { await file.close(); }
}

const server = createServer(async (request, response) => {
  const submitted = Buffer.from(String(request.headers.authorization ?? ''), 'utf8');
  if (submitted.length !== expected.length || !timingSafeEqual(submitted, expected)) {
    response.writeHead(401).end();
    return;
  }
  const path = new URL(request.url, 'http://127.0.0.1').pathname;
  const send = (code, data, headers = {}) => response.writeHead(code, {'Cache-Control':'no-store', 'Content-Type':'application/octet-stream', ...headers}).end(data);
  try {
    if (request.method === 'GET' && path === '/task') {
      const body = await readTask();
      return body ? send(200, body, {'X-Hoshino-Receipt':receipt(body)}) : send(204);
    }
    if (request.method === 'DELETE' && path.startsWith('/task/') && receiptPattern.test(path.slice(6))) {
      const body = await readTask();
      if (!body) return send(404);
      if (receipt(body) !== path.slice(6)) return send(409);
      await unlink(pending());
      return send(204);
    }
    if (request.method === 'POST' && path === '/result') {
      const chunks = [];
      let size = 0;
      for await (const chunk of request) {
        size += chunk.length;
        if (size > max) return send(413);
        chunks.push(chunk);
      }
      const body = Buffer.concat(chunks);
      if (!valid(body)) return send(400);
      if ((await readdir(results)).length >= 1000) return send(507);
      const filename = join(results, randomUUID() + '.hoshino');
      await writeFile(filename, body, {mode:0o600,flag:'wx'});
      return send(201);
    }
    return send(404);
  } catch {
    return send(500);
  }
});
server.requestTimeout = 15_000;
server.headersTimeout = 8_000;
server.listen(Number(rawPort), '127.0.0.1', () => {
  process.stdout.write('Paired mailbox listening on 127.0.0.1:' + server.address().port + '\n');
});
