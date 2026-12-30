import { type ModelFastConfig, config, modelFastStats } from './fast-settings.js';
import { isRouteFeatureDisabled } from './fast-routes.js';
import { isGeminiToolImageCarrier } from './fast-phone-signals.js';

export function anthropicCurrentTurnHasThinking(messages: unknown): boolean {
  if (!Array.isArray(messages)) return false;
  for (let i = messages.length - 1; i >= 0; i--) {
    const m = messages[i];
    if (m?.role === 'user') {
      const isToolTurn = Array.isArray(m.content) && m.content.length > 0 && m.content.every((b: any) => b?.type === 'tool_result');
      if (!isToolTurn) break;
    } else if (m?.role === 'assistant' && Array.isArray(m.content)) {
      if (m.content.some((b: any) => b?.type === 'thinking' || b?.type === 'redacted_thinking')) return true;
    }
  }
  return false;
}

// ============================================================================
// Anthropic Prompt Caching (<=4 optimal breakpoints + third-party relay learning)
// ============================================================================

export function stripAnthropicCacheControl(body: any): boolean {
  if (!body || typeof body !== 'object') return false;
  let removed = false;
  if (Array.isArray(body.tools)) {
    for (const t of body.tools) {
      if (t && typeof t === 'object' && 'cache_control' in t) { delete t.cache_control; removed = true; }
    }
  }
  if (Array.isArray(body.system)) {
    for (const b of body.system) {
      if (b && typeof b === 'object' && 'cache_control' in b) { delete b.cache_control; removed = true; }
    }
  }
  if (Array.isArray(body.messages)) {
    for (const m of body.messages) {
      if (Array.isArray(m?.content)) {
        for (const b of m.content) {
          if (b && typeof b === 'object' && 'cache_control' in b) { delete b.cache_control; removed = true; }
        }
      }
    }
  }
  return removed;
}

function lastCacheableBlock(content: unknown): any {
  if (!Array.isArray(content)) return undefined;
  for (let i = content.length - 1; i >= 0; i--) {
    const b = content[i];
    if (b && typeof b === 'object' && (
      b.type === 'text' || b.type === 'image' || b.type === 'tool_result' || b.type === 'document'
    )) {
      return b;
    }
  }
  return undefined;
}

function existingAnthropicTtl(body: any): string | undefined {
  const scan = (arr: unknown): string | undefined => {
    if (!Array.isArray(arr)) return undefined;
    for (const item of arr) {
      if (typeof item?.cache_control?.ttl === 'string') return item.cache_control.ttl;
    }
    return undefined;
  };
  return scan(body?.system) ?? scan(body?.tools);
}

/**
 * Normalize and optimize Anthropic `cache_control` breakpoints (strictly <=4, matching Anthropic's
 * tools -> system -> messages cache hierarchy) across BOTH official api.anthropic.com and third-party
 * Anthropic-compatible relays:
 *   BP1: tools[last] (caches ~5,500-token tool schemas)
 *   BP2: system[last] (caches static system instructions)
 *   BP3: previous user/tool_result turn end (guarantees exact prefix HIT even across >20 blocks!)
 *   BP4: current messages[last] (writes checkpoint for next step)
 * Third-party relays omit `ttl` (plain `{ type: 'ephemeral' }`). Relays that previously rejected
 * `cache_control` with 400/422 have all `cache_control` markers stripped cleanly before sending.
 */
export function applyAnthropicCacheBreakpoints(
  body: any,
  routeKey: string | undefined,
  isOfficialAnthropic: boolean,
  cfg: ModelFastConfig = config,
): { applied: boolean; breakpoints: number } {
  if (!body || typeof body !== 'object') return { applied: false, breakpoints: 0 };
  if (isRouteFeatureDisabled(routeKey, 'noAnthropicCache')) {
    stripAnthropicCacheControl(body);
    return { applied: false, breakpoints: 0 };
  }
  if (!cfg.enabled || !cfg.anthropicCache) return { applied: false, breakpoints: 0 };

  const ttl = isOfficialAnthropic ? existingAnthropicTtl(body) : undefined;
  const marker = ttl ? { type: 'ephemeral', ttl } : { type: 'ephemeral' };

  // Clear stale/scattered breakpoints first so total NEVER exceeds Anthropic's hard limit of 4.
  stripAnthropicCacheControl(body);
  let breakpoints = 0;

  // BP1: last tool definition
  if (Array.isArray(body.tools) && body.tools.length > 0) {
    const lastTool = body.tools[body.tools.length - 1];
    if (lastTool && typeof lastTool === 'object') {
      lastTool.cache_control = { ...marker };
      breakpoints++;
    }
  }

  // BP2: last system block
  if (typeof body.system === 'string' && body.system.length > 0) {
    body.system = [{ type: 'text', text: body.system }];
  }
  if (Array.isArray(body.system) && body.system.length > 0) {
    const lastSys = body.system[body.system.length - 1];
    if (lastSys && typeof lastSys === 'object' && lastSys.type === 'text') {
      lastSys.cache_control = { ...marker };
      breakpoints++;
    }
  }

  // BP3 + BP4: penultimate user message (stable prior-turn hit anchor) + last user message (current write checkpoint)
  if (Array.isArray(body.messages) && body.messages.length > 0) {
    const userIndices: number[] = [];
    for (let i = 0; i < body.messages.length; i++) {
      if (body.messages[i]?.role === 'user') userIndices.push(i);
    }
    const targetIndices: number[] = [];
    if (userIndices.length >= 2 && breakpoints + 2 <= 4) {
      targetIndices.push(userIndices[userIndices.length - 2]!, userIndices[userIndices.length - 1]!);
    } else if (userIndices.length >= 1 && breakpoints + 1 <= 4) {
      targetIndices.push(userIndices[userIndices.length - 1]!);
    }
    for (const idx of targetIndices) {
      const m = body.messages[idx];
      if (typeof m.content === 'string' && m.content.length > 0) {
        m.content = [{ type: 'text', text: m.content, cache_control: { ...marker } }];
        breakpoints++;
      } else {
        const block = lastCacheableBlock(m.content);
        if (block) {
          block.cache_control = { ...marker };
          breakpoints++;
        }
      }
    }
  }

  if (breakpoints > 0) modelFastStats.anthropicCacheApplied++;
  return { applied: breakpoints > 0, breakpoints };
}

