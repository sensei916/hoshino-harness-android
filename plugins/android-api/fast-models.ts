import { type ChatReasoningControl, routeCaps } from './fast-settings.js';

// Name hints ONLY for initial probe ordering / optional initial stripping — NEVER a sole gate for the fast layer!
export function isGptModel(model: unknown): boolean {
  const id = String(model ?? '').split('/').at(-1)?.toLowerCase() ?? '';
  return /^(?:gpt-|o[1-9](?:[.-]|$))/.test(id);
}

export function isGptReasoningModel(model: unknown): boolean {
  const id = String(model ?? '').split('/').at(-1)?.toLowerCase() ?? '';
  return /^(?:gpt-[5-9]|o[1-9])(?:[.-]|$)/.test(id);
}

export function modelLeaf(model: unknown): string {
  return String(model ?? '').split('/').at(-1)?.toLowerCase() ?? '';
}

export function hintDomesticControlOrder(routeKey: string | undefined, model: unknown): ChatReasoningControl[] {
  const id = modelLeaf(model);
  const key = String(routeKey ?? '').toLowerCase();
  if (/^(?:qwen|qwq)/.test(id) || /dashscope|modelscope/.test(key)) {
    return ['enable_thinking', 'thinking', 'reasoning_effort'];
  }
  if (/^(?:deepseek|glm|doubao|seed)/.test(id) || /deepseek|bigmodel|z\.ai|zhipu|volces|ark\.cn/.test(key)) {
    return ['thinking', 'reasoning_effort', 'enable_thinking'];
  }
  if (/^(?:gpt-|o[1-9]|gemini|claude)/.test(id)) {
    return ['reasoning_effort', 'thinking', 'enable_thinking'];
  }
  const cap = routeKey ? routeCaps.get(routeKey) : undefined;
  if (cap?.observedReasoningField === 'reasoning_content') {
    return ['thinking', 'enable_thinking', 'reasoning_effort'];
  }
  return ['reasoning_effort', 'enable_thinking', 'thinking'];
}

export function hintsDefaultThinkingModel(routeKey: string | undefined, model: unknown): boolean {
  const id = modelLeaf(model);
  return /^(?:deepseek-(?:r1|reasoner|v3[.-][2-9])|qwen3|qwq|glm-(?:4[.-][5-9]|[5-9]))(?:[-.:]|$)/.test(id)
    || /deepseek\.com|dashscope\.aliyuncs\.com|bigmodel\.cn|api\.z\.ai/i.test(String(routeKey ?? ''));
}
