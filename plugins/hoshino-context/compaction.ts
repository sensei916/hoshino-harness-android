// CX2 automatic compaction: the original dsh `BasicCompactionEngine` (trigger, retention, tool-pair-safe ranges,
// overflow recovery, durable bracket transaction) with budget guards and a custom summary hook:
//  - every human message in the folded span is appended verbatim ("user words are never trimmed, restored after");
//  - `strategy: rules` (or any model-summary failure) writes a deterministic, model-free checkpoint instead;
//  - the summary model follows Hoshino routing.json `compact` when set.
// dsh itself is not forked or patched; this file only subclasses its exported engine.
import { BasicCompactionEngine, type ResolvedConfig } from '@deepseek-ai/dsh-compaction-basic';
import type { LlmCallConfig } from '@deepseek-ai/dsh-llm';
import type {} from '../hoshino-unified/index.js';
import type { Context } from '../../node-host/src/platform.js';
import { extractPins, renderPins, ruleSummary, type Msg } from './core.js';
import { settings } from './state.js';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

type SummaryInput = { messages: readonly Msg[]; tools?: unknown[] };
type SummaryResult = { summary: Array<{ type: 'text'; text: string }>; provider: string; model: string; rawOutput?: unknown; [k: string]: unknown };

const size = (messages: readonly Msg[]) => messages.reduce((n, m) => n + m.content.reduce((k, b) => k + String(b.text ?? '').length + String(b.arguments ?? '').length, 0), 0);

export default class HoshinoCompactionEngine extends BasicCompactionEngine {
  declare config: ResolvedConfig;
  private readonly defaults: ResolvedConfig;

  constructor(ctx: any, config: Record<string, unknown> = {}) {
    // The user-tunable trigger lives in <selfHome>/config/context.json (read synchronously: the engine validates at construction).
    let ratio: unknown;
    try { const b = ctx.get('androidBridge')?.bootstrap; if (b) ratio = JSON.parse(readFileSync(join(b.selfHome ?? join(b.home, 'hoshino'), 'config', 'context.json'), 'utf8'))?.compaction?.thresholdRatio; } catch { /* defaults */ }
    // Both listeners prepend. Register first so dsh's switch check receives the
    // corrected result AFTER mode/profile overrides have returned from next().
    ctx.on('agent/request', async (_: unknown, next: () => Promise<LlmCallConfig>) =>
      this.budgetRequest(await next()), { prepend: true });
    super(ctx, typeof ratio === 'number' && ratio >= 0.3 && ratio <= 0.95 ? { ...config, thresholdRatio: ratio } : config);
    this.defaults = this.config;
  }

  private budgetRequest(call: LlmCallConfig): LlmCallConfig {
    const { provider, model, maxTokens } = call;
    const profile = (this.ctx as Context).get('androidModelProfile')?.(provider, model);
    if (!profile?.contextWindow || !profile.maxOutput) return call;

    // Small windows cannot afford the normal 4096 headroom. Leave at least
    // 1/4 of the window for pressure, above the app's 16% retention ratio.
    const matches = (p: { provider: string; model: string }) => p.provider === provider && p.model === model;
    const base = this.defaults.modelPolicies.find(matches);
    const headroomTokens = Math.min(base?.headroomTokens ?? this.defaults.headroomTokens, Math.floor(profile.contextWindow / 4));
    const current = this.config.modelPolicies.find(matches);
    if ((current?.headroomTokens ?? this.config.headroomTokens) !== headroomTokens) {
      const policies = this.config.modelPolicies.filter(p => !matches(p));
      policies.push(Object.freeze({ ...base, provider, model, headroomTokens }));
      this.config = Object.freeze({ ...this.config, modelPolicies: Object.freeze(policies) });
    }

    // Preserve the adapter-default marker when no explicit override was supplied.
    if (maxTokens === undefined || (Number.isSafeInteger(maxTokens) && maxTokens > 0 && maxTokens <= profile.maxOutput)) return call;
    const { maxTokens: _invalid, ...rest } = call;
    return rest;
  }

  override async compactIfNeeded(...args: Parameters<BasicCompactionEngine['compactIfNeeded']>) {
    const [agent, trigger] = args;
    if (trigger === 'pressure') {
      const previous = agent.session.requestHeader()?.config;
      // A restored header is immutable and can still carry the old impossible
      // reservation. Price the next corrected request instead. Never defer a
      // provider-confirmed overflow or the proposed model-switch check.
      if (previous && this.budgetRequest(previous) !== previous) return null;
    }
    return super.compactIfNeeded(...args);
  }

  /** Model-free summaries written since start (for status/diagnostics). */
  ruleSummaries = 0;
  modelSummaries = 0;

  // @ts-ignore dsh declares summarize on the base class; signature kept identical.
  override async summarize(input: SummaryInput, agent: any, signal?: AbortSignal): Promise<SummaryResult> {
    // M3.5: one PreCompaction event on the unified hook bus before any span is folded.
    const kernel = (this.ctx as Context).get('hoshinoUnified' as any) as Context['hoshinoUnified'] | undefined;
    const hookFailures = !kernel ? [] : await kernel.hooks.emit('PreCompaction', { sessionId: String(agent?.id ?? ''), messages: input.messages.length });
    if (hookFailures.length) (this.ctx as Context).logger.warn('PreCompaction hook failed: %s', hookFailures.join('; ').slice(0, 300));
    const pins = extractPins(input.messages);
    const routed = agent?.session?.requestHeader?.()?.config;
    if (settings.compaction.strategy !== 'rules') {
      try {
        const route = (this.ctx as Context).get('mobileM2')?.config.get('routing.json')?.compact;
        // Keep the summary route local: another session may update model policies while we await the stream.
        const engine = route?.providerId && route?.modelId ? Object.create(this, {
          config: { value: { ...this.config, summarizationProvider: String(route.providerId), summarizationModel: String(route.modelId) } },
        }) : this;
        const result = await (super.summarize as any).call(engine, input, agent, signal) as SummaryResult;
        const pinned = renderPins(pins);
        const out = pinned ? { ...result, summary: [...result.summary, { type: 'text' as const, text: '\n\n' + pinned }] } : result;
        // The engine rejects a checkpoint that does not shrink its span; prefer the compact rule text over a wasted model call.
        if (out.summary.reduce((n, b) => n + b.text.length, 0) < size(input.messages) * 0.8) { this.modelSummaries++; return out; }
        (this.ctx as Context).logger.info('model summary was not smaller than its span; using the model-free checkpoint');
      } catch (error) {
        if (signal?.aborted) throw error;
        (this.ctx as Context).logger.warn('model summary failed (%s); using the model-free checkpoint', error instanceof Error ? error.message.slice(0, 200) : 'error');
      }
    }
    this.ruleSummaries++;
    return { summary: [{ type: 'text', text: ruleSummary(input.messages, pins) }], provider: routed?.provider || 'hoshino', model: 'hoshino-rules' };
  }
}
