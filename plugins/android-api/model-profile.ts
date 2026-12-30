import type { Provider } from '../../node-host/src/platform.js';

export type ModelFamily = 'openai' | 'anthropic' | 'gemini' | 'deepseek' | 'glm' | 'qwen' | 'local' | 'generic';

const localProviders = new Set(['localhost', '127.0.0.1', '[::1]']);
export function localModelEndpoint(base: string): boolean {
  try {
    const h = new URL(base).hostname;
    if (localProviders.has(h)) return true;
    if (/^(?:10\.|192\.168\.|172\.(?:1[6-9]|2\d|3[01])\.)\d/.test(h) && /^\d+(?:\.\d+){3}$/.test(h)) return true;
    return /^\[(?:fc|fd)[0-9a-f]{2}:/i.test(h);
  } catch { return false; }
}

export interface ModelProfile {
  family: ModelFamily;
  protocol: 'chatgpt' | 'responses' | 'chat' | 'anthropic' | 'gemini-native';
  vision?: boolean;
  localEndpoint?: boolean;
  maxOutput?: number;
  contextWindow?: number;
  outputSource?: "configured" | "family-default";
}

export function modelFamily(provider: string, model: string): ModelFamily {
  const id = model.split('/').at(-1)!.toLowerCase();
  if (/^(gpt-|o[1-9](?:-|$))/.test(id)) return 'openai';
  if (id.startsWith('claude')) return 'anthropic';
  if (id.startsWith('gemini')) return 'gemini';
  if (id.startsWith('deepseek')) return 'deepseek';
  if (id.startsWith('glm')) return 'glm';
  if (/^(qwen|qwq)/.test(id)) return 'qwen';
  if (/ollama|localhost|127\.0\.0\.1/i.test(provider)) return 'local';
  return 'generic';
}

/** Provisional request limits, not claims about an undocumented gateway or model. */
export function defaultOutput(provider: string, model: string): number {
  if (localModelEndpoint(provider) || /ollama/i.test(provider)) return 8192;
  const family = modelFamily(provider, model);
  const id = model.split('/').at(-1)!.toLowerCase();
  if ((family === 'openai' && /^(gpt-[56]|o[1-9])(?:[-.]|$)/.test(id)) ||
      (family === 'gemini' && /^gemini-(?:2\.5|3)(?:[-.]|$)/.test(id)) ||
      (family === 'anthropic' && /(?:^|-)4(?:[-.]|$)/.test(id))) return 32768;
  return 16384;
}

export function defaultVision(model: string, protocol?: ModelProfile['protocol']): boolean {
  const id = model.split('/').at(-1)!.toLowerCase();
  // Protocol-first vision default: native Gemini models and non-text-only Anthropic routes support images
  // even when served under arbitrary custom relay aliases.
  if (protocol === 'gemini-native') return true;
  if (protocol === 'anthropic' && !/^(?:deepseek-|glm-(?!.*v)|qwen(?!.*(?:vl|omni|vision))|qwq)/.test(id)) return true;
  return /^gpt-[56](?:[-.]|$)/.test(id) || /^claude-(?:3|(?:sonnet|opus|haiku)-4|4)(?:[-.]|$)/.test(id) ||
    /^gemini-(?:2\.5|3)(?:[-.]|$)/.test(id) || /^qwen(?:2(?:\.5)?|3)[-_.]?vl(?:[-.:]|$)/.test(id);
}

export function defaultReasoning(provider: Provider, model: string): boolean {
  const id = model.split('/').at(-1)!.toLowerCase();
  return provider.type === 'anthropic' || /^(gpt-[56]|o[1-9])(?:[-.]|$)/.test(id) ||
    /^claude-(?:3-7|(?:sonnet|opus|haiku)-4|4)(?:[-.]|$)/.test(id) ||
    /^gemini-(?:2\.5|3)(?:[-.]|$)/.test(id) ||
    /^deepseek-(?:r1|reasoner|v3[.-][2-9])(?:[-.:]|$)/.test(id) ||
    /^glm-(?:4[.-][5-9]|[5-9])(?:[-.:]|$)/.test(id) || /^(?:qwen3|qwq)(?:[-.:]|$)/.test(id);
}

export function modelProfile(provider: Provider, id: string, protocol: ModelProfile['protocol']): ModelProfile {
  const model = provider.metadata?.models?.find(entry => entry.id === id);
  const declared = model?.maxOutput;
  const validOutput = typeof declared === "number" && Number.isSafeInteger(declared) && declared > 0;
  const window = model?.contextLength;
  // dsh needs a positive pressure threshold even at the lowest selectable ratio (0.3).
  const context = typeof window === 'number' && Number.isSafeInteger(window) && window >= 4 ? window : 128000;
  const inferred = defaultOutput(provider.baseURL, id);
  return {
    family: modelFamily(provider.baseURL, id),
    protocol,
    localEndpoint: localModelEndpoint(provider.baseURL),
    vision: model?.vision ?? (defaultVision(id, protocol) ? true : undefined),
    maxOutput: Math.min(validOutput ? declared : inferred, Math.floor(context / 2)),
    outputSource: validOutput ? "configured" : "family-default",
    contextWindow: context,
  };
}
