/**
 * m2.32 推理等级（滑块 + Ultra）的纯逻辑：档位、各模型的线上取值、子代理保底等级、提示词策略、并发池。
 * 不依赖 dsh，node 测试直接 import（test/m232-reasoning.test.mjs）。
 *
 * 档位（App 与内核共用同一组 key）：off < low < medium < high < xhigh < max < ultra。
 * - 原生支持推理参数的模型：发该模型声明里「不高于所选档」的最高一档（Claude Code 同款回退规则）；Max/Ultra 发该模型最高档。
 * - 不支持推理参数的模型：不发任何推理参数，改由系统提示词里的「深度思考」策略（DEEP_THINK）分档生效。
 * - Ultra = Max 推理 + 主代理用 subagent_batch 并行派子代理；子代理推理等级保底「高」（可设为 Max）。
 */
export const LEVELS = ['off', 'low', 'medium', 'high', 'xhigh', 'max', 'ultra'] as const;
export type Level = typeof LEVELS[number];
/** dsh / pi-ai 认识的推理档（没有 ultra：ultra 在线上就是该模型的最高档）。 */
export const WIRE_ORDER = ['minimal', 'low', 'medium', 'high', 'xhigh', 'max'] as const;
export const LABELS: Record<Level, string> = { off: '关', low: '低', medium: '中', high: '高', xhigh: '超高', max: 'Max', ultra: 'Ultra' };

export function parseLevel(v: unknown): Level | undefined {
  const s = String(v ?? '').trim().toLowerCase();
  const alias: Record<string, Level> = { none: 'off', '关': 'off', '低': 'low', '中': 'medium', '高': 'high', '超高': 'xhigh', 'x-high': 'xhigh', maximum: 'max' };
  if ((LEVELS as readonly string[]).includes(s)) return s as Level;
  return alias[s] ?? alias[String(v ?? '').trim()];
}
export const rank = (l: string) => { const i = (LEVELS as readonly string[]).indexOf(l); return i < 0 ? (l === 'minimal' ? 0.5 : -1) : i; };

/**
 * 原生推理模型上真正发出去的档位（dsh effort id）。
 * @param level 用户/AI 选的档
 * @param efforts 该模型声明的 effort id（dsh resolveModelInfo().reasoning.efforts，或 App 存的 reasoningLevels）；空 = 未声明
 * @returns undefined = 不发推理参数（off 或模型不支持）
 */
export function wireEffort(level: Level, efforts: readonly string[] | undefined): string | undefined {
  if (level === 'off') return undefined;
  const want = level === 'ultra' ? 'max' : level;
  const offered = (efforts ?? []).map(e => e.toLowerCase()).filter(e => e !== 'off' && e !== 'none');
  if (!offered.length) return want;
  const sorted = [...offered].sort((a, b) => rank(a) - rank(b));
  const atOrBelow = sorted.filter(e => rank(e) <= rank(want));
  return atOrBelow.length ? atOrBelow[atOrBelow.length - 1] : sorted[0];
}

/** 子代理保底：floor=high → 取 ≥high 的最低档（没有就取最高档）；floor=max → 取最高档。不支持原生推理 → undefined（走提示词）。 */
export function childEffort(floor: 'high' | 'max', efforts: readonly string[] | undefined, parentEffort: string | undefined): string | undefined {
  if (parentEffort === undefined) return undefined;
  const offered = (efforts ?? []).map(e => e.toLowerCase()).filter(e => e !== 'off' && e !== 'none').sort((a, b) => rank(a) - rank(b));
  if (!offered.length) return floor === 'max' ? 'max' : 'high';
  const top = offered[offered.length - 1]!;
  if (floor === 'max') return top;
  return offered.find(e => rank(e) >= rank('high')) ?? top;
}

/** 不支持推理参数的模型：按档注入的「深度思考」提示词（off/low 不加）。 */
export function deepThinkPrompt(level: Level): string {
  if (rank(level) <= rank('low')) return '';
  const base = 'Reasoning level ' + LABELS[level] + ' (this model has no native reasoning parameter, so think in your reply process instead):';
  const steps: string[] = ['restate the actual goal and constraints before acting', 'make a short plan'];
  if (rank(level) >= rank('high')) steps.push('consider edge cases and at least one alternative approach', 'check every tool result before relying on it');
  if (rank(level) >= rank('xhigh')) steps.push('verify the final answer against the goal (re-run or re-read when cheap)', 'do not stop at the first plausible answer');
  if (rank(level) >= rank('max')) steps.push('spend as many steps as the task really needs; correctness over speed');
  return base + ' ' + steps.map((s, i) => `${i + 1}) ${s}`).join('; ') + '. Keep this reasoning brief in the visible answer.';
}

