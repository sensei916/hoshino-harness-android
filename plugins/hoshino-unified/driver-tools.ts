import { validateJsonSchemaValue } from '@deepseek-ai/dsh-tools';
import { digest } from './sessions.js';
import { DriverRpc } from './driver-rpc.js';
import { type ExecutorHooks, type Transport, redactError, APPROVAL_METHODS, PROTOCOL,
  DriverProtocolError, allowedForDriver } from './driver-protocol.js';
import { forbiddenRequest, itemLabel } from './driver-messages.js';

export abstract class ToolSession extends DriverRpc {
  protected async dispatchOne(m: any, hooks: ExecutorHooks, t: Transport) {
    if (!m.method && m.id !== undefined && m.id !== null) {
      const key = String(m.id);
      const p = this.pending.get(key);
      if (!p) return;
      this.pending.delete(key);
      if (m.error) {
        const msg = String(m.error.message ?? 'error');
        this.lastServerError = redactError(msg).slice(0, 160);
        p.reject(Object.assign(new Error(msg), { rpcCode: m.error.code }));
      } else {
        p.resolve(m.result);
      }
      return;
    }
    // JSON-RPC error response with missing or null id (e.g. -32700 parse / -32600 invalid request):
    // surface immediately when a single request (such as initialize) is in flight instead of hanging until timeout.
    if (!m.method && m.error && (m.id === undefined || m.id === null)) {
      const msg = String(m.error.message ?? 'JSON-RPC error');
      this.lastServerError = redactError(msg).slice(0, 160);
      if (this.pending.size === 1) {
        const [onlyKey, onlyPending] = [...this.pending.entries()][0]!;
        if (onlyPending.method !== 'initialize') return;
        this.pending.delete(onlyKey);
        onlyPending.reject(Object.assign(new Error(msg), { rpcCode: m.error.code }));
      }
      return;
    }
    if (m.method && m.id !== undefined && m.id !== null) {
      if (this.probing) {
        if (forbiddenRequest(m.method)) {
          this.probeApprovalSeen = true;
        }
        this.transport?.send(this.wire({ id: m.id, error: { code: -32601, message: 'Probe mode refuses server requests' } }));
        return;
      }
      if (this.lane) return this.dynamic(m, t);
      if (hooks.noApproval && (forbiddenRequest(m.method))) {
        t.send(this.wire({ id: m.id, error: { code: -32601, message: 'Approval disabled' } }));
        this.close();
        return;
      }
      const kind = Object.hasOwn(APPROVAL_METHODS, m.method) ? APPROVAL_METHODS[m.method] : undefined;
      if (!kind) {
        this.transport?.send(this.wire({ id: m.id, error: { code: -32601, message: 'Not supported by Hoshino (' + PROTOCOL + ')' } }));
        this.listeners.forEach(f => f('hoshino/refused', { method: m.method }));
        return;
      }
      const p = m.params ?? {};
      let ok = false;
      try {
        ok = await hooks.approve({
          kind,
          command: Array.isArray(p.command) ? p.command.join(' ') : p.command,
          cwd: p.cwd,
          reason: p.reason,
          files: p.changes ? Object.keys(p.changes) : undefined,
        });
      } catch { ok = false; }
      if (this.transport === t) t.send(this.wire({ id: m.id, result: { decision: ok ? 'accept' : 'decline' } }));
      return;
    }
    if (m.method && this.rxMethods.length < 4 && !this.rxMethods.includes(String(m.method))) {
      this.rxMethods.push(t.redact?.(String(m.method)) ?? String(m.method));
    }
    if (m.method === 'turn/started' && this.startNotice) {
      const id = m.params?.turn?.id ?? m.params?.turnId;
      if (typeof id === 'string' && id) this.startNotice(m.params?.threadId, id);
      return;
    }
    if (this.lane && m.method) {
      const p = m.params, l = this.lane;
      const evTurn = p?.turnId ?? p?.turn?.id;
      if (!l.turn || l.stop.signal.aborted || p?.threadId !== l.thread || (evTurn && evTurn !== l.turn)) return;
      this.touch();
      if (m.method === 'error') {
        const errMsg = redactError(p?.error?.message ?? '服务端错误');
        if (p?.willRetry) l.options.progress('Codex · 连接波动，正在重试：' + errMsg.slice(0, 120));
        else l.turnError = errMsg;
        return;
      }
      if (m.method === 'turn/completed') {
        if (p?.turn?.error?.message) l.turnError = redactError(p.turn.error.message);
        l.finish(String(p?.turn?.status ?? 'completed'));
        return;
      }
      if (m.method === 'item/agentMessage/delta') {
        const delta = String(p?.delta ?? '');
        if (delta) {
          l.streamed += delta;
          l.options.onDelta?.(delta);
        }
        return;
      }
      if (m.method === 'item/started') {
        const type = String(p?.item?.type ?? '');
        if (type && type !== 'agentMessage' && type !== 'userMessage') {
          l.options.progress('Codex · ' + itemLabel(p.item));
        }
        return;
      }
      if (m.method === 'item/completed') {
        const it = p?.item;
        if (it?.type === 'agentMessage') {
          l.message = String(it.text ?? '');
        } else if (it?.type && it.type !== 'userMessage') {
          l.options.progress('Codex · ' + itemLabel(it) + ' 完成');
        }
      }
      return;
    }
    if (m.method) {
      this.touch();
      this.listeners.forEach(f => f(m.method, m.params ?? {}));
    }
  }

