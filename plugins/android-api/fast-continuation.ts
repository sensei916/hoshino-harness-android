import { type FastProtocol } from './fast-settings.js';
import { isPhoneToolbox, responsesOutputText, responsesOutputHasImage, ACTIVE_PHONE_STEP_TOOLS,
  isCleanPhoneToolResult, hasRichPhoneTree, MAX_FAST_STREAK, anthropicToolResultText,
  anthropicToolResultHasImage, isGeminiToolImageCarrier, isPiAiToolImageCarrier, isPiAiAssistantBridge,
  chatMessageText, chatContentHasImage } from './fast-phone-signals.js';

/**
 * Determine whether this request is a clean, mechanical continuation step in an active phone loop
 * across ALL 5 supported wire protocols (`chatgpt`, `responses`, `chat`, `anthropic`, `gemini-native`):
 * - Step 1 right after a user message is a planning step (false -> keep full effort/budget).
 * - Any error / stall / unchanged / blind / chooser / needs_user / sparse visual fallback is a recovery step (false).
 * - After MAX_FAST_STREAK consecutive phone tool rounds, escalate back to full effort to prevent tunnel vision.
 */
export function isCleanPhoneContinuation(kind: FastProtocol, body: any): boolean {
  if (!body || typeof body !== 'object' || !isPhoneToolbox(body.tools)) return false;

  if (kind === 'responses' || kind === 'chatgpt') {
    const input = Array.isArray(body.input) ? body.input : [];
    if (input.length < 2) return false;
    let i = input.length - 1;
    const outputs: Array<{ callId: string; text: string; hasImage: boolean }> = [];
    while (i >= 0 && (input[i]?.type === 'function_call_output' || input[i]?.type === 'custom_tool_call_output')) {
      outputs.push({
        callId: String(input[i].call_id ?? ''),
        text: responsesOutputText(input[i].output),
        hasImage: responsesOutputHasImage(input[i].output),
      });
      i--;
    }
    if (!outputs.length) return false;
    const calls = new Map<string, string>();
    let sawAssistantCall = false;
    while (i >= 0) {
      const item = input[i];
      if (item?.type === 'function_call' || item?.type === 'custom_tool_call') {
        sawAssistantCall = true;
        calls.set(String(item.call_id ?? ''), String(item.name ?? ''));
        i--;
        continue;
      }
      if (item?.type === 'reasoning' || (item?.type === 'message' && item?.role === 'assistant')) {
        i--;
        continue;
      }
      break;
    }
    if (!sawAssistantCall || calls.size === 0) return false;
    for (const name of calls.values()) {
      if (!ACTIVE_PHONE_STEP_TOOLS.has(name)) return false;
    }
    for (const out of outputs) {
      if (!calls.has(out.callId) || !isCleanPhoneToolResult(out.text)) return false;
      if (out.hasImage && !hasRichPhoneTree(out.text)) return false;
    }
    let rounds = 0;
    let inOutputBlock = false;
    for (let j = input.length - 1; j >= 0; j--) {
      const item = input[j];
      if (item?.role === 'user') break;
      const isOut = item?.type === 'function_call_output' || item?.type === 'custom_tool_call_output';
      if (isOut && !inOutputBlock) { rounds++; inOutputBlock = true; }
      else if (!isOut) inOutputBlock = false;
    }
    return rounds >= 1 && rounds < MAX_FAST_STREAK;
  }

  if (kind === 'anthropic') {
    // The 0.4 renderer can emit a separate reminder after a tool result.
    const reminder = (b:any) => b?.type === 'text' &&
      /^\s*<system-reminder>\s*(The following information describes your current session|A skill is a reusable set|Complete the requested task using the available tools\.|You (?:can|have)|The following tools|Use .{0,50}subagent)[\s\S]*<\/system-reminder>\s*$/.test(b.text);
    const messages = (Array.isArray(body.messages) ? body.messages : []).filter((m:any)=>
      !(m.role==='user'&&Array.isArray(m.content)&&m.content.length>0&&m.content.every(reminder)));
    if (messages.length < 2) return false;
    const last = messages[messages.length - 1];
    const prev = messages[messages.length - 2];
    if (last?.role !== 'user' || !Array.isArray(last.content) || prev?.role !== 'assistant' || !Array.isArray(prev.content)) return false;
    const results = last.content.filter((b: any) => b?.type === 'tool_result');
    if (!results.length || last.content.some((b: any) => b?.type !== 'tool_result' && !reminder(b))) return false;
    const calls = new Map<string, string>();
    for (const b of prev.content) {
      if (b?.type === 'tool_use') {
        const name = String(b.name ?? '');
        if (!ACTIVE_PHONE_STEP_TOOLS.has(name)) return false;
        calls.set(String(b.id ?? ''), name);
      }
    }
    if (!calls.size) return false;
    for (const r of results) {
      if (r.is_error === true) return false;
      const text = anthropicToolResultText(r.content);
      if (!calls.has(String(r.tool_use_id ?? '')) || !isCleanPhoneToolResult(text)) return false;
      if (anthropicToolResultHasImage(r.content) && !hasRichPhoneTree(text)) return false;
    }
    let rounds = 0;
    for (let j = messages.length - 1; j >= 0; j--) {
      const m = messages[j];
      if (m?.role === 'user') {
        const isToolTurn = Array.isArray(m.content) && m.content.length > 0 && m.content.every((b: any) => b?.type === 'tool_result' || reminder(b));
        if (!isToolTurn) break;
      } else if (m?.role === 'assistant' && Array.isArray(m.content) && m.content.some((b: any) => b?.type === 'tool_use')) {
        rounds++;
      }
    }
    return rounds >= 1 && rounds < MAX_FAST_STREAK;
  }

  if (kind === 'gemini-native') {
    const contents = Array.isArray(body.contents) ? body.contents : [];
    if (contents.length < 2) return false;
    let i = contents.length - 1;
    let trailingImageCarrier = false;
    if (isGeminiToolImageCarrier(contents[i])) {
      trailingImageCarrier = true;
      i--;
    }
    if (i < 1) return false;
    const respTurn = contents[i];
    const callTurn = contents[i - 1];
    if (respTurn?.role !== 'user' || !Array.isArray(respTurn.parts) || callTurn?.role !== 'model' || !Array.isArray(callTurn.parts)) {
      return false;
    }
    const responses = respTurn.parts.filter((p: any) => p?.functionResponse);
    if (!responses.length || responses.length !== respTurn.parts.length) return false;
    const callNames = new Set<string>();
    for (const p of callTurn.parts) {
      if (p?.functionCall) {
        const name = String(p.functionCall.name ?? '');
        if (!ACTIVE_PHONE_STEP_TOOLS.has(name)) return false;
        callNames.add(name);
      }
    }
    if (!callNames.size) return false;
    let anyRichTree = false;
    for (const p of responses) {
      const fr = p.functionResponse;
      if (!callNames.has(String(fr.name ?? ''))) return false;
      if (fr.response?.error !== undefined) return false;
      const outText = typeof fr.response?.output === 'string' ? fr.response.output : JSON.stringify(fr.response ?? '');
      if (!isCleanPhoneToolResult(outText)) return false;
      const rich = hasRichPhoneTree(outText);
      if (rich) anyRichTree = true;
      const hasInlineImage = Array.isArray(fr.parts) && fr.parts.some((sub: any) => Boolean(sub?.inlineData));
      if (hasInlineImage && !rich) return false;
    }
    if (trailingImageCarrier && !anyRichTree) return false;
    let rounds = 0;
    for (let j = contents.length - 1; j >= 0; j--) {
      const turn = contents[j];
      if (turn?.role === 'user') {
        if (isGeminiToolImageCarrier(turn)) continue;
        const isFuncResp = Array.isArray(turn.parts) && turn.parts.length > 0 && turn.parts.every((p: any) => Boolean(p?.functionResponse));
        if (!isFuncResp) break;
      } else if (turn?.role === 'model' && Array.isArray(turn.parts) && turn.parts.some((p: any) => Boolean(p?.functionCall))) {
        rounds++;
      }
    }
    return rounds >= 1 && rounds < MAX_FAST_STREAK;
  }

  // Chat Completions format (`chat`).
  const messages = Array.isArray(body.messages) ? body.messages : [];
  if (messages.length < 2) return false;
  let i = messages.length - 1;
  let trailingImageCarrier = false;
  if (isPiAiToolImageCarrier(messages[i])) {
    trailingImageCarrier = true;
    i--;
    if (i >= 0 && isPiAiAssistantBridge(messages[i])) i--;
  }
  const outputs: Array<{ callId: string; text: string; hasImage: boolean }> = [];
  while (i >= 0 && messages[i]?.role === 'tool') {
    outputs.push({
      callId: String(messages[i].tool_call_id ?? ''),
      text: chatMessageText(messages[i].content),
      hasImage: chatContentHasImage(messages[i].content),
    });
    i--;
  }
  if (!outputs.length || i < 0 || messages[i]?.role !== 'assistant') return false;
  const toolCalls = Array.isArray(messages[i].tool_calls) ? messages[i].tool_calls : [];
  if (!toolCalls.length) return false;
  const calls = new Map<string, string>();
  for (const tc of toolCalls) {
    const name = String(tc?.function?.name ?? tc?.custom?.name ?? '');
    if (!ACTIVE_PHONE_STEP_TOOLS.has(name)) return false;
    calls.set(String(tc?.id ?? ''), name);
  }
  let anyRichTree = false;
  for (const out of outputs) {
    if (!calls.has(out.callId) || !isCleanPhoneToolResult(out.text)) return false;
    const rich = hasRichPhoneTree(out.text);
    if (rich) anyRichTree = true;
    if (out.hasImage && !rich) return false;
  }
  if (trailingImageCarrier && !anyRichTree) return false;
  let rounds = 0;
  for (let j = messages.length - 1; j >= 0; j--) {
    const m = messages[j];
    if (m?.role === 'user') {
      if (isPiAiToolImageCarrier(m)) continue;
      break;
    }
    if (m?.role === 'assistant' && Array.isArray(m.tool_calls) && m.tool_calls.length > 0) rounds++;
  }
  return rounds >= 1 && rounds < MAX_FAST_STREAK;
}