/** Ultra 主代理的编排策略（每轮作为上下文注入）。 */
export function ultraPrompt(concurrency: number, floor: 'high' | 'max'): string {
  return `Reasoning level Ultra: maximum reasoning plus parallel subagents. For any substantive task with two or more separable parts ` +
    `(research across sources, analysis of several files or apps, independent sub-problems, an independent verification pass), ` +
    `first decompose it, then call subagent_batch ONCE with 2-${concurrency} self-contained tasks (each prompt carries all context it needs; children do not see this conversation), ` +
    `then check their results against each other and synthesize one answer yourself. At most ${concurrency} run at a time; children reason at ${floor === 'max' ? 'Max' : 'High or above'}. ` +
    `Do not fan out greetings, single-step questions, or work that needs this conversation's state; do it directly. Phone-operating tasks share one agent display: give them to at most one child.`;
}

export interface PoolTask<T> { index: number; run: (signal: AbortSignal) => Promise<T> }
/**
 * 有上限的并发池：同时最多 limit 个；外部 signal 取消时中止所有在跑的并把未开始的标为取消。
 * 单个任务超时 timeoutMs 后中止该任务（结果按 rejected 记）。返回与输入同序的 settled 结果。
 */
export async function runPool<T>(tasks: PoolTask<T>[], limit: number, timeoutMs: number, signal: AbortSignal,
  hooks: { onStart?: (i: number) => void } = {}): Promise<Array<{ status: 'fulfilled'; value: T } | { status: 'rejected'; reason: string }>> {
  const out: Array<{ status: 'fulfilled'; value: T } | { status: 'rejected'; reason: string }> = new Array(tasks.length);
  let next = 0;
  const worker = async () => {
    while (true) {
      const i = next++;
      if (i >= tasks.length) return;
      if (signal.aborted) { out[i] = { status: 'rejected', reason: 'cancelled' }; continue; }
      const own = new AbortController();
      const stop = () => own.abort(signal.reason ?? 'cancelled');
      signal.addEventListener('abort', stop, { once: true });
      let timer: NodeJS.Timeout | undefined;
      const timeout = new Promise<never>((_, reject) => { timer = setTimeout(() => { own.abort('timeout'); reject(new Error('timeout')); }, timeoutMs); timer.unref?.(); });
      const cancelled = new Promise<never>((_, reject) => own.signal.addEventListener('abort', () => reject(new Error(String(own.signal.reason ?? 'cancelled'))), { once: true }));
      timeout.catch(() => {}); cancelled.catch(() => {});
      hooks.onStart?.(i);
      try { out[i] = { status: 'fulfilled', value: await Promise.race([tasks[i]!.run(own.signal), timeout, cancelled]) }; }
      catch (e) { out[i] = { status: 'rejected', reason: signal.aborted ? 'cancelled' : e instanceof Error ? e.message : String(e) }; own.abort('stopped'); }
      finally { clearTimeout(timer); signal.removeEventListener('abort', stop); }
    }
  };
  await Promise.all(Array.from({ length: Math.max(1, Math.min(limit, tasks.length)) }, worker));
  return out;
}

export const clampConcurrency = (n: unknown) => { const v = Math.floor(Number(n)); return Number.isFinite(v) ? Math.min(5, Math.max(1, v)) : 3; };
export const parseFloor = (v: unknown): 'high' | 'max' => String(v ?? '').toLowerCase() === 'max' ? 'max' : 'high';

/** 子代理一步（给 App 的步骤组用）：工具调用 → 动词式摘要在 App 侧 StepRules 生成，这里只带名字和精简参数。 */
export interface ChildStep { id: string; name: string; args: string; state: 'running' | 'done' | 'failed'; startedAt: number; ms: number }
export function clipArgs(raw: unknown, max = 400): string { const s = typeof raw === 'string' ? raw : JSON.stringify(raw ?? {}); return s.length > max ? s.slice(0, max) : s; }

/** 子代理最终输出（dsh output 内容块）→ 文本。 */
export function outputText(output: unknown): string {
  if (!Array.isArray(output)) return '';
  return output.map((b: any) => b?.type === 'text' ? String(b.text ?? '') : '').join('').trim();
}
