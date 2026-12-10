/** Local-only decision logic. No route discovery, extra models, or remote health probes. */
export type ModelRoute = { providerId: string; modelId: string };
export type ModelPhase = 'chat' | 'action' | 'artifact';
type Failure = { code?: string; status?: number; message?: string };
export function modelPhase(text: string, mode: string): ModelPhase {
  if (mode === 'chat') return 'chat';
  if (mode === 'plan' || mode === 'review' || /完整(代码|文件)|重构|项目|精细|前端|视频|\b(svg|html|refactor|repository|implement|build|architecture|video)\b/i.test(text)) return 'artifact';
  if (mode === 'research' || /操作|执行|搜索|读取|修复|打开|构建|测试|\b(browse|run|search|open|fix|test|summari[sz]e|format)\b/i.test(text)) return 'action';
  return 'chat';
}
export function routeFrom(value: unknown): ModelRoute | undefined {
  if (!value || typeof value !== 'object') return;
  const { providerId, modelId } = value as Record<string, unknown>;
  if (typeof providerId !== 'string' || typeof modelId !== 'string' ||
      !providerId.trim() || providerId.length > 200 || !modelId.trim() || modelId.length > 250 ||
      /[\u0000-\u001f]/.test(providerId + modelId)) return;
  return { providerId, modelId };
}
type TurnBlock = { readonly type?: string };

/** Native admission approved this input for the user's selected route, not its phase/backup routes. */
export function hasNonTextInput(content: readonly TurnBlock[]): boolean {
  return content.some(block => block.type !== 'text');
}

/** Check the derived live history, not discarded log blocks; compaction may remove a media-bearing message. */
export function hasRetainedAttachment(history: readonly { readonly content: readonly TurnBlock[] }[]): boolean {
  return history.some(message => message.content.some(block => block.type === 'image' || block.type === 'file'));
}

/** A text-only alternate would also reject a new image steer at DSH admission, before the claimed hook. */
export function keepsVisionAdmission(selected: boolean | undefined, alternate: boolean | undefined): boolean {
  return selected !== true || alternate === true;
}

const key = ({providerId, modelId}: ModelRoute) => JSON.stringify([providerId, modelId]);

export function transientModelFailure(failure: Failure): boolean {
  const code = String(failure.code ?? '').toUpperCase();
  const status = failure.status ?? Number(/^\s*([1-5]\d\d)\b/.exec(failure.message ?? '')?.[1]);
  if (['QUOTA','ACCOUNT_QUOTA','AUTH','INVALID_CREDENTIAL','CONTEXT_WINDOW_EXCEEDED','EMPTY_RESPONSE','INVALID_REQUEST','ABORTED'].includes(code)) return false;
  if (status === 429) return !/insufficient_quota|quota|balance|billing|credit|usage_limit|余额|欠费|额度/i.test(failure.message ?? '');
  if (Number.isFinite(status)) return status === 408 || (status >= 500 && status <= 599);
  return ['RATE_LIMIT','SERVER','TIMEOUT','TRANSPORT'].includes(code) || /fetch failed|network|econnreset|socket|abrupt.*clos|terminated|timed out/i.test(failure.message ?? '');
}

/** Stable across the whole turn, except for a limited, explicitly configured fallback chain. */
export class TurnRoutes {
  private tried = new Set<string>();
  private chain: ModelRoute[];
  constructor(public turn: number, readonly phase: ModelPhase, public current: ModelRoute, configured: unknown) {
    const keys = new Set([key(current)]);
    this.chain = [];
    if (Array.isArray(configured)) for (const item of configured.slice(0, 32)) {
      const route = routeFrom(item);
      if (!route || keys.has(key(route))) continue;
      keys.add(key(route));
      this.chain.push(route);
      if (this.chain.length === 3) break;
    }
    this.tried.add(key(current));
  }
  failover(failure: Failure, allowed: (route: ModelRoute) => boolean): ModelRoute | undefined {
    if (!transientModelFailure(failure)) return;
    const next = this.chain.find(r => !this.tried.has(key(r)) && allowed(r));
    if (!next) return;
    this.tried.add(key(next));
    this.current = next;
    return next;
  }
}
