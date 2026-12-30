// ============================================================================
// Rejection classifiers (400/422 learning downgrade, never stealing auth/quota/context)
// ============================================================================

const NEVER_STEAL_RE = /\breasoning_content\b|context.?length|too many tokens|prompt is too long|quota|insufficient_quota|rate_limit|credit|balance|unauthorized|invalid.?api.?key/i;

export function isChainRejection(status: number, text: string): boolean {
  if (status === 404) return true;
  if (status !== 400 && status !== 422 && status !== 500 && status !== 501) return false;
  if (/web_search|reasoning\.encrypted_content|prompt_cache_key/i.test(text) || NEVER_STEAL_RE.test(text)) return false;
  return /previous_response_id|response.*not found|not_found|stateless|store|unsupported|unknown.*param|unrecognized|not allowed|invalid_request|不支持|找不到/i.test(text) || !text.trim();
}

export function isStoreRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  return /"store"|\bstore\b|stateless/i.test(text);
}

export function isCacheKeyRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  if (/\b(?:reasoning_effort|enable_thinking|thinking|reasoning|chat_template_kwargs|detail|temperature|top_p)\b/i.test(text) && !/prompt_cache_key/i.test(text)) {
    return false;
  }
  return /prompt_cache_key|unrecognized|unknown.*(?:param|field|arg)|additional properties|extra_forbidden|extra inputs are not permitted/i.test(text);
}

export function isAnthropicCacheRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  if (/\b(?:thinking|budget_tokens|output_config|effort)\b/i.test(text) && !/cache_control|ephemeral/i.test(text)) {
    return false;
  }
  return /cache_control|ephemeral|prompt.?caching|extra_forbidden|additional properties|unrecognized|unknown.*(?:param|field)|not permitted/i.test(text);
}

export function isReasoningRejection(status: number, text: string, modifiedFields: readonly string[]): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  if (/web_search|prompt_cache_key|cache_control|reasoning\.encrypted_content|max_(?:output_|completion_)?tokens/i.test(text)) return false;
  const mentionsField = modifiedFields.some(f => new RegExp(`\\b${f.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`, 'i').test(text));
  if (mentionsField) return true;
  return /reasoning|thinking|effort|budget_tokens|output_config|enable_thinking|extra_forbidden|additional properties|unrecognized|unknown.*(?:param|field|arg)|unsupported.*(?:param|value|field)|not supported|not permitted|invalid.*(?:effort|thinking|reasoning)/i.test(text);
}

export function isExplicitReasoningFieldRejection(status: number, text: string, field: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return new RegExp(`\\b${field.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`, 'i').test(text)
    && /unsupported|not supported|unknown|unrecognized|invalid|extra_forbidden|not permitted|additional properties|不支持|未知/i.test(text);
}

export function isImageDetailRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return /\bdetail\b|image_url|input_image/i.test(text)
    && /unsupported|not supported|unknown|unrecognized|invalid|extra_forbidden|not permitted|additional properties/i.test(text);
}

export function isSamplingParamRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return /\b(?:temperature|top_p|logprobs|top_logprobs)\b/i.test(text)
    && /unsupported|not supported|only the default|does not support|invalid|not allowed|不支持/i.test(text);
}

export function isGeminiThinkingRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return /thinkingConfig|thinking_config|thinkingBudget|thinking_budget|thinkingLevel|thinking_level|budget|INVALID_ARGUMENT|unknown name/i.test(text);
}

export function isGeminiMediaResolutionRejection(status: number, text: string): boolean {
  if (status !== 400 && status !== 422) return false;
  if (NEVER_STEAL_RE.test(text)) return false;
  return /mediaResolution|media_resolution|MEDIA_RESOLUTION/i.test(text);
}
