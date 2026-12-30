// M3.5 layer 6 + 293 B-mode driver: client for a user-supplied Codex App Server.
// Nothing is bundled into the APK. The user points Hoshino at:
//   - a local executable already installed on-device (`<bin> app-server`, stdio),
//   - a loopback WebSocket (`ws://127.0.0.1:<port>` / `ws://localhost:<port>` / `ws://[::1]:<port>`), or
//   - an encrypted remote WebSocket (`wss://<host>[:port]`) authenticated with a dedicated Keystore Bearer token.
// One protocol family is accepted (PROTOCOL below). B-mode enforces 6 fail-closed gates (transport/auth, version &
// experimentalApi, dynamicTools registration, approvalPolicy=never freedom preservation, scoped/schema-validated tool
// execution without recursion, and epoch/abort fencing) without adding any approval prompts or shrinking freedom.

import { constants as FS } from 'node:fs';
import { access, stat } from 'node:fs/promises';

export const SERVER_VERSION = '0.164.0-alpha.9';
export const MIN_SERVER_VERSION = '0.92.0';
export const PROTOCOL = 'codex-app-server/v2';

export const allowedForDriver = (name: string) =>
  ['self_read', 'self_diff', 'self_inspect', 'self_config_read', 'self_doctor'].includes(name)
  || !['external_executor', 'kernel_switch', 'run_code'].includes(name)
  && !/^(session_|send_message$|interrupt_agent$|list_agents$|isolated_workspace$|self_|plugin_)/.test(name);

export type EndpointKind = 'local-stdio' | 'local-ws' | 'remote-wss' | 'remote-ws' | 'invalid';
export interface EndpointClassification {
  kind: EndpointKind;
  eligibleForB: boolean;
  requiresToken: boolean;
  reason?: string;
}

export interface GateCheck {
  id: 'transport' | 'protocol' | 'dynamic_tools' | 'no_approval' | 'tool_scope' | 'fencing';
  label: string;
  ok: boolean;
  detail: string;
}

export interface DriverProbeResult {
  ok: boolean;
  endpoint: string;
  transport: EndpointKind;
  serverVersion: string | null;
  userAgent: string;
  model: string | null;
  modelProvider: string | null;
  approvalPolicy: string | null;
  sandbox: string | null;
  dynamicToolStyle?: 'typed' | 'flat';
  openLatencyMs?: number;
  checkedAt: number;
  latencyMs: number;
  reason: string;
  checks: GateCheck[];
}

export type DriverErrorCode =
  | 'APPROVAL_FORCED'
  | 'UNSUPPORTED_PROTOCOL'
  | 'THREAD_NOT_FOUND'
  | 'TURN_FAILED'
  | 'TRANSPORT'
  | 'ABORTED';

export class DriverProtocolError extends Error {
  constructor(message: string, readonly code: DriverErrorCode) {
    super(message);
    this.name = 'DriverProtocolError';
  }
}

export type DriverInputItem = { type: 'text'; text: string } | { type: 'image'; url: string };
export type ToolResponse = {
  success: boolean;
  contentItems: ({ type: 'inputText'; text: string } | { type: 'inputImage'; imageUrl: string })[];
};

export interface DriverOptions {
  tools: { name: string; description: string; parameters: any }[];
  signal: AbortSignal;
  timeoutMs?: number;
  threadId?: string;
  developerInstructions?: string;
  onDelta?: (delta: string) => void;
  progress(text: string): void;
  bind?(threadId: string): void;
  execute(name: string, args: Record<string, unknown>, callId: string, signal: AbortSignal): Promise<ToolResponse>;
}

/** The only server→client requests legacy `runTurn` delegation answers; anything else is refused with -32601. */
export const APPROVAL_METHODS: Record<string, 'command' | 'file'> = {
  'item/commandExecution/requestApproval': 'command',
  'item/fileChange/requestApproval': 'file',
};

