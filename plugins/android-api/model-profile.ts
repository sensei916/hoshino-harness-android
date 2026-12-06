import type { Provider } from '../../node-host/src/platform.js';

export type ModelFamily = 'openai' | 'anthropic' | 'gemini' | 'deepseek' | 'glm' | 'qwen' | 'local' | 'generic';

export interface ModelProfile {
  family: ModelFamily;
  protocol: 'chatgpt' | 'responses' | 'chat' | 'anthropic';
  vision?: boolean;
  maxOutput?: number;
  contextWindow?: number;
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

export function modelProfile(provider: Provider, id: string, protocol: ModelProfile['protocol']): ModelProfile {
  const model = provider.metadata?.models?.find(entry => entry.id === id);
  return {
    family: modelFamily(provider.baseURL, id),
    protocol,
    vision: model?.vision,
    maxOutput: model?.maxOutput,
    contextWindow: model?.contextLength,
  };
}
