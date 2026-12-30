import { spawn, type ChildProcessWithoutNullStreams } from 'node:child_process';
import { request as httpRequest } from 'node:http';
import { createRequire } from 'node:module';
import { type Transport, redactError, LOOPBACK_HOSTS, DriverProtocolError } from './driver-protocol.js';

export function stdioTransport(bin: string, cwd: string): Transport {
  const child: ChildProcessWithoutNullStreams = spawn(bin, ['app-server'], { cwd, stdio: ['pipe', 'pipe', 'pipe'] });
  let buffer = '';
  let stderrTail = '';
  let ended = false;
  const lines: Array<(l: string) => void> = [];
  const closes: Array<(w: string) => void> = [];
  let rxFrames = 0;
  let closeReason = '';
  const emitClose = (why: string) => {
    if (ended) return;
    ended = true;
    const hint = stderrTail.trim();
    const detail = hint && !why.includes('closed') ? `${why}（${redactError(hint).slice(-180)}）` : why;
    closeReason = detail;
    closes.forEach(f => f(detail));
  };
  child.stdout.setEncoding('utf8').on('data', (d: string) => {
    buffer += d;
    for (let i = buffer.indexOf('\n'); i >= 0; i = buffer.indexOf('\n')) {
      const l = buffer.slice(0, i);
      buffer = buffer.slice(i + 1);
      if (l.trim()) {
        rxFrames++;
        lines.forEach(f => f(l));
      }
    }
  });
  child.stderr.setEncoding('utf8').on('data', (d: string) => {
    stderrTail = (stderrTail + d).slice(-2048);
  });
  child.stdin.on('error', () => emitClose('stdio 已断开'));
  child.on('error', e => emitClose('无法启动：' + e.message));
  child.on('exit', (code, signal) => emitClose(`进程退出（${signal ?? code}）`));
  return {
    send: l => { if (!ended && !child.stdin.destroyed) child.stdin.write(l + '\n'); },
    onLine: f => lines.push(f),
    onClose: f => closes.push(f),
    diagnostics: () => ({ kind: 'stdio', opened: !ended, rxFrames, ...(closeReason ? { closeReason } : {}) }),
    close: () => {
      ended = true;
      try { child.stdin.end(); } catch { /* ignore */ }
      try { child.kill('SIGTERM'); } catch { /* ignore */ }
      setTimeout(() => {
        if (child.exitCode === null && child.signalCode === null) {
          try { child.kill('SIGKILL'); } catch { /* ignore */ }
        }
      }, 2000).unref?.();
    },
  };
}

function loadWsPackage(): any | null {
  try {
    return createRequire(import.meta.url)('ws');
  } catch {
    return null;
  }
}

async function decodeWsPayload(data: unknown): Promise<string> {
  if (typeof data === 'string') return data;
  if (Buffer.isBuffer(data)) return data.toString('utf8');
  if (Array.isArray(data)) {
    return Buffer.concat(data.map(x => (Buffer.isBuffer(x) ? x : Buffer.from(x as any)))).toString('utf8');
  }
  if (data instanceof ArrayBuffer) return Buffer.from(data).toString('utf8');
  if (ArrayBuffer.isView(data)) return Buffer.from(data.buffer, data.byteOffset, data.byteLength).toString('utf8');
  if (data && typeof (data as any).text === 'function') return String(await (data as any).text());
  return String(data ?? '');
}

function formatWsError(err: any, hostLabel: string, handshakeTimeout: number): string {
  const code = String(err?.code ?? '');
  const msg = redactError(err);
  if (code === 'ECONNREFUSED') {
    return `无法连接到 ${hostLabel}（连接被拒绝 ECONNREFUSED），请确认服务已在监听`;
  }
  if (code === 'ETIMEDOUT') return `连接 ${hostLabel} 超时（ETIMEDOUT）`;
  if (code === 'ECONNRESET' || code === 'EPIPE') return `连接被对端重置（${code}）`;
  if (code === 'ENOTFOUND' || code === 'EAI_AGAIN') return `无法解析主机（${code}）`;
  if (/^(CERT_|UNABLE_TO_VERIFY_|DEPTH_ZERO_|ERR_TLS_|SELF_SIGNED)/i.test(code)) {
    return `TLS 证书校验失败（${code}）`;
  }
  if (/Opening handshake has timed out/i.test(msg)) {
    return `WebSocket 握手超时（${hostLabel} 在 ${handshakeTimeout} ms 内未完成 HTTP Upgrade）`;
  }
  return `WebSocket 连接失败：${msg}`;
}

