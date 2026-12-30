import { createUserMessage, type GenerateOptions, type TokenUsage, type ToolSchema } from '@deepseek-ai/dsh-llm';
import { completeStream, emptyReply, outputBudget, taskPhase, receiptSummary, taskMode, toolSnapshot,
  userText, splitVolatileSystemHint } from './unified.js';
import { createHash, randomUUID } from 'node:crypto';
import { join } from 'node:path';
import { guardTranscript, reportTotal, shapeImages, shapeImagesCacheAligned, compactPhoneHistory,
  sanitizeTools, repairJson, coerceArgs, normalizeToolArguments, nearestToolName } from './core.js';

import type {} from '../hoshino-memory-local/index.js';
import type {} from '../hoshino-craft-loop/index.js';
import type { ReliabilityBinding } from './reliability-state.js';

export function shapeProviderRequests(binding: ReliabilityBinding) {
  const {
    ctx, rerouted, kernel, counters, usage, catalogs, settings,
    cuts, strictSchema, learned, modelKey, textOnly, noTemperature, recordUsage,
    completionAttempts, explainReceipt, supplements, notify,
  } = binding;
  ctx.on('llm/stream', (options: any, next: () => AsyncIterable<any>) => {
    if (rerouted.has(options)) return next();
    if (!options.purpose && options.sessionId && kernel.sessions?.current(String(options.sessionId))?.driver === 'B') return next();
    let changed = false;
    const patch: Record<string, unknown> = {};
    counters.requests++;
    const kind: Parameters<typeof recordUsage>[0] = options.purpose || !options.sessionId ? 'auxiliary' : 'turn';
    usage[kind]!.calls++;
    const session = String(options.sessionId ?? '');
    const originalMessages: GenerateOptions['messages'] = Array.isArray(options.messages) ? options.messages : [];
    const human = originalMessages.findLast(m => m.role === 'user' && (!m.source || m.source.kind === 'user'));
    const request = userText(originalMessages);
    const turn = human?.id ?? request;
    const profile = ctx.get?.('androidModelProfile')?.(options.provider, options.model);
    const phase = taskPhase(request);
    const budget = outputBudget(profile, phase, Boolean(options.reasoningEffort && options.reasoningEffort !== 'none'), options.maxTokens);
    if ((kind === 'turn' || options.maxTokens !== undefined) && budget !== options.maxTokens) {
      patch.maxTokens = budget;
      changed = true;
    }
    let requestTools: ToolSchema[] | undefined = options.tools;
    let requestToolHistory = options.toolHistory;
    if (kind === 'turn' && requestTools?.some(t => t.name === 'discover_tools')) {
      const previous = catalogs.get(session);
      const entry = previous?.turn === turn ? previous : { turn, mode: taskMode(request, previous?.mode), available: [], selected: new Set<string>(), order: previous?.order ?? [] };
      entry.available = requestTools;
      catalogs.delete(session);
      catalogs.set(session, entry);
      if (catalogs.size > 64) catalogs.delete(catalogs.keys().next().value!);
      const surface=ctx.get('hoshinoSurfaceOffer')?.(request,requestTools,entry.selected,entry.order)
        ?? {selected:entry.selected,previous:entry.order};
      const selected=ctx.get('hoshinoCatalog')?.offer(request,requestTools,surface.selected)??surface.selected;
      const hasRef=originalMessages.slice(-10).some(m=>m.role==='tool'&&m.content.some((b:any)=>b.type==='text'&&/^UNCHANGED_REF [0-9]{15}$/.test(b.text)));
      const additions=hasRef?new Set(['tool_result_read',...selected]):selected;
      requestTools = toolSnapshot(requestTools, entry.mode, additions, surface.previous).map(({ deferLoading: _deferred, ...tool }) => tool);
      const ordered=ctx.get('hoshinoCatalog')?.appendOnly(entry.order,new Set(requestTools.map(t=>t.name)),requestTools);
      if(ordered){
        const current=new Map(requestTools.map(t=>[t.name,t]));
        requestTools=ordered.map(n=>current.get(n)!);
      }
      entry.order = requestTools.map(tool => tool.name);
      requestToolHistory = undefined;
      patch.tools = requestTools;
      patch.toolHistory = undefined;
      changed = true;
    }
    // 1) 会话完整性
    let messages: any[] = Array.isArray(options.messages) ? options.messages : [];
    if (settings.guard.enabled && messages.length) {
      const exclude = options.sessionId ? cuts.get(String(options.sessionId)) : undefined;
      const merge = settings.guard.mergeSameRole === 'always' || (settings.guard.mergeSameRole === 'auto' && (strictSchema(options) || learned.alternate.has(modelKey(options))));
      const { messages: fixed, report } = guardTranscript(messages, exclude ?? new Set(), { mergeSameRole: merge, preserveUserTextBoundary: profile?.protocol === 'gemini-native' });
      const total = reportTotal(report);
      if (total || report.excluded) { messages = fixed; changed = true; counters.repairs += total; counters.orphanCalls += report.orphanCalls; counters.orphanResults += report.orphanResults; }
    }
    // 2) 图片：纯文本模型全转占位，否则按提示词缓存对齐的步长窗口淘汰（288：全协议/全模型生效，覆盖 OpenAI/Anthropic/Gemini/DeepSeek/Qwen/GLM 及任意中转别名）
    const isTextOnly = settings.profile.enabled && (learned.textOnly.has(modelKey(options)) || profile?.vision === false || (profile?.vision === undefined && textOnly(options)));
    if (isTextOnly || settings.images.keepRecent > 0) {
      const useCacheAligned = settings.gptFast.enabled;
      const { messages: shaped, replaced } = useCacheAligned
        ? shapeImagesCacheAligned(messages, isTextOnly, settings.images.keepRecent)
        : shapeImages(messages, isTextOnly, settings.images.keepRecent);
      if (replaced) { messages = shaped; changed = true; counters.imagesReplaced += replaced; }
    }
    // 2b) 长手机任务历史观察折叠：按 4 步 epoch 折叠过期的屏幕元素树（保留数据读取工具结果与最近画面，维持缓存前缀稳定）
    if (kind === 'turn' && settings.gptFast.enabled && settings.gptFast.foldPhoneHistory && messages.length > 8) {
      const folded = compactPhoneHistory(messages);
      if (folded.folded) {
        messages = folded.messages;
        changed = true;
        counters.phoneScreensFolded = (counters.phoneScreensFolded ?? 0) + folded.folded;
        counters.phoneCharsSaved = (counters.phoneCharsSaved ?? 0) + folded.savedChars;
      }
    }
    // 2c) 易变系统提示剥离（288：覆盖 Responses / ChatGPT / Anthropic / Gemini 原生，保持 system 前缀字节稳定；
    //     仅在当前工具集确实包含 subagent/fork_agent 时重注，且锚定在本轮 user 上下文之后，绝不破坏 role:tool 续步与缓存前缀）
    if (kind === 'turn' && (profile?.protocol === 'responses' || profile?.protocol === 'chatgpt' || profile?.protocol === 'anthropic' || profile?.protocol === 'gemini-native')) {
      let delegationHint: string | undefined;
      if (typeof options.system === 'string') {
        const { durable, hint } = splitVolatileSystemHint(options.system);
        if (hint) { patch.system = durable; delegationHint = hint; changed = true; }
      }
      // Pinned dsh loop puts the assembled instruction in a leading system message,
      // while hand-built calls can use options.system. Never rewrite a user's messages.
      messages = messages.map(message => {
        if (message.role !== 'system' || !Array.isArray(message.content)) return message;
        let updated = false;
        const content = message.content.map((block: any) => {
          if (block.type !== 'text' || typeof block.text !== 'string') return block;
          const { durable, hint } = splitVolatileSystemHint(block.text);
          if (!hint) return block;
          delegationHint = hint;
          updated = true;
          return { ...block, text: durable };
        }).filter((block: any) => block.type !== 'text' || block.text !== '');
        if (updated) changed = true;
        return updated ? { ...message, content } : message;
      }).filter(message => message.role !== 'system' || !Array.isArray(message.content) || message.content.length > 0);
      const exposesDelegate = !requestTools || requestTools.some(t => t.name === 'subagent' || t.name === 'fork_agent');
      if (delegationHint && exposesDelegate) {
        const hintMsg = createUserMessage({
          content: [{ type: 'text', text: delegationHint }],
          source: { kind: 'hoshino-visual-build', form: 'notice', summary: 'Available delegation tools' },
        });
        // Anchor right after the latest human user/context block (before any assistant/tool loop of this turn)
        // so Step 1..N share the exact same prefix and messages.at(-1) stays role:tool on continuation steps.
        let insertAt = messages.length;
        let lastHuman = -1;
        for (let idx = messages.length - 1; idx >= 0; idx--) {
          if (messages[idx]?.role === 'user' && (!messages[idx]?.source || messages[idx]?.source?.kind === 'user')) {
            lastHuman = idx;
            break;
          }
        }
        if (lastHuman >= 0) {
          insertAt = lastHuman + 1;
          while (insertAt < messages.length && messages[insertAt]?.role === 'user') insertAt++;
        }
        messages = [...messages.slice(0, insertAt), hintMsg, ...messages.slice(insertAt)];
        changed = true;
      }
    }
    // 3) 参数剥离
    if (options.temperature !== undefined && noTemperature(options)) { patch.temperature = undefined; changed = true; counters.tempStripped++; }
    // 4) 工具 Schema 消毒 + 名称可逆映射（含 toolHistory 与历史里的 tool-call 名）
    let reverse = new Map<string, string>(); let known: string[] = [];
    const schemaOf = new Map<string, any>();
    if (settings.schema.enabled && (requestTools?.length || requestToolHistory)) {
      const strict = { strictGemini: strictSchema(options) };
      const all = [...(requestToolHistory?.tools ?? []), ...(requestToolHistory?.updates ?? []).flatMap((u: any) => u.additions ?? []), ...(requestTools ?? [])];
      const { forward, reverse: rev, report } = sanitizeTools(all, strict);
      reverse = rev; known = [...forward.keys()];
      // 每个列表单独消毒，但名字统一用全局 forward（保证跨列表一致）
      const clean = (list: readonly any[] | undefined) => list ? list.filter((t, i, a) => t && a.findIndex(x => x?.name === t.name) === i).map((t: any) => { const s = sanitizeTools([t], strict).tools[0]!; return { ...s, name: forward.get(t.name) ?? s.name }; }) : list;
      for (const t of all) if (t?.name) schemaOf.set(t.name, t.parameters);
      if (report.renamed || report.duplicates || report.keysDropped || report.unions || report.fixedObjects || report.refs) {
        changed = true; counters.renamedTools += report.renamed;
        if (requestTools) patch.tools = clean(requestTools);
        if (requestToolHistory) patch.toolHistory = { ...requestToolHistory, tools: clean(requestToolHistory.tools), updates: (requestToolHistory.updates ?? []).map((u: any) => ({ ...u, additions: clean(u.additions) })) };
        if (report.renamed) messages = messages.map((m: any) => m.role === 'assistant' && m.content.some((b: any) => b?.type === 'tool-call' && forward.get(b.name) !== b.name)
          ? { ...m, content: m.content.map((b: any) => b?.type === 'tool-call' && forward.has(b.name) ? { ...b, name: forward.get(b.name) } : b) } : m);
      }
    } else if (requestTools?.length) { known = requestTools.map(t => t.name); for (const t of requestTools) schemaOf.set(t.name, t.parameters); }
    // Attach optional project context only on the private wire copy. Routing, tool choice and durable logs keep the user's original message.
    if (kind === 'turn') {
      const blueprint=ctx.get('hoshinoCraft')?.project(session,messages);
      if(blueprint&&blueprint!==messages){messages=blueprint;changed=true;}
      const projected=ctx.get('hoshinoMemory')?.project(session,messages);
      if(projected&&projected!==messages){messages=projected;changed=true;}
    }
    if (changed) patch.messages = messages;
    const mainRequest = kind === 'turn' ? ++binding.mainRequestSeq : 0;
    if (mainRequest) binding.lastUsage = {};
    if (mainRequest) binding.lastRequest = { at: new Date().toISOString(), provider: options.provider, model: options.model, purpose: options.purpose ?? 'turn', messages: messages.length, tools: (requestTools ?? requestToolHistory?.tools ?? []).length, family: profile?.family ?? 'generic', protocol: profile?.protocol ?? null, outputSource: profile?.outputSource ?? null, phase, maxTokens: budget, reasoningEffort: options.reasoningEffort ?? null,
      toolPrefixFingerprint: createHash('sha256').update(JSON.stringify(patch.tools ?? requestTools ?? [])).digest('hex').slice(0, 16),
      hasInspectRender: requestTools?.some(t => t.name === 'inspect_render') ?? false,
      hasDeliverFile: requestTools?.some(t => t.name === 'deliver_file') ?? false,
      approxChars: (() => { try { return JSON.stringify(messages).length; } catch { return -1; } })(), images: messages.reduce((n: number, m: any) => n + (m.content ?? []).filter((b: any) => b?.type === 'image').length, 0), textOnly: isTextOnly };

      const persona = !options.purpose && session ? ctx.get?.('hoshinoCustomAi')?.promptForSession?.(session) : '';
      if(persona) {
        const current = (patch.messages ?? options.messages) as any[];
        // 0.4.x presents assembled instructions as a system-role message. Do not mutate its frozen snapshot.
        if(current?.some(m=>m.role==='system')) {
          let applied = false;
          patch.messages = current.map(m=>{
            if(m.role!=='system'||applied)return m;
            applied=true;
            return {...m,content:Array.isArray(m.content)?[...m.content,{type:'text',text:persona}]:String(m.content??'')+'\n\n'+persona};
          });
        } else patch.system=[patch.system??options.system,persona].filter(Boolean).join('\n\n');
        changed=true;
      }
    let source: AsyncIterable<any>;
    if (!changed) source = next();
    else {
      let mutated = false;
      if (!Object.isFrozen(options)) { try { for (const [k, v] of Object.entries(patch)) options[k] = v; mutated = true; } catch { mutated = false; } }
      if (mutated) source = next();
      else { const copy = { ...options, ...patch }; rerouted.add(copy); source = ctx.llm.stream(copy); }
    }
    const repaired = (async function* () {
      let latestUsage: TokenUsage | undefined;
      for await (const chunk of source) {
        if (chunk?.type === 'usage') latestUsage = chunk.usage;
        if (chunk?.type === 'finish') {
          recordUsage(kind, latestUsage);
          if (mainRequest && mainRequest === binding.mainRequestSeq) {
            const cached = latestUsage?.cacheReadTokens, direct = latestUsage?.inputTokens, inserted = latestUsage?.cacheWriteTokens;
            const total = (direct ?? 0) + (cached ?? 0) + (inserted ?? 0);
            binding.lastUsage = { cachedTokens: cached ?? null, inputTokens: total || null,
              cacheHitRatio: cached === undefined || !total ? null : Math.min(1, cached / total) };
          }
        }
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
          // 统一参数规范化（对所有工具生效，不受「修复」开关影响）：可选参数的 ""、null、[] 视为未提供。
          const normalized = normalizeToolArguments(String(block.arguments ?? ''), schemaOf.get(block.name));
          if (normalized !== undefined) { block = { ...block, arguments: normalized }; touched = true; counters.argsNormalized = (counters.argsNormalized ?? 0) + 1; }
          if (touched) { yield { ...chunk, block }; continue; }
        }
        yield chunk;
      }
    })();
    return completeStream(repaired, options.signal, async reason => {
      if (kind !== 'turn' || options.signal?.aborted) return;
      const summary = receiptSummary(originalMessages);
      if (!summary) {
        // An explicitly enabled legacy chat retry is still handled by turn-policy.
        if (ctx.get?.('hoshinoContext')?.settings.turnPolicy.empty) return;
        return emptyReply(originalMessages, reason);
      }
      if (settings.completion.repairWithModel && completionAttempts.get(session) !== turn) {
        completionAttempts.set(session, turn);
        if (completionAttempts.size > 64) completionAttempts.delete(completionAttempts.keys().next().value!);
        const recovered = await explainReceipt({ provider: options.provider, model: options.model, summary }, options.signal);
        if (recovered) return recovered;
      }
      if (options.signal?.aborted) return;
      const ticket = randomUUID();
      supplements.set(ticket, { session, provider: options.provider, model: options.model, summary });
      if (supplements.size > 64) supplements.delete(supplements.keys().next().value!);
      notify(session, summary, 'completion', ticket);
      return summary;
    });
  }, { prepend: true } as any);
}
