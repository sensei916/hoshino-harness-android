// m3.4 稳定性插件（不改 dsh 源码，只挂原版 seam）：
//  llm/stream            会话完整性守卫 + Schema 消毒（可逆改名）+ 能力档案（参数剥离 / 纯文本模型图片占位 / 截图滑动窗口）
//                        + 回流时工具名还原、残缺 tool-call JSON 修复、字段类型纠正、近似工具名纠正
//  agent/request-error   诊断记录；「不支持图片 / 参数 / 工具定义」类 400 自动学习后重试一次
//  tools/execute         分级硬超时看门狗；tools/pre-execute + tools/result 单 MCP 服务器 / 连接器熔断
//  tools/post-execute    超大输出落盘 + 摘要回传
//  stability 工具、/mobile/stability 端点：AI 与 App 都能查 / 调设置、导出本机脱敏诊断、按消息截断（删除/撤回/编辑/重试）
import type { Context } from '../../node-host/src/platform.js';
import { defineTool } from '@deepseek-ai/dsh-tools';
import type {} from '@deepseek-ai/dsh-agent';
import type {} from '@deepseek-ai/dsh-llm';
import { mkdir, readFile, rename, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import {
  DEFAULT_STABILITY, mergeSettings, clampSettings, matchesAny, guardTranscript, reportTotal, shapeImages, sanitizeTools,
  repairJson, coerceArgs, nearestToolName, classifyError, HUMAN, redact, summarizeOutput, breakerKey, safeRegex,
  type StabilitySettings, type BreakerState,
} from './core.js';

export const name = 'hoshino-stability';
export const inject = ['androidBridge', 'agents', 'tools', 'webServer', 'connection', 'llm'];

type Counters = { requests: number; repairs: number; orphanCalls: number; orphanResults: number; renamedTools: number; imagesReplaced: number; tempStripped: number; argsRepaired: number; namesFixed: number; watchdogTimeouts: number; breakerTrips: number; outputsSpilled: number; learnedRetries: number };
const text = { schema: { type: 'string' } as const, render: (_: unknown, value: string) => [{ type: 'text' as const, text: value }] };

export async function apply(ctx: Context) {
  const bootstrap = ctx.androidBridge.bootstrap;
  const home = bootstrap.selfHome ?? join(bootstrap.home, 'hoshino');
  const settingsPath = join(home, 'config', 'stability.json');
  const cutsPath = join(home, 'stability', 'cuts.json');
  const settings: StabilitySettings = structuredClone(DEFAULT_STABILITY);
  const learned = { textOnly: new Set<string>(), noTemperature: new Set<string>(), strictSchema: new Set<string>(), alternate: new Set<string>() };
  const counters: Counters = { requests: 0, repairs: 0, orphanCalls: 0, orphanResults: 0, renamedTools: 0, imagesReplaced: 0, tempStripped: 0, argsRepaired: 0, namesFixed: 0, watchdogTimeouts: 0, breakerTrips: 0, outputsSpilled: 0, learnedRetries: 0 };
  const errors: any[] = [];
  let lastRequest: Record<string, unknown> = {};
  const breakers = new Map<string, BreakerState>();
  const cuts = new Map<string, Set<string>>();
  const startedAt = Date.now();

  try { mergeSettings(settings, JSON.parse(await readFile(settingsPath, 'utf8'))); } catch { /* defaults */ }
  clampSettings(settings);
  try { const raw = JSON.parse(await readFile(cutsPath, 'utf8')); for (const [k, v] of Object.entries(raw ?? {})) if (Array.isArray(v)) cuts.set(k, new Set(v.map(String))); } catch { /* none */ }

  const save = async (path: string, value: unknown) => { await mkdir(join(path, '..'), { recursive: true }); await writeFile(path + '.tmp', JSON.stringify(value, null, 2)); await rename(path + '.tmp', path); };
  const saveSettings = async (patch: unknown) => { mergeSettings(settings, patch); clampSettings(settings); await save(settingsPath, settings); return settings; };
  const saveCuts = async () => { const keys = [...cuts.keys()].slice(-64); await save(cutsPath, Object.fromEntries(keys.map(k => [k, [...cuts.get(k)!].slice(-5000)]))); };

  const modelKey = (o: any) => `${o?.provider ?? ''}/${o?.model ?? ''}`;
  const textOnly = (o: any) => settings.profile.enabled && (learned.textOnly.has(modelKey(o)) || matchesAny(String(o?.model ?? ''), settings.profile.textOnlyModels));
  const noTemperature = (o: any) => settings.profile.enabled && (learned.noTemperature.has(modelKey(o)) || matchesAny(String(o?.model ?? ''), settings.profile.noTemperatureModels));
  const strictSchema = (o: any) => learned.strictSchema.has(modelKey(o)) || /gemini/i.test(`${o?.model ?? ''} ${o?.provider ?? ''}`);

  // ------------------------------------------------------------------ 发包前三重安检 + 回流修复
  const rerouted = new WeakSet<object>();
  ctx.on('llm/stream', (options: any, next: () => AsyncIterable<any>) => {
    if (rerouted.has(options)) return next();
    let changed = false;
    const patch: Record<string, unknown> = {};
    counters.requests++;
    // 1) 会话完整性
    let messages: any[] = Array.isArray(options.messages) ? options.messages : [];
    if (settings.guard.enabled && messages.length) {
      const exclude = options.sessionId ? cuts.get(String(options.sessionId)) : undefined;
      const merge = settings.guard.mergeSameRole === 'always' || (settings.guard.mergeSameRole === 'auto' && (strictSchema(options) || learned.alternate.has(modelKey(options))));
      const { messages: fixed, report } = guardTranscript(messages, exclude ?? new Set(), { mergeSameRole: merge });
      const total = reportTotal(report);
      if (total || report.excluded) { messages = fixed; changed = true; counters.repairs += total; counters.orphanCalls += report.orphanCalls; counters.orphanResults += report.orphanResults; }
    }
    // 2) 图片：纯文本模型全转占位，否则只留最近 N 帧
    const isTextOnly = textOnly(options);
    if (isTextOnly || settings.images.keepRecent > 0) {
      const { messages: shaped, replaced } = shapeImages(messages, isTextOnly, settings.images.keepRecent);
      if (replaced) { messages = shaped; changed = true; counters.imagesReplaced += replaced; }
    }
    // 3) 参数剥离
    if (options.temperature !== undefined && noTemperature(options)) { patch.temperature = undefined; changed = true; counters.tempStripped++; }
    // 4) 工具 Schema 消毒 + 名称可逆映射（含 toolHistory 与历史里的 tool-call 名）
    let reverse = new Map<string, string>(); let known: string[] = [];
    const schemaOf = new Map<string, any>();
    if (settings.schema.enabled && (options.tools?.length || options.toolHistory)) {
      const strict = { strictGemini: strictSchema(options) };
      const all = [...(options.toolHistory?.tools ?? []), ...(options.toolHistory?.updates ?? []).flatMap((u: any) => u.additions ?? []), ...(options.tools ?? [])];
      const { forward, reverse: rev, report } = sanitizeTools(all, strict);
      reverse = rev; known = [...forward.keys()];
      // 每个列表单独消毒，但名字统一用全局 forward（保证跨列表一致）
      const clean = (list: readonly any[] | undefined) => list ? list.filter((t, i, a) => t && a.findIndex(x => x?.name === t.name) === i).map((t: any) => { const s = sanitizeTools([t], strict).tools[0]!; return { ...s, name: forward.get(t.name) ?? s.name }; }) : list;
      for (const t of all) if (t?.name) schemaOf.set(t.name, t.parameters);
      if (report.renamed || report.duplicates || report.keysDropped || report.unions || report.fixedObjects || report.refs) {
        changed = true; counters.renamedTools += report.renamed;
        if (options.tools) patch.tools = clean(options.tools);
        if (options.toolHistory) patch.toolHistory = { ...options.toolHistory, tools: clean(options.toolHistory.tools), updates: (options.toolHistory.updates ?? []).map((u: any) => ({ ...u, additions: clean(u.additions) })) };
        if (report.renamed) messages = messages.map((m: any) => m.role === 'assistant' && m.content.some((b: any) => b?.type === 'tool-call' && forward.get(b.name) !== b.name)
          ? { ...m, content: m.content.map((b: any) => b?.type === 'tool-call' && forward.has(b.name) ? { ...b, name: forward.get(b.name) } : b) } : m);
      }
    } else if (options.tools?.length) { known = options.tools.map((t: any) => t.name); for (const t of options.tools) schemaOf.set(t.name, t.parameters); }
    if (changed) patch.messages = messages;
    lastRequest = { at: new Date().toISOString(), provider: options.provider, model: options.model, purpose: options.purpose ?? 'turn', messages: messages.length, tools: (options.tools ?? options.toolHistory?.tools ?? []).length,
      approxChars: (() => { try { return JSON.stringify(messages).length; } catch { return -1; } })(), images: messages.reduce((n: number, m: any) => n + (m.content ?? []).filter((b: any) => b?.type === 'image').length, 0), textOnly: isTextOnly };

    let source: AsyncIterable<any>;
    if (!changed) source = next();
    else {
      let mutated = false;
      if (!Object.isFrozen(options)) { try { for (const [k, v] of Object.entries(patch)) options[k] = v; mutated = true; } catch { mutated = false; } }
      if (mutated) source = next();
      else { const copy = { ...options, ...patch }; rerouted.add(copy); source = ctx.llm.stream(copy); }
    }
    if (!reverse.size && !settings.repair.enabled) return source;
    return (async function* () {
      for await (const chunk of source) {
        if (chunk?.type === 'tool-call-delta' && chunk.name && reverse.has(chunk.name) && reverse.get(chunk.name) !== chunk.name) { yield { ...chunk, name: reverse.get(chunk.name) }; continue; }
        if (chunk?.type === 'block-end' && chunk.block?.type === 'tool-call') {
          let block = chunk.block; let touched = false;
          const original = reverse.get(block.name);
          if (original && original !== block.name) { block = { ...block, name: original }; touched = true; }
          if (settings.repair.enabled) {
            if (!original && known.length && !known.includes(block.name)) { const near = nearestToolName(block.name, known); if (near) { block = { ...block, name: near }; touched = true; counters.namesFixed++; } }
            const fixed = repairJson(String(block.arguments ?? ''));
            let args = fixed ? fixed.text : block.arguments;
            if (fixed?.repaired) { touched = true; counters.argsRepaired++; }
            if (fixed) { try { const c = coerceArgs(JSON.parse(args), schemaOf.get(block.name)); if (c.changed) { args = JSON.stringify(c.value); touched = true; counters.argsRepaired++; } } catch { /* keep */ } }
            if (touched) block = { ...block, arguments: args };
          }
          if (touched) { yield { ...chunk, block }; continue; }
        }
        yield chunk;
      }
    })();
  }, { prepend: true } as any);

  // ------------------------------------------------------------------ 失败：记诊断；能力类 400 学习后重试一次
  const learnedTried = new Map<string, number>();
  ctx.on('agent/request-error', async (payload: any, next: () => Promise<any>) => {
    const { agent, failure, signal } = payload;
    const facts = { code: failure?.code, status: failure?.status, message: String(failure?.message ?? '') };
    const { cls, kind } = classifyError(facts);
    const header = agent?.session?.requestHeader?.();
    const key = `${payload.provider ?? header?.config?.provider ?? ''}/${header?.config?.model ?? ''}`;
    errors.push({ at: new Date().toISOString(), sessionId: String(agent?.id ?? ''), model: key, code: facts.code, status: facts.status, cls, kind, reason: HUMAN[kind]?.reason, message: redact(facts.message).slice(0, 400) });
    if (errors.length > 30) errors.shift();
    if (signal?.aborted || cls !== 'capability') return next();
    const tryKey = `${agent.id}:${payload.turn}:${kind}`;
    if ((learnedTried.get(tryKey) ?? 0) >= 1) return next();
    learnedTried.set(tryKey, 1); if (learnedTried.size > 256) learnedTried.delete(learnedTried.keys().next().value as string);
    if (kind === 'image_unsupported') learned.textOnly.add(key);
    else if (kind === 'param_unsupported') learned.noTemperature.add(key);
    else if (kind === 'tool_schema') learned.strictSchema.add(key);
    else if (kind === 'role_order') learned.alternate.add(key);
    else return next();
    counters.learnedRetries++;
    notify(String(agent.id), `${HUMAN[kind]!.reason}，已自动调整请求（${kind === 'image_unsupported' ? '图片改为文字占位' : kind === 'param_unsupported' ? '去掉不支持的参数' : kind === 'role_order' ? '合并连续的同角色消息' : '改用最严格的工具定义格式'}）并重试一次。`);
    return { kind: 'retry' };
  }, { prepend: true } as any);

  const notify = (sessionId: string, message: string, kind = 'stability') => {
    void ctx.androidBridge.call('context-notice', { sessionId, kind, text: message.slice(0, 600) }, AbortSignal.timeout(10_000)).catch(() => undefined);
  };

  // ------------------------------------------------------------------ 工具硬超时看门狗
  const limitFor = (tool: string) => settings.watchdog.enabled ? settings.watchdog.rules.find(r => safeRegex(r.pattern)?.test(tool))?.ms ?? 0 : 0;
  ctx.on('tools/execute', async (exec: any, next: () => Promise<any>) => {
    const ms = limitFor(String(exec.name));
    if (!ms) return next();
    const upstream: AbortSignal = exec.signal;
    const controller = new AbortController();
    exec.signal = AbortSignal.any([upstream, controller.signal]);
    let timer: NodeJS.Timeout | undefined;
    const running = next();
    running.catch(() => undefined);
    const timeout = new Promise<'timeout'>(resolve => { timer = setTimeout(() => resolve('timeout'), ms); });
    try {
      const winner = await Promise.race([running, timeout]);
      if (winner !== 'timeout') return winner;
      controller.abort(Object.assign(new Error('watchdog'), { name: 'TimeoutError' }));
      counters.watchdogTimeouts++;
      const message = `工具 ${exec.name} 超过 ${Math.round(ms / 1000)} 秒没有返回，已被看门狗中止（资源已请求释放）。换个方法、缩小范围，或告诉用户这一步卡住了。`;
      return { content: [{ type: 'text', text: `Error: ${message}` }], isError: true, error: { message, info: { name: 'HoshinoWatchdog', code: 'TOOL_WATCHDOG_TIMEOUT' } } };
    } finally { clearTimeout(timer); exec.signal = upstream; }
  });

  // ------------------------------------------------------------------ 单 MCP 服务器 / 连接器熔断
  ctx.on('tools/pre-execute', async (exec: any, next: () => Promise<any>) => {
    const key = settings.breaker.enabled ? breakerKey(String(exec.name)) : null;
    const state = key ? breakers.get(key) : undefined;
    if (state && state.openUntil > Date.now()) {
      const left = Math.ceil((state.openUntil - Date.now()) / 1000);
      return { kind: 'deny', reason: `${key!.replace(/^mcp:/, 'MCP 服务器 ')} 连续失败 ${state.failures} 次，已临时隔离（熔断），约 ${left} 秒后自动恢复。不要重复调用它：换用其它工具，或告诉用户它暂时不可用。最后一次错误：${state.lastError}`, info: { name: 'HoshinoBreaker', code: 'CIRCUIT_OPEN' } };
    }
    return next();
  });
  ctx.on('tools/result', (exec: any, result: any) => {
    const key = settings.breaker.enabled ? breakerKey(String(exec?.name)) : null;
    if (!key) return;
    const code = result?.error?.info?.code;
    if (code === 'CIRCUIT_OPEN') return;
    const state = breakers.get(key) ?? { failures: 0, openUntil: 0, lastError: '' };
    if (!result?.isError) { breakers.delete(key); return; }
    state.failures++; state.lastError = redact(String(result?.error?.message ?? '')).slice(0, 160);
    if (state.failures >= settings.breaker.failures) { state.openUntil = Date.now() + settings.breaker.cooldownMs; counters.breakerTrips++; }
    breakers.set(key, state);
  });

  // ------------------------------------------------------------------ 超大输出落盘 + 摘要回传
  const SKIP_OUTPUT = /^(read|read_image|bash|terminal|system_shell|self_read|stability|write|edit)$/;
  ctx.on('tools/post-execute', async (exec: any, result: any, next: () => Promise<any>) => {
    const decision = await next();
    if (!settings.output.enabled || decision?.kind !== 'accept' || decision.value !== undefined || SKIP_OUTPUT.test(String(exec.name))) return decision;
    const content = (decision.content ?? result.content) as any[];
    if (!Array.isArray(content)) return decision;
    const total = content.reduce((n, b) => n + (b?.type === 'text' ? String(b.text ?? '').length : 0), 0);
    if (total <= settings.output.maxChars) return decision;
    const full = content.filter(b => b?.type === 'text').map(b => String(b.text)).join('\n');
    const dir = join(home, 'tool-output', String(exec.agent?.id ?? 'global').replace(/[^\w.-]/g, '_'));
    const path = join(dir, `${Date.now()}-${String(exec.name).replace(/[^\w.-]/g, '_').slice(0, 60)}.txt`);
    try { await mkdir(dir, { recursive: true }); await writeFile(path, full); }
    catch (error) { ctx.logger.warn('output spill failed: %s', error instanceof Error ? error.message.slice(0, 160) : 'error'); return decision; }
    counters.outputsSpilled++;
    let first = true;
    const next2 = content.flatMap(b => b?.type !== 'text' ? [b] : first ? (first = false, [{ ...b, text: summarizeOutput(full, settings.output.headChars, settings.output.tailChars, path) }]) : []);
    return { ...decision, content: next2 };
  });

  // ------------------------------------------------------------------ 状态 / 诊断 / 截断
  const status = () => ({
    settings, learned: { textOnly: [...learned.textOnly], noTemperature: [...learned.noTemperature], strictSchema: [...learned.strictSchema], alternate: [...learned.alternate] },
    counters, lastRequest, recentErrors: errors.slice(-10),
    breakers: Object.fromEntries([...breakers].map(([k, v]) => [k, { ...v, open: v.openUntil > Date.now() }])),
    cutSessions: cuts.size,
  });
  const diagnose = async () => {
    const dist: Record<string, number> = {}; for (const e of errors.slice(-10)) dist[e.kind] = (dist[e.kind] ?? 0) + 1;
    const verdict = (() => {
      const recent = errors.slice(-10); if (!recent.length) return '最近没有模型错误。';
      const c = (cls: string) => recent.filter(e => e.cls === cls).length;
      if (c('config') >= c('transient') && c('config')) return '多为本地配置问题（Key/余额/模型名），去 设置 › 模型 检查。';
      if (c('transient') > 0 && c('transient') >= c('capability')) return '多为服务商或网络的暂时问题（限流/过载/断流），稍后重试或配置备用模型。';
      if (c('capability')) return '多为模型能力问题（不支持图片/参数/工具格式），已自动适配；仍失败请换模型。';
      if (c('context')) return '对话太长，建议压缩上下文。';
      return '原因不明确，见下方错误明细。';
    })();
    const report = {
      generatedAt: new Date().toISOString(), app: 'Hoshino Harness', note: '本报告在手机本地生成，已自动擦除 API Key、Token、Cookie、邮箱、手机号；不会上传到任何地方。',
      verdict, errorDistribution: dist, recentErrors: errors.slice(-10), lastRequest, counters,
      breakers: status().breakers, learned: status().learned, settings,
      kernel: { uptimeSec: Math.round((Date.now() - startedAt) / 1000), node: process.versions.node, rssMb: Math.round(process.memoryUsage().rss / 1048576), heapMb: Math.round(process.memoryUsage().heapUsed / 1048576), platform: `${process.platform}/${process.arch}` },
    };
    const textOut = redact(JSON.stringify(report, null, 2));
    const dir = join(home, 'diagnostics'); await mkdir(dir, { recursive: true });
    const path = join(dir, `hoshino-diagnostics-${new Date().toISOString().replace(/[:.]/g, '-')}.json`);
    await writeFile(path, textOut);
    return { path, verdict, text: textOut };
  };
  const cut = async (sessionId: string, fromSeq: number, toSeq?: number) => {
    const agent: any = ctx.agents.get(sessionId as any);
    if (!agent) throw Error('会话尚未在内核中加载：先打开这个会话再操作');
    if (!Number.isInteger(fromSeq) || fromSeq < 0) throw Error('fromSeq 无效');
    const end = Math.min(Number.isInteger(toSeq) ? toSeq! : agent.session.seq, agent.session.seq);
    const set = cuts.get(sessionId) ?? new Set<string>();
    let n = 0;
    for (let seq = fromSeq; seq < end; seq++) {
      const event = agent.session.eventAt(seq);
      const id = event?.type === 'user/message' ? event.data?.id : (event?.type === 'assistant/message' || event?.type === 'tool/result') ? event.data?.message?.id : undefined;
      if (id && !set.has(String(id))) { set.add(String(id)); n++; }
    }
    cuts.delete(sessionId); cuts.set(sessionId, set);
    await saveCuts();
    return { excluded: n, totalExcluded: set.size, fromSeq, toSeq: end };
  };

  ctx.tools.register(defineTool({
    name: 'stability',
    description: 'Hoshino stability layer: read status (auto-repairs, retries, breakers, recent model errors), read/change its settings (images.keepRecent, output.maxChars, watchdog.rules, breaker.failures/cooldownMs, profile.textOnlyModels, guard/schema/repair switches), export a local redacted diagnostics report, reset circuit breakers, or remove later turns of this conversation from what the model sees (forget_from_seq).',
    parameters: {
      action: { type: 'string', enum: ['status', 'get_settings', 'set_settings', 'diagnose', 'reset_breakers', 'forget_from_seq'], description: 'status (default)' },
      settings: { type: 'object', additionalProperties: true, properties: {}, description: 'Partial settings for set_settings, e.g. {"images":{"keepRecent":3}}' },
      from_seq: { type: 'number', description: 'forget_from_seq: session event seq from which history is excluded from future requests' },
    },
    output: text,
    async execute(args: any, exec: any) {
      switch (args.action ?? 'status') {
        case 'get_settings': return JSON.stringify(settings);
        case 'set_settings': if (!args.settings || typeof args.settings !== 'object') throw Error('settings object required'); return JSON.stringify({ ok: true, settings: await saveSettings(args.settings) });
        case 'diagnose': { const d = await diagnose(); return JSON.stringify({ path: d.path, verdict: d.verdict, report: JSON.parse(d.text) }).slice(0, 20000); }
        case 'reset_breakers': { const n = breakers.size; breakers.clear(); return JSON.stringify({ ok: true, cleared: n }); }
        case 'forget_from_seq': { const id = String(exec?.agent?.id ?? ''); if (!id) throw Error('no calling conversation'); return JSON.stringify(await cut(id, Number(args.from_seq))); }
        default: return JSON.stringify(status()).slice(0, 20000);
      }
    },
  }) as any);

  ctx.effect(() => ctx.webServer.register({ kind: 'exact', path: '/mobile/stability', handler: async (req: any, res: any) => {
    if (req.method !== 'POST' || 'rejection' in ctx.connection.admit(req)) { res.writeHead(403).end(); return; }
    try {
      let raw = ''; for await (const chunk of req) { raw += chunk; if (raw.length > 262144) throw Error('Request too large'); }
      const input = JSON.parse(raw || '{}');
      let value: unknown;
      switch (input.action) {
        case 'status': value = status(); break;
        case 'settings': value = input.settings === undefined ? settings : await saveSettings(input.settings); break;
        case 'defaults': value = DEFAULT_STABILITY; break;
        case 'diagnose': value = await diagnose(); break;
        case 'reset_breakers': breakers.clear(); value = { ok: true }; break;
        case 'cut': value = await cut(String(input.sessionId ?? ''), Number(input.fromSeq), input.toSeq === undefined ? undefined : Number(input.toSeq)); break;
        case 'cuts': value = { ids: [...(cuts.get(String(input.sessionId ?? '')) ?? [])] }; break;
        default: throw Error('Unknown stability action');
      }
      res.writeHead(200, { 'Content-Type': 'application/json' }).end(JSON.stringify(value));
    } catch (failure) {
      res.writeHead(400, { 'Content-Type': 'application/json' }).end(JSON.stringify({ error: failure instanceof Error ? failure.message.slice(0, 600) : 'Stability operation failed' }));
    }
  } } as any));
}