// ============================================================================
// Gemini Native fast layer (implicit cache prefix alignment, thinkingBudget, mediaResolution)
// ============================================================================

const VOLATILE_SYSTEM_PATTERNS = [
  /^Start independent delegations with `fork_agent` or `subagent` together in one assistant message\b/,
  /^Time sampled while preparing turn \d+, step \d+:/,
];

function isVolatileParagraph(text: string): boolean {
  const t = text.trim();
  return VOLATILE_SYSTEM_PATTERNS.some(re => re.test(t));
}

function isTimeSnapshotText(text: string): boolean {
  return /^Time sampled while preparing turn \d+, step \d+:/.test(text.trim());
}

/**
 * Align Gemini Native request payload for implicit prompt caching (static-first, dynamic-last):
 * 1. Lifts any volatile paragraphs (delegation hints / timestamps) out of `systemInstruction` into
 *    the tail user turn (never breaking `systemInstruction` + `tools` byte identity).
 * 2. Within multi-part `user` turns in `contents`, places dynamic `Time sampled while preparing...`
 *    parts after static context parts so the leading prefix stays maximally byte-stable.
 */
export function alignGeminiImplicitCachePrefix(body: any, cfg: ModelFastConfig = config): boolean {
  if (!cfg.enabled || !cfg.geminiCacheAlign || !body || typeof body !== 'object') return false;
  let changed = false;

  // 1) Keep systemInstruction 100% static.
  const lifted: string[] = [];
  const sys = body.systemInstruction;
  if (typeof sys === 'string') {
    const paragraphs = sys.split('\n\n');
    const kept: string[] = [];
    for (const p of paragraphs) {
      if (isVolatileParagraph(p)) lifted.push(p);
      else kept.push(p);
    }
    if (lifted.length) {
      body.systemInstruction = kept.join('\n\n');
      changed = true;
    }
  } else if (sys && typeof sys === 'object' && Array.isArray(sys.parts)) {
    const nextParts: any[] = [];
    for (const part of sys.parts) {
      if (typeof part?.text !== 'string') { nextParts.push(part); continue; }
      const paragraphs = part.text.split('\n\n');
      const kept: string[] = [];
      for (const p of paragraphs) {
        if (isVolatileParagraph(p)) lifted.push(p);
        else kept.push(p);
      }
      if (kept.length !== paragraphs.length) {
        changed = true;
        const joined = kept.join('\n\n');
        if (joined) nextParts.push({ ...part, text: joined });
      } else {
        nextParts.push(part);
      }
    }
    if (changed) body.systemInstruction = { ...sys, parts: nextParts };
  }

  // Append lifted volatile lines to the latest human user turn (never after a functionResponse turn).
  if (lifted.length && Array.isArray(body.contents) && body.contents.length > 0) {
    const volatileText = lifted.join('\n\n');
    let targetUser: any;
    for (let i = body.contents.length - 1; i >= 0; i--) {
      const turn = body.contents[i];
      if (turn?.role === 'user' && Array.isArray(turn.parts)
          && !turn.parts.some((p: any) => Boolean(p?.functionResponse))
          && !isGeminiToolImageCarrier(turn)) {
        targetUser = turn;
        break;
      }
    }
    if (targetUser) {
      targetUser.parts = [...targetUser.parts, { text: volatileText }];
    }
  }

  // 2) Inside any multi-part user turn (excluding functionResponse/image carriers), move dynamic time parts last.
  if (Array.isArray(body.contents)) {
    for (const turn of body.contents) {
      if (turn?.role !== 'user' || !Array.isArray(turn.parts) || turn.parts.length < 2) continue;
      if (turn.parts.some((p: any) => Boolean(p?.functionResponse))) continue;
      const staticParts: any[] = [];
      const dynamicParts: any[] = [];
      for (const p of turn.parts) {
        if (typeof p?.text === 'string' && isTimeSnapshotText(p.text)) dynamicParts.push(p);
        else staticParts.push(p);
      }
      if (dynamicParts.length > 0 && staticParts.length > 0) {
        const reordered = [...staticParts, ...dynamicParts];
        const moved = reordered.some((p, idx) => p !== turn.parts[idx]);
        if (moved) {
          turn.parts = reordered;
          changed = true;
        }
      }
    }
  }

  if (changed) modelFastStats.geminiCacheAligned++;
  return changed;
}
