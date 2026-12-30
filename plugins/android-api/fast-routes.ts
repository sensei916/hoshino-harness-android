import { type RouteCapability, routeCaps, modelFastStats, type ChatReasoningControl } from './fast-settings.js';

const CAP_MAX_ENTRIES = 128;

function touchCap(routeKey: string): RouteCapability {
  const existing = routeCaps.get(routeKey);
  if (existing) {
    routeCaps.delete(routeKey);
    routeCaps.set(routeKey, existing);
    return existing;
  }
  const fresh: RouteCapability = { rejectedFields: new Set(), probedNoOp: new Set() };
  routeCaps.set(routeKey, fresh);
  while (routeCaps.size > CAP_MAX_ENTRIES) {
    routeCaps.delete(routeCaps.keys().next().value!);
  }
  return fresh;
}

export function getRouteCapability(routeKey: string | undefined): RouteCapability | undefined {
  return routeKey ? routeCaps.get(routeKey) : undefined;
}

export function observeRouteReasoning(routeKey: string | undefined, field: string): void {
  if (!routeKey || !field) return;
  const cap = touchCap(routeKey);
  if (!cap.observedReasoning) {
    cap.observedReasoning = true;
    modelFastStats.observedReasoningRoutes++;
  }
  cap.observedReasoningField ??= field;
}

export function markRouteFieldRejected(routeKey: string | undefined, field: string): void {
  if (!routeKey || !field) return;
  touchCap(routeKey).rejectedFields.add(field);
}

export function isRouteFieldRejected(routeKey: string | undefined, field: string): boolean {
  return Boolean(routeKey && routeCaps.get(routeKey)?.rejectedFields.has(field));
}

export function markRouteFeatureDisabled(
  routeKey: string | undefined,
  feature: 'noChain' | 'noCacheKey' | 'noAnthropicCache' | 'noImageDetail' | 'noMediaResolution' | 'noSamplingParams' | 'noReasoningDowngrade',
): void {
  if (!routeKey) return;
  touchCap(routeKey)[feature] = true;
}

export function isRouteFeatureDisabled(
  routeKey: string | undefined,
  feature: 'noChain' | 'noCacheKey' | 'noAnthropicCache' | 'noImageDetail' | 'noMediaResolution' | 'noSamplingParams' | 'noReasoningDowngrade',
): boolean {
  return Boolean(routeKey && routeCaps.get(routeKey)?.[feature]);
}

/**
 * Record whether an optimistic chat reasoning-control probe actually reduced/suppressed thinking.
 * If HTTP 200 returned with little/no reasoning output (<= 280 chars and <= 96 reasoning tokens),
 * lock the control in for future mechanical steps. If heavy reasoning persisted (> 400 chars or > 150 tokens),
 * mark this control as a silent no-op so the next mechanical step tries the next candidate.
 */
export function recordChatProbeOutcome(
  routeKey: string | undefined,
  control: ChatReasoningControl | undefined,
  reasoningChars: number,
  reasoningTokens: number,
): void {
  if (!routeKey || !control) return;
  const cap = touchCap(routeKey);
  if (cap.confirmedControl === control) return;
  if (reasoningChars > 400 || reasoningTokens > 150) {
    cap.probedNoOp.add(control);
    const all: ChatReasoningControl[] = ['reasoning_effort', 'enable_thinking', 'thinking'];
    if (all.every(c => cap.rejectedFields.has(c) || cap.probedNoOp.has(c))) {
      cap.confirmedControl = 'none';
    }
  } else {
    cap.confirmedControl = control;
    modelFastStats.chatReasoningConfirmed++;
  }
}

export function learnedCapabilityCounts(): {
  routes: number;
  observedReasoning: number;
  confirmedControls: Record<string, number>;
  disabledFeatures: Record<string, number>;
} {
  const confirmedControls: Record<string, number> = {};
  const disabledFeatures: Record<string, number> = {};
  let observedReasoning = 0;
  for (const cap of routeCaps.values()) {
    if (cap.observedReasoning) observedReasoning++;
    if (cap.confirmedControl) confirmedControls[cap.confirmedControl] = (confirmedControls[cap.confirmedControl] ?? 0) + 1;
    for (const flag of ['noChain', 'noCacheKey', 'noAnthropicCache', 'noImageDetail', 'noMediaResolution', 'noSamplingParams', 'noReasoningDowngrade'] as const) {
      if (cap[flag]) disabledFeatures[flag] = (disabledFeatures[flag] ?? 0) + 1;
    }
  }
  return { routes: routeCaps.size, observedReasoning, confirmedControls, disabledFeatures };
}
