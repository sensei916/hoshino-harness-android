// Compatibility exports for the provider adapters, UI settings and historical integrations.
export { type FastProtocol, type ChatReasoningControl, type ModelFastConfig, type GptFastConfig,
  DEFAULT_MODEL_FAST, DEFAULT_GPT_FAST, type ModelFastStats, type GptFastStats, modelFastStats,
  gptFastStats, getModelFastConfig, getGptFastConfig, setModelFastConfig, setGptFastConfig,
  type RouteCapability, resetModelFastState, resetGptFastState } from './fast-settings.js';
export { ACTIVE_PHONE_STEP_TOOLS, toolNameOf, isPhoneToolName, isPhoneToolbox, isPhoneOnlyToolbox,
  isCleanPhoneToolResult, hasRichPhoneTree } from './fast-phone-signals.js';
export { getRouteCapability, observeRouteReasoning, markRouteFieldRejected, isRouteFieldRejected,
  markRouteFeatureDisabled, isRouteFeatureDisabled, recordChatProbeOutcome, learnedCapabilityCounts } from './fast-routes.js';
export { isGptModel, isGptReasoningModel } from './fast-models.js';
export { isCleanPhoneContinuation } from './fast-continuation.js';
export { type ReasoningMutation, restoreReasoningSnapshot, stripLearnedRejectedFields,
  nextChatProbeCandidate, adaptModelReasoning, adaptGptReasoning } from './fast-reasoning.js';
export { stripAnthropicCacheControl, applyAnthropicCacheBreakpoints, alignGeminiImplicitCachePrefix } from './fast-cache.js';
export { type GeminiThinkingMutation, adaptGeminiThinking, gradeGeminiMediaResolution,
  type ImageDetailMutation, gradeImageDetailWithUndo, gradeImageDetail } from './fast-vision.js';
export { responsesChainHeaderHash, isChainDisabled, disableChainForRoute, isChatCacheKeyDisabled,
  disableChatCacheKeyForRoute, clearChainScope, prepareResponsesChain, recordResponsesChainResult,
  applyChatCacheKey } from './fast-chain.js';
export { isChainRejection, isStoreRejection, isCacheKeyRejection, isAnthropicCacheRejection,
  isReasoningRejection, isExplicitReasoningFieldRejection, isImageDetailRejection,
  isSamplingParamRejection, isGeminiThinkingRejection, isGeminiMediaResolutionRejection } from './fast-rejections.js';
