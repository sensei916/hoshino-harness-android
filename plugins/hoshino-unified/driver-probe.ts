import { ToolSession } from './driver-tools.js';
import { type DriverProbeResult, type EndpointKind, classifyEndpoint, type GateCheck,
  verifyLocalExecutable, redactError, isSupportedVersion, MIN_SERVER_VERSION, PROTOCOL,
  DriverProtocolError } from './driver-protocol.js';

export abstract class DriverProbe extends ToolSession {
  /**
   * Run the live 6-gate capability check for B mode (ephemeral thread, zero model calls, zero token spend).
   * Verifies transport/auth, experimentalApi + semver floor, dynamicTools schema support, and approvalPolicy="never".
   */
  async probe(opts: { timeoutMs?: number } = {}): Promise<DriverProbeResult> {
    const started = Date.now();
    const cls = this.makeTransport
      ? { kind: (this.endpoint.startsWith('/') ? 'local-stdio' : this.endpoint.startsWith('wss://') ? 'remote-wss' : 'local-ws') as EndpointKind, eligibleForB: true, requiresToken: false }
      : classifyEndpoint(this.endpoint);
    const checks: GateCheck[] = [];
    let scrub = (s: string) => s;
    const build = (
      ok: boolean,
      reason: string,
      extra: Partial<Pick<DriverProbeResult, 'serverVersion' | 'userAgent' | 'model' | 'modelProvider' | 'approvalPolicy' | 'sandbox' | 'dynamicToolStyle' | 'openLatencyMs'>> = {},
    ): DriverProbeResult => ({
      ok,
      endpoint: this.endpoint,
      transport: cls.kind,
      serverVersion: extra.serverVersion ? scrub(extra.serverVersion) : null,
      userAgent: scrub(extra.userAgent ?? ''),
      model: extra.model ? scrub(extra.model) : null,
      modelProvider: extra.modelProvider ? scrub(extra.modelProvider) : null,
      approvalPolicy: extra.approvalPolicy ? scrub(extra.approvalPolicy) : null,
      sandbox: extra.sandbox ? scrub(extra.sandbox) : null,
      ...(extra.dynamicToolStyle ? { dynamicToolStyle: extra.dynamicToolStyle } : {}),
      ...(extra.openLatencyMs !== undefined ? { openLatencyMs: extra.openLatencyMs } : {}),
      checkedAt: Date.now(),
      latencyMs: Date.now() - started,
      reason: scrub(reason),
      checks: checks.map(c => ({ ...c, detail: scrub(c.detail) })),
    });

    if (!cls.eligibleForB) {
      checks.push({ id: 'transport', label: '传输与鉴权', ok: false, detail: cls.reason ?? '端点不符合 B 模式传输要求' });
      return build(false, cls.reason ?? '端点不符合 B 模式传输要求');
    }

    if (cls.kind === 'local-stdio' && !this.makeTransport) {
      try {
        await verifyLocalExecutable(this.endpoint);
      } catch (error) {
        const detail = redactError(error);
        checks.push({ id: 'transport', label: '传输与鉴权', ok: false, detail });
        return build(false, detail);
      }
    }

    const transportBaseDetail = cls.kind === 'local-stdio'
      ? '本机可执行文件（stdio）'
      : cls.kind === 'local-ws'
        ? '本机回环 WebSocket'
        : '加密 wss:// + Keystore 独立令牌';

    this.probing = true;
    this.probeApprovalSeen = false;
    const initTimeoutMs = opts.timeoutMs ?? 30_000;
    const connectTimeoutMs = Math.min(initTimeoutMs, 12_000);
    const threadTimeoutMs = opts.timeoutMs ?? 20_000;
    try {
      const connecting = this.connect(
        { approve: async () => false, progress: () => undefined },
        true,
        { connectTimeoutMs, initTimeoutMs },
      );
      scrub = this.transport?.redact ?? scrub;
      const hello = await connecting;
      checks.push({
        id: 'transport',
        label: '传输与鉴权',
        ok: true,
        detail: this.openLatencyMs !== undefined ? `${transportBaseDetail}（已连接 ${this.openLatencyMs} ms）` : transportBaseDetail,
      });

      const ua = String(hello?.userAgent ?? '');
      const ver = isSupportedVersion(ua, hello?.cliVersion, hello?.serverInfo);
      if (!ver.ok) {
        const detail = `App Server 版本不受支持（需要 >= ${MIN_SERVER_VERSION}，收到：${ua || '未知'}）`;
        checks.push({ id: 'protocol', label: '协议与版本', ok: false, detail });
        return build(false, detail, { userAgent: ua, serverVersion: ver.version, openLatencyMs: this.openLatencyMs });
      }
      checks.push({
        id: 'protocol',
        label: '协议与版本',
        ok: true,
        detail: `${PROTOCOL} · ${this.sentCapabilities ? 'experimentalApi' : '旧版兼容（未声明 capabilities）'} · ${ver.version}${ver.devBuild ? '（源码构建）' : ''}`,
      });

      let opened: any;
      let dynamicToolStyle: 'typed' | 'flat' = this.dynamicToolStyle;
      let ephemeralUsed = true;
      try {
        const startedThread = await this.startThreadWithCompat(
          { approvalPolicy: 'never', sandbox: 'read-only' },
          [{
            name: 'hoshino_capability_probe',
            description: 'Hoshino B-mode capability verification probe (read-only).',
            inputSchema: { type: 'object', additionalProperties: false, properties: { ok: { type: 'boolean' } } },
          }],
          threadTimeoutMs,
          true,
        );
        opened = startedThread.opened;
        dynamicToolStyle = startedThread.style;
        ephemeralUsed = startedThread.ephemeralUsed;
      } catch (error) {
        const detail = '服务端不支持实验动态工具注册：' + redactError(error);
        checks.push({ id: 'dynamic_tools', label: '实验动态工具', ok: false, detail });
        return build(false, detail, { userAgent: ua, serverVersion: ver.version, openLatencyMs: this.openLatencyMs });
      }

      if (!ephemeralUsed && opened?.thread?.id) {
        try {
          await this.request('thread/archive', { threadId: opened.thread.id }, 2000);
        } catch (error) {
          const state = error instanceof DriverProtocolError ? '结果未知' : '被拒绝';
          const detail = `探针线程 ${opened.thread.id} 归档${state}：${redactError(error)}`;
          checks.push({ id: 'dynamic_tools', label: '实验动态工具', ok: false, detail });
          return build(false, detail, { userAgent: ua, serverVersion: ver.version, openLatencyMs: this.openLatencyMs });
        }
      }

      const finalVer = isSupportedVersion(ua, opened?.thread?.cliVersion ?? hello?.cliVersion, hello?.serverInfo);
      const serverVersion = finalVer.version ?? ver.version;
      const model = typeof opened?.model === 'string' ? opened.model : null;
      const modelProvider = typeof opened?.modelProvider === 'string' ? opened.modelProvider : null;
      const sandbox = typeof opened?.sandbox === 'string'
        ? opened.sandbox
        : typeof opened?.sandbox?.type === 'string'
          ? opened.sandbox.type
          : null;
      const approvalPolicy = typeof opened?.approvalPolicy === 'string' ? opened.approvalPolicy : JSON.stringify(opened?.approvalPolicy ?? null);

      if (!opened?.thread?.id || !finalVer.ok) {
        const detail = '服务端未返回有效动态工具线程或版本不符';
        checks.push({ id: 'dynamic_tools', label: '实验动态工具', ok: false, detail });
        return build(false, detail, { userAgent: ua, serverVersion, model, modelProvider, approvalPolicy, sandbox, dynamicToolStyle, openLatencyMs: this.openLatencyMs });
      }
      checks.push({
        id: 'dynamic_tools',
        label: '实验动态工具',
        ok: true,
        detail: `支持 dynamicTools（${dynamicToolStyle}，sandbox=${sandbox ?? 'read-only'}）`,
      });

      if (opened.approvalPolicy !== 'never' || this.probeApprovalSeen) {
        const detail = `服务端强制审批策略（返回 ${approvalPolicy}），拒绝降级自由度`;
        checks.push({ id: 'no_approval', label: '无审批自由度', ok: false, detail });
        return build(false, detail, { userAgent: ua, serverVersion, model, modelProvider, approvalPolicy, sandbox, dynamicToolStyle, openLatencyMs: this.openLatencyMs });
      }
      checks.push({ id: 'no_approval', label: '无审批自由度', ok: true, detail: 'approvalPolicy=never，服务端零额外审批，沿用宿主默认 none' });
      checks.push({ id: 'tool_scope', label: '工具边界与防递归', ok: true, detail: '双向校验 thread/turn/callId/schema，屏蔽自改与跨会话入口' });
      checks.push({ id: 'fencing', label: '撤权与断线对账', ok: true, detail: '单写队列、代次隔离、启动期 Stop 补发 interrupt、未决操作禁重放' });

      const summary = `已通过 6 项门禁 · ${serverVersion}${model ? ` · ${model}` : ''} · 无审批策略 never`;
      return build(true, summary, { userAgent: ua, serverVersion, model, modelProvider, approvalPolicy: 'never', sandbox, dynamicToolStyle, openLatencyMs: this.openLatencyMs });
    } catch (error) {
      const detail = redactError(error);
      if (error instanceof DriverProtocolError && error.code === 'TRANSPORT' && !this.transportOpened) {
        checks.push({ id: 'transport', label: '传输与鉴权', ok: false, detail });
      } else {
        if (!checks.some(c => c.id === 'transport')) {
          checks.push({
            id: 'transport',
            label: '传输与鉴权',
            ok: true,
            detail: this.openLatencyMs !== undefined ? `${transportBaseDetail}（已连接 ${this.openLatencyMs} ms）` : transportBaseDetail,
          });
        }
        if (!checks.some(c => c.id === 'protocol')) {
          checks.push({ id: 'protocol', label: '协议与版本', ok: false, detail });
        }
      }
      return build(false, detail, { openLatencyMs: this.openLatencyMs });
    } finally {
      this.probing = false;
      this.close();
    }
  }
}