/** Server→client interactive/approval requests that violate B-mode's no-approval freedom invariant. */
export const FORBIDDEN_DRIVER_REQUESTS = new Set([
  'item/commandExecution/requestApproval',
  'item/fileChange/requestApproval',
  'item/permissions/requestApproval',
  'execCommandApproval',
  'applyPatchApproval',
  'item/tool/requestUserInput',
  'mcpServer/elicitation/request',
]);

export interface ItemSummary {
  id: string;
  type: string;
  status?: string;
  text?: string;
  command?: string;
  exitCode?: number;
  files?: string[];
}
export interface ExecutorHooks {
  noApproval?: boolean;
  approve(request: { kind: 'command' | 'file'; command?: string; cwd?: string; reason?: string; files?: string[] }): Promise<boolean>;
  progress(line: string): void;
}
export interface TurnResult {
  threadId: string;
  turnId: string;
  status: string;
  message: string;
  items: ItemSummary[];
  refused: string[];
}

interface TransportDiagnostics {
  kind: 'ws' | 'stdio';
  opened: boolean;
  openLatencyMs?: number;
  rxFrames: number;
  closeReason?: string;
}

export interface Transport {
  send(line: string): void;
  onLine(fn: (line: string) => void): void;
  onClose(fn: (why: string) => void): void;
  close(): void;
  waitOpen?(timeoutMs: number): Promise<{ openLatencyMs: number }>;
  diagnostics?(): TransportDiagnostics;
  redact?(text: string): string;
}