function formatUnexpectedHttp(status: number, hostLabel: string): string {
  if (status === 401) return `服务端要求访问令牌（HTTP 401），请在下方填写并保存令牌`;
  if (status === 403) return `服务端拒绝连接（HTTP 403），请确认令牌有效且服务端允许连接`;
  if (status === 404 || status === 405 || status === 426 || status === 200) {
    return `端口 ${hostLabel} 未接受 WebSocket 升级（HTTP ${status}），请确认服务以 codex app-server --listen ws://... 启动`;
  }
  return `WebSocket 升级失败（HTTP ${status}）`;
}

export async function probeLoopbackReadyz(endpoint: string): Promise<string | null> {
  let url: URL;
  try { url = new URL(endpoint); } catch { return null; }
  if (url.protocol !== 'ws:' || !LOOPBACK_HOSTS.has(url.hostname.toLowerCase())) return null;
  const hostBare = url.hostname.replace(/^\[|\]$/g, '');
  const port = url.port ? Number(url.port) : 80;
  return await new Promise<string | null>(resolve => {
    let deadline: NodeJS.Timeout | undefined;
    const finish = (v: string | null) => { clearTimeout(deadline); resolve(v); };
    try {
      const req = httpRequest(
        {
          hostname: hostBare,
          port,
          path: '/readyz',
          method: 'GET',
          agent: false,
          ...(hostBare === '127.0.0.1' ? { family: 4 } : hostBare === '::1' ? { family: 6 } : {}),
          timeout: 1800,
        },
        res => {
          // Status headers are enough. Never wait for or persist a peer-controlled body.
          finish(`HTTP ${res.statusCode ?? '?'}`);
          res.destroy();
        },
      );
      deadline = setTimeout(() => { finish('timeout'); req.destroy(); }, 1800);
      req.on('timeout', () => { req.destroy(); finish('timeout'); });
      req.on('error', err => finish(String((err as any)?.code ?? redactError(err))));
      req.end();
    } catch {
      finish(null);
    }
  });
}

