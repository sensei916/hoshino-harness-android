export const ACTIVE_PHONE_STEP_TOOLS = new Set([
  'phone_observe',
  'phone_view',
  'phone_screenshot',
  'phone_launch_app',
  'phone_do_steps',
  'phone_tap',
  'phone_long_press',
  'phone_type_text',
  'phone_clear_text',
  'phone_scroll',
  'phone_swipe',
  'phone_back',
  'phone_press_key',
  'phone_wait',
  'phone_query',
  'phone_extract',
  'phone_find',
  'phone_collect',
  'phone_list_apps',
  'phone_annotate',
]);

export const MAX_FAST_STREAK = 12;

// ============================================================================
// Tool & screen-state classification (protocol-agnostic across all 5 wires)
// ============================================================================

export function toolNameOf(tool: any): string {
  return String(tool?.name ?? tool?.function?.name ?? '');
}

export function isPhoneToolName(name: string): boolean {
  return name.startsWith('phone_');
}

function declaredToolNames(tools: unknown): string[] {
  if (!Array.isArray(tools)) return [];
  const names: string[] = [];
  for (const t of tools) {
    if (Array.isArray(t?.functionDeclarations)) {
      for (const fn of t.functionDeclarations) {
        if (typeof fn?.name === 'string' && fn.name) names.push(fn.name);
      }
      continue;
    }
    const name = toolNameOf(t);
    if (name) names.push(name);
  }
  return names;
}

export function isPhoneToolbox(tools: unknown): boolean {
  return declaredToolNames(tools).some(isPhoneToolName);
}

/** True when the model's declared tool list is a phone task surface that intentionally omitted Hoshino's web_search. */
export function isPhoneOnlyToolbox(tools: unknown): boolean {
  const names = declaredToolNames(tools);
  return names.length > 0 && names.some(isPhoneToolName) && !names.includes('web_search');
}

/** Whether a single phone tool output represents a clean, progressing screen state (safe for fast low-reasoning next step). */
export function isCleanPhoneToolResult(text: string): boolean {
  const trimmed = text.trim();
  if (!trimmed) return false;
  if (/^Error:/i.test(trimmed)) return false;
  const firstLine = trimmed.split('\n', 1)[0] ?? '';
  if (firstLine.startsWith('{')) {
    try {
      const header = JSON.parse(firstLine) as Record<string, unknown>;
      if (header.ok === false || header.completed === false || header.found === false) return false;
      if (header.stopped_at !== undefined && header.stopped_at !== null) return false;
      if (header.effect === 'no_effect' || header.tree_blind === true || header.secure === true) return false;
      if (header.needs_user || header.chooser || header.pending || header.user_takeover || header.limit_reached || header.cursor_lost) return false;
      if (typeof header.unchanged_actions === 'number' && header.unchanged_actions >= 1) return false;
      if (header.error) return false;
    } catch {
      // Non-JSON text line; fall through to pattern checks.
    }
  }
  // Note: normal ScreenDiff updates contain ", 12 unchanged (refs still valid)" — only match a truly unchanged screen header.
  if (/^screen\s+\S+\s+unchanged\s*\(/im.test(trimmed)) return false;
  if (/\b(?:no_focus|point_not_typed|needs_ime|blocked_by_system|app_not_in_front|user_takeover|approval_required|watchdog)\b/i.test(trimmed)) {
    return false;
  }
  return true;
}

/** True when a tool result's text already carries a rich native UI tree (image is auxiliary context, not sole input). */
export function hasRichPhoneTree(text: string): boolean {
  if (!text) return false;
  if (/"kind"\s*:\s*"crop"/.test(text)) return false;
  const firstLine = text.split('\n', 1)[0] ?? '';
  if (firstLine.startsWith('{')) {
    try {
      const h = JSON.parse(firstLine) as Record<string, unknown>;
      if (h.ocr === true || h.tree_blind === true || h.secure === true) return false;
      if (typeof h.actionable_nodes === 'number') return h.actionable_nodes >= 3;
    } catch {
      // fall through
    }
  }
  const elementLines = text.match(/^(?:[+~]\s+)?\s*e\d+\s+(?:btn|input|text|list|scroll|tab|switch|check|radio|web|view)\b/gm);
  return (elementLines?.length ?? 0) >= 4;
}

export function responsesOutputText(output: unknown): string {
  if (typeof output === 'string') return output;
  if (!Array.isArray(output)) return '';
  return output
    .filter((b: any) => b?.type === 'input_text' && typeof b.text === 'string')
    .map((b: any) => b.text)
    .join('\n');
}

export function responsesOutputHasImage(output: unknown): boolean {
  return Array.isArray(output) && output.some((b: any) => b?.type === 'input_image');
}

export function chatMessageText(content: unknown): string {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return '';
  return content
    .filter((b: any) => b?.type === 'text' && typeof b.text === 'string')
    .map((b: any) => b.text)
    .join('\n');
}

export function chatContentHasImage(content: unknown): boolean {
  return Array.isArray(content) && content.some((b: any) => b?.type === 'image_url');
}

/** True for pi-ai's synthetic user carrier carrying tool-result images in Chat Completions. */
export function isPiAiToolImageCarrier(msg: any): boolean {
  if (!msg || msg.role !== 'user' || !Array.isArray(msg.content) || msg.content.length < 2) return false;
  const first = msg.content[0];
  return first?.type === 'text' && first.text === 'Attached image(s) from tool result:'
    && msg.content.slice(1).every((b: any) => b?.type === 'image_url');
}

export function isPiAiAssistantBridge(msg: any): boolean {
  return Boolean(msg && msg.role === 'assistant' && msg.content === 'I have processed the tool results.' && !msg.tool_calls);
}

export function anthropicToolResultText(content: unknown): string {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return '';
  return content
    .filter((b: any) => b?.type === 'text' && typeof b.text === 'string')
    .map((b: any) => b.text)
    .join('\n');
}

export function anthropicToolResultHasImage(content: unknown): boolean {
  return Array.isArray(content) && content.some((b: any) => b?.type === 'image');
}

export function isGeminiToolImageCarrier(turn: any): boolean {
  if (!turn || turn.role !== 'user' || !Array.isArray(turn.parts) || turn.parts.length < 2) return false;
  return turn.parts[0]?.text === 'Tool result image:' && turn.parts.slice(1).every((p: any) => Boolean(p?.inlineData));
}