  private buildDynamicTools(
    tools: Array<{ name: string; description: string; inputSchema: any }>,
    style: 'typed' | 'flat',
  ) {
    return tools.map(t => (style === 'typed'
      ? { type: 'function', name: t.name, description: t.description, inputSchema: t.inputSchema }
      : { name: t.name, description: t.description, inputSchema: t.inputSchema }));
  }

  protected async startThreadWithCompat(
    baseParams: Record<string, unknown>,
    tools: Array<{ name: string; description: string; inputSchema: any }>,
    timeoutMs: number,
    isProbe: boolean,
  ): Promise<{ opened: any; style: 'typed' | 'flat'; ephemeralUsed: boolean }> {
    let style: 'typed' | 'flat' = this.dynamicToolStyle;
    let useEphemeral = isProbe;
    const sendStart = () => this.request('thread/start', {
      ...baseParams,
      ...(useEphemeral ? { ephemeral: true } : {}),
      dynamicTools: this.buildDynamicTools(tools, style),
    }, timeoutMs);

    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        const opened = await sendStart();
        this.dynamicToolStyle = style;
        return { opened, style, ephemeralUsed: useEphemeral };
      } catch (err) {
        const msg = redactError(err);
        if (style === 'typed' && /unknown field\s+[`'"]?type[`'"]?|did not match any variant.*DynamicTool|invalid.*dynamicTools/i.test(msg)) {
          style = 'flat';
          continue;
        }
        if (style === 'flat' && /missing field\s+[`'"]?type[`'"]?|did not match any variant.*DynamicTool/i.test(msg)) {
          style = 'typed';
          continue;
        }
        if (useEphemeral && /unknown field\s+[`'"]?ephemeral[`'"]?/i.test(msg)) {
          useEphemeral = false;
          continue;
        }
        throw err;
      }
    }
    const opened = await sendStart();
    this.dynamicToolStyle = style;
    return { opened, style, ephemeralUsed: useEphemeral };
  }

  get turnId() { return this.lane?.turn; }

  async steer(text: string) {
    const lane = this.lane;
    if (!lane?.turn || lane.stop.signal.aborted) throw new Error('回合尚未就绪');
    return this.request('turn/steer', { threadId: lane.thread, expectedTurnId: lane.turn, input: [{ type: 'text', text }] });
  }

  private async dynamic(m: any, t: Transport) {
    const lane = this.lane;
    const reply = (value: object) => {
      if (this.transport === t) t.send(this.wire({ id: m.id, ...value }));
    };
    const reject = (code = -32602, message = 'Unsupported or out-of-scope request') => reply({ error: { code, message } });
    const p = m.params;
    if (lane && (forbiddenRequest(m.method))) {
      const error = new DriverProtocolError(`B 服务端强制审批或越界交互，已停止`, 'APPROVAL_FORCED');
      lane.fail(error);
      lane.stop.abort(error);
      reject(-32601, 'Method not permitted in B driver mode');
      this.close();
      return;
    }
    if (!lane?.turn || lane.stop.signal.aborted || !p || p.threadId !== lane.thread || p.turnId !== lane.turn) {
      return reject();
    }
    if (m.method !== 'item/tool/call') return reject(-32601, 'Method not permitted in B driver mode');
    const spec = lane.options.tools.find(x => x.name === p.tool);
    const argsObj = p.arguments;
    if (
      !spec
      || !allowedForDriver(p.tool)
      || p.namespace != null
      || typeof p.callId !== 'string'
      || !p.callId
      || p.callId.length > 256
      || !['string', 'number'].includes(typeof m.id)
      || !argsObj
      || typeof argsObj !== 'object'
      || Array.isArray(argsObj)
      || validateJsonSchemaValue(spec.parameters, argsObj).length
    ) {
      return reject();
    }
    const key = digest([p.tool, argsObj]);
    let call = lane.calls.get(p.callId);
    if (call && call.key !== key) return reject();
    if (!call) {
      const response = lane.options.execute(p.tool, argsObj, p.callId, lane.stop.signal).catch(err => ({
        success: false,
        contentItems: [{
          type: 'inputText' as const,
          text: JSON.stringify({
            error: 'host_execution_failed',
            tool: p.tool,
            retry: 'verify_first',
            message: redactError(err),
          }),
        }],
      }));
      call = { key, response };
      lane.calls.set(p.callId, call);
    }
    const result = await call.response;
    if (this.lane === lane && !lane.stop.signal.aborted) reply({ result });
  }
}