export function wsTransport(url: string, token?: string, opts?: { connectTimeoutMs?: number }): Transport {
  const startedAt = Date.now();
  const parsed = new URL(url);
  const hostBare = parsed.hostname.replace(/^\[|\]$/g, '');
  const isLoopback = LOOPBACK_HOSTS.has(parsed.hostname.toLowerCase());
  const handshakeTimeout = Math.max(1000, opts?.connectTimeoutMs ?? 12_000);
  const WsPkg = loadWsPackage();
  const GlobalWS = (globalThis as any).WebSocket;
  if (!WsPkg && (!GlobalWS || token)) {
    throw new Error('This runtime has no WebSocket client.');
  }

  const lines: Array<(l: string) => void> = [];
  const closes: Array<(w: string) => void> = [];
  const queue: string[] = [];
  let closed = false;
  let opened = false;
  let openLatencyMs: number | undefined;
  let rxFrames = 0;
  let closeReason = '';

  let resolveOpen!: (v: { openLatencyMs: number }) => void;
  let rejectOpen!: (e: Error) => void;
  const openPromise = new Promise<{ openLatencyMs: number }>((res, rej) => {
    resolveOpen = res;
    rejectOpen = rej;
  });
  void openPromise.catch(() => {});

  const emitClose = (why: string) => {
    if (closed) return;
    closed = true;
    if (token) why = why.replaceAll(token, '***');
    closeReason = why;
    queue.length = 0;
    if (!opened) rejectOpen(new DriverProtocolError(why, 'TRANSPORT'));
    closes.forEach(f => f(why));
  };

  const deliver = (raw: unknown) => {
    void decodeWsPayload(raw)
      .then(text => {
        if (closed) return;
        rxFrames++;
        for (const l of text.split('\n')) {
          if (l.trim()) lines.forEach(f => f(l));
        }
      })
      .catch(() => {});
  };

  const ws: any = WsPkg
    ? new WsPkg(url, {
        perMessageDeflate: false,
        handshakeTimeout,
        ...(token ? { headers: { Authorization: 'Bearer ' + token } } : {}),
        // Loopback ws:// (Termux / adb reverse) must bypass HTTP_PROXY / NODE_USE_ENV_PROXY / Clash directly.
        ...(isLoopback ? { agent: false } : {}),
        ...(hostBare === '127.0.0.1'
          ? { family: 4 }
          : hostBare === '::1'
            ? { family: 6 }
            : { autoSelectFamily: true, autoSelectFamilyAttemptTimeout: 500 }),
      })
    : new GlobalWS(url);

  const sendFrame = (line: string) => {
    // Trailing '\n' is valid RFC 8259 JSON whitespace (accepted cleanly by native codex app-server --listen ws://)
    // and prevents raw WS-to-stdio bridges (e.g. Termux websocat -> codex app-server stdin) from blocking in read_line().
    const frame = line.endsWith('\n') ? line : line + '\n';
    ws.send(frame);
  };

  const onOpen = () => {
    if (closed) return;
    opened = true;
    openLatencyMs = Date.now() - startedAt;
    resolveOpen({ openLatencyMs });
    for (const l of queue.splice(0)) {
      try { sendFrame(l); } catch (err) { emitClose(formatWsError(err, parsed.host, handshakeTimeout)); return; }
    }
  };

  if (WsPkg) {
    let unexpectedHandled = false;
    ws.on('open', onOpen);
    ws.on('message', (data: unknown) => deliver(data));
    ws.on('unexpected-response', (_req: any, res: any) => {
      unexpectedHandled = true;
      const status = Number(res?.statusCode ?? 0);
      emitClose(formatUnexpectedHttp(status, parsed.host));
      res.destroy?.();
      try { ws.terminate(); } catch { /* ignore */ }
    });
    ws.on('error', (err: any) => {
      if (unexpectedHandled) return;
      emitClose(formatWsError(err, parsed.host, handshakeTimeout));
    });
    ws.on('close', (code: number, reasonBuf: Buffer) => {
      if (unexpectedHandled) return;
      const reasonText = reasonBuf && reasonBuf.length ? redactError(reasonBuf.toString('utf8')).slice(0, 120) : '';
      emitClose(`连接关闭（code=${code ?? ''}${reasonText ? '，' + reasonText : ''}）`);
    });
  } else {
    ws.onopen = onOpen;
    ws.onmessage = (e: any) => deliver(e?.data);
    ws.onclose = (e: any) => emitClose(`连接关闭（code=${e?.code ?? ''}）`);
    ws.onerror = () => emitClose(`无法连接到 ${parsed.host}，请确认服务已启动且网络与令牌有效`);
  }

  return {
    send: l => {
      if (closed) return;
      if (opened && ws.readyState === 1) {
        try { sendFrame(l); } catch (err) { emitClose(formatWsError(err, parsed.host, handshakeTimeout)); }
      } else {
        queue.push(l);
      }
    },
    onLine: f => lines.push(f),
    onClose: f => closes.push(f),
    waitOpen: async (timeoutMs: number) => {
      if (opened) return { openLatencyMs: openLatencyMs ?? 0 };
      if (closed) throw new DriverProtocolError(closeReason || '连接已关闭', 'TRANSPORT');
      let timer: NodeJS.Timeout | undefined;
      try {
        return await Promise.race([
          openPromise,
          new Promise<never>((_, rej) => {
            timer = setTimeout(() => {
              const why = `WebSocket 握手超时（${parsed.host} 在 ${timeoutMs} ms 内未完成 HTTP Upgrade）`;
              emitClose(why);
              try { ws.terminate?.(); } catch { /* ignore */ }
              rej(new DriverProtocolError(why, 'TRANSPORT'));
            }, timeoutMs);
            timer.unref?.();
          }),
        ]);
      } finally {
        clearTimeout(timer);
      }
    },
    redact: text => token ? text.replaceAll(token, '***') : text,
    diagnostics: () => ({
      kind: 'ws',
      opened,
      ...(openLatencyMs !== undefined ? { openLatencyMs } : {}),
      rxFrames,
      ...(closeReason ? { closeReason } : {}),
    }),
    close: () => {
      closed = true;
      queue.length = 0;
      if (!opened) rejectOpen(new DriverProtocolError('closed', 'TRANSPORT'));
      try {
        if (ws.readyState === 0 && typeof ws.terminate === 'function') ws.terminate();
        else ws.close();
      } catch { /* ignore */ }
    },
  };
}