export function redactError(raw: unknown): string {
  const s = (raw instanceof Error ? raw.message : String(raw ?? '')).replace(/\r\n?/g, '\n');
  return s
    .replace(/Bearer\s+[A-Za-z0-9._~+/=-]{4,}/gi, 'Bearer ***')
    .replace(/\b(sk-[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{16,})\b/g, '***')
    .replace(/([?&](?:token|key|api_key|auth|secret)=)[^&\s]+/gi, '$1***')
    .slice(0, 420);
}

export const LOOPBACK_HOSTS = new Set(['127.0.0.1', 'localhost', '::1', '[::1]']);

export function classifyEndpoint(raw: string): EndpointClassification {
  const endpoint = String(raw ?? '').trim();
  if (!endpoint) return { kind: 'invalid', eligibleForB: false, requiresToken: false, reason: '尚未配置 Codex App Server 地址' };
  if (/\s|\0/.test(endpoint)) {
    return { kind: 'invalid', eligibleForB: false, requiresToken: false, reason: '地址不能包含空白或控制字符' };
  }
  if (endpoint.startsWith('/')) {
    const parts = endpoint.split('/');
    if (parts.includes('..')) {
      return { kind: 'invalid', eligibleForB: false, requiresToken: false, reason: '本机路径不能包含上级目录跳转（..）' };
    }
    return { kind: 'local-stdio', eligibleForB: true, requiresToken: false };
  }
  if (/^wss?:\/\//i.test(endpoint)) {
    let url: URL;
    try { url = new URL(endpoint); } catch {
      return { kind: 'invalid', eligibleForB: false, requiresToken: false, reason: 'WebSocket 地址格式无效' };
    }
    if (url.username || url.password || url.search || url.hash) {
      return { kind: 'invalid', eligibleForB: false, requiresToken: false, reason: '地址不能包含凭据、查询参数或片段' };
    }
    if (url.protocol === 'wss:') {
      return { kind: 'remote-wss', eligibleForB: true, requiresToken: true };
    }
    if (LOOPBACK_HOSTS.has(url.hostname.toLowerCase())) {
      return { kind: 'local-ws', eligibleForB: true, requiresToken: false };
    }
    return {
      kind: 'remote-ws',
      eligibleForB: false,
      requiresToken: false,
      reason: 'B 模式远端连接必须使用 wss:// 并配置独立访问令牌；本机可使用 /绝对路径 或 ws://127.0.0.1:端口',
    };
  }
  return {
    kind: 'invalid',
    eligibleForB: false,
    requiresToken: false,
    reason: '地址需要是本机程序绝对路径（/…）、ws://127.0.0.1:端口 或 wss://主机:端口',
  };
}

export async function verifyLocalExecutable(endpoint: string): Promise<void> {
  let info;
  try { info = await stat(endpoint); } catch {
    throw new DriverProtocolError(`本机程序不存在或不可读：${endpoint}`, 'TRANSPORT');
  }
  if (!info.isFile()) {
    throw new DriverProtocolError(`本机路径不是可执行文件：${endpoint}`, 'TRANSPORT');
  }
  try { await access(endpoint, FS.X_OK); } catch {
    throw new DriverProtocolError(`本机程序缺少可执行权限：${endpoint}`, 'TRANSPORT');
  }
}

const SEMVER_RE = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?$/;

function splitSemver(v: string) {
  const m = SEMVER_RE.exec(v);
  if (!m) return null;
  const pre = m[4] ? m[4].split('.') : [];
  if (pre.some(x => /^0\d+$/.test(x))) return null;
  return { major: Number(m[1]), minor: Number(m[2]), patch: Number(m[3]), pre };
}

export function parseServerVersion(userAgent?: unknown, cliVersion?: unknown, serverInfo?: unknown): string | null {
  const exact = (raw: unknown) => {
    const v = typeof raw === 'string' ? raw.trim().replace(/^v/, '') : '';
    return splitSemver(v) ? v.split('+')[0]! : null;
  };
  const extract = (raw: unknown) => typeof raw === 'string'
    ? exact(/(?:^|[\s:/])(v?\d+\.\d+\.\d+[^\s(;]*)/.exec(raw.trim())?.[1]) : null;
  const si = serverInfo as Record<string, unknown> | undefined;
  return exact(cliVersion) ?? exact(si?.cliVersion) ?? exact(si?.version) ?? extract(si?.userAgent) ?? extract(userAgent);
}

export function compareSemver(a: string, b: string): number {
  const pa = splitSemver(a), pb = splitSemver(b);
  if (!pa || !pb) return a.localeCompare(b);
  if (pa.major !== pb.major) return pa.major - pb.major;
  if (pa.minor !== pb.minor) return pa.minor - pb.minor;
  if (pa.patch !== pb.patch) return pa.patch - pb.patch;
  if (pa.pre.length === 0 && pb.pre.length === 0) return 0;
  if (pa.pre.length === 0) return 1;
  if (pb.pre.length === 0) return -1;
  const len = Math.max(pa.pre.length, pb.pre.length);
  for (let i = 0; i < len; i++) {
    const sa = pa.pre[i], sb = pb.pre[i];
    if (sa === undefined) return -1;
    if (sb === undefined) return 1;
    const na = /^\d+$/.test(sa) ? Number(sa) : null;
    const nb = /^\d+$/.test(sb) ? Number(sb) : null;
    if (na !== null && nb !== null) {
      if (na !== nb) return na - nb;
    } else if (na !== null) {
      return -1;
    } else if (nb !== null) {
      return 1;
    } else if (sa !== sb) {
      return sa < sb ? -1 : 1;
    }
  }
  return 0;
}

export function isSupportedVersion(
  userAgent?: unknown,
  cliVersion?: unknown,
  serverInfo?: unknown,
): { ok: boolean; version: string | null; devBuild?: boolean } {
  const version = parseServerVersion(userAgent, cliVersion, serverInfo);
  if (!version) return { ok: false, version: null };
  const parsed = splitSemver(version);
  // Source-compiled codex-rs / Termux dev builds keep Cargo workspace version 0.0.0; allow them only when live capability gates pass.
  if (parsed && parsed.major === 0 && parsed.minor === 0 && parsed.patch === 0) {
    return { ok: true, version, devBuild: true };
  }
  return { ok: compareSemver(version, MIN_SERVER_VERSION) >= 0, version };
}
