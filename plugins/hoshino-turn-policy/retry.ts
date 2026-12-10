// m3.4 RT16 重试节奏与人话倒计时（纯函数，便于单测）。
/** 第 n 次重试（0 起）的等待：1s·2^n，±20% 抖动，封顶 20s。 */
export function backoffMs(attempt: number, random: () => number = Math.random): number {
  const base = Math.min(20_000, 1000 * 2 ** Math.max(0, attempt));
  return Math.min(20_000, Math.round(base * (0.8 + 0.4 * random())));
}
/** Undefined means the provider's mandatory wait will not fit the local retry budget. */
export function retryDelay(attempt: number, remainingMs: number, providerDelay?: number, random?: () => number): number | undefined {
  const budget = Math.min(20_000, remainingMs);
  if (!Number.isFinite(budget) || budget < 1) return;
  if (typeof providerDelay === 'number' && Number.isFinite(providerDelay) && providerDelay > 0) {
    const required = Math.ceil(providerDelay);
    return required <= budget ? required : undefined;
  }
  return Math.min(backoffMs(attempt, random), budget);
}
const WHY: Record<string, string> = {
  rate_limited: '服务商现在访问太挤（限流）',
  server: '模型服务暂时繁忙',
  network: '网络连接中断了',
};
/** 「接口暂时繁忙，3 秒后自动重试（2/3）」 */
export function retryNotice(kind: string, waitMs: number, attempt: number, max: number): string {
  const secs = Math.max(1, Math.round(waitMs / 1000));
  return `${WHY[kind] ?? '接口暂时繁忙'}，${secs} 秒后自动重试（${attempt}/${max}）`;
}
