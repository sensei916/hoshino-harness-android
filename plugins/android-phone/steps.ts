// Pure orchestration of phone steps and one-shot approvals; no Cordis imports so it can be unit-tested.
export type Data = Record<string, any>;
export type Call = (method: string, body: Data, signal?: AbortSignal) => Promise<Data>;
export type Approve = (action: Data, signal?: AbortSignal) => Promise<{approved: boolean; remember?: boolean}>;

export const STEP_KINDS = ['tap', 'long_press', 'type', 'clear', 'scroll', 'swipe', 'back', 'key', 'open_app', 'wait'] as const;
export const MAX_STEPS = 20;

/** Kernel-side validation mirrors PhoneStep.parse on the Android side; Android validates again. */
export function checkSteps(steps: unknown): Data[] {
  if (!Array.isArray(steps) || steps.length < 1 || steps.length > MAX_STEPS) throw new Error(`steps must contain 1..${MAX_STEPS} actions`);
  return steps.map((s, i) => {
    if (!s || typeof s !== 'object' || Array.isArray(s)) throw new Error(`step ${i + 1}: must be an object`);
    const kind = String((s as Data).action ?? (s as Data).kind ?? '');
    if (!(STEP_KINDS as readonly string[]).includes(kind)) throw new Error(`step ${i + 1}: unknown action '${kind}'`);
    return {...withoutEmpty(s as Data, kind), action: kind};
  });
}

/** A step field given as "" or null means "not given" (an empty resource_id must not become the tap target). `text` of a type step is kept as written. */
function withoutEmpty(step: Data, kind: string): Data {
  const out: Data = {};
  for (const [k, v] of Object.entries(step)) {
    if ((v === '' || v === null) && !(k === 'text' && kind === 'type' && v === '')) continue;
    if (k === 'expect' && v && typeof v === 'object' && !Array.isArray(v)) {
      const e = Object.fromEntries(Object.entries(v as Data).filter(([, x]) => x !== '' && x !== null));
      if (Object.keys(e).length) out[k] = e;
      continue;
    }
    out[k] = v;
  }
  return out;
}

/** Line-oriented syntax for callers that struggle with nested tool arguments. */
export function parseStepScript(script: string): Data[] {
  if (script.length > 16000) throw Error('Phone action script is too long');
  const lines = script.split(/\r?\n/).map(line => line.trim()).filter(Boolean);
  return checkSteps(lines.map((line, i) => {
    const match = /^([a-z_]+)(?:\s+(.+))?$/.exec(line);
    if (!match) throw Error(`line ${i + 1}: use action or action {JSON arguments}`);
    let args: Data = {};
    if (match[2]) {
      try { args = JSON.parse(match[2]); } catch { throw Error(`line ${i + 1}: invalid JSON arguments`); }
      if (!args || typeof args !== 'object' || Array.isArray(args) || Object.hasOwn(args, 'action') ||
          Object.hasOwn(args, '__proto__') || Object.hasOwn(args, 'constructor')) {
        throw Error(`line ${i + 1}: use only a JSON object of arguments`);
      }
    }
    return { ...args, action: match[1] };
  }));
}

/**
 * Runs steps on the phone. When Android stops at an irreversible step (send / delete / order / submit) it
 * returns `pending` with a fingerprint of that step on that screen. We ask the existing approval policy once
 * (never remembered for the session), grant exactly that fingerprint, and continue from that step. A pay step
 * is never approved here: payment is always left to the user (phone_handoff). A declined step stops the run.
 */
export async function runSteps(call: Call, approve: Approve, sessionId: string, steps: Data[], appLabel?: string, signal?: AbortSignal, observation?: string): Promise<Data> {
  let remaining = steps;
  let offset = 0;
  const results: Data[] = [];
  let approvals = 0;
  while (true) {
    if (signal?.aborted) throw Error('phone session stopped');
    const r = await call('phone', {action: 'steps', sessionId, steps: remaining, ...(observation ? {observation_id: observation} : {}), ...(appLabel ? {app_label: appLabel} : {})}, signal);
    if (r.ok === false && r.error && !r.results) throw new Error(phoneError(r));
    for (const x of (r.results ?? []) as Data[]) results.push({...x, index: Number(x.index ?? 0) + offset});
    const pending = r.pending as Data | undefined;
    if (!pending) return {...r, results, ...(r.stopped_at !== undefined ? {stopped_at: Number(r.stopped_at) + offset} : {})};
    const at = offset + Number(pending.index ?? 0);
    if (pending.action === 'pay') return {...r, results, stopped_at: at, reason: 'payment', note: 'Payment is always done by the user. Use phone_handoff so the user pays with their own hands.'};
    if (++approvals > steps.length) throw new Error('too many approval rounds');
    const answer = await approve({
      kind: 'tool', sessionId, tool: 'phone_irreversible',
      command: `${pending.action}: ${pending.step}${pending.app ? ` @ ${pending.app}` : ''}`,
      summary: `手机不可逆操作（${pending.action}）：${pending.matched}`,
      arguments: {step: pending.step, action: pending.action, matched: pending.matched, app: pending.app ?? null, once: true},
    }, signal);
    if (!answer.approved) return {...r, results, stopped_at: at, reason: 'declined', note: 'The user declined this irreversible step; do not retry it.'};
    if (signal?.aborted) throw Error('phone session stopped');
    const granted = await call('phone', {action: 'grant', sessionId, fingerprint: String(pending.fingerprint)}, signal);
    if (granted?.ok === false) throw Error('phone review expired');
    observation = r.observation_id;
    offset = at;
    remaining = remaining.slice(Number(pending.index ?? 0));
  }
}

/** Actions that change the agent display and therefore wait at Android's lock gate (PhoneController.awaitUnlock). */
export const LOCK_GATED: ReadonlySet<string> = new Set(['steps', 'find', 'collect']);
/** Safety cap on transparent re-calls; Android itself fails with `locked` after 10 minutes in total. */
export const MAX_UNLOCK_RECALLS = 12;

/**
 * m2.10: a phone action on a locked phone waits for unlock on the Android side, in slices (one callback must answer
 * well before node fetch's 300 s limit). A slice that ends still locked answers `code: 'waiting_unlock', retry: true`
 * with nothing done; this wrapper calls again by itself, so the model only sees the final result (done after unlock,
 * or `locked` after the 10-minute cap). When the kernel aborts the tool call while Android waits, Android is told to
 * stop so the stale action never runs after a later unlock.
 */
export function withUnlockWait(call: Call): Call {
  return async (method, body, signal) => {
    if (method !== 'phone' || !LOCK_GATED.has(String(body.action))) return call(method, body, signal);
    if (signal?.aborted) throw Error('phone session stopped');
    const onAbort = () => { void call('phone', {action: 'stop', sessionId: body.sessionId}).catch(() => undefined); };
    signal?.addEventListener('abort', onAbort, {once: true});
    try {
      for (let i = 0; ; i++) {
        const r = await call(method, body, signal);
        if (r.code !== 'waiting_unlock' || r.retry !== true || signal?.aborted || i >= MAX_UNLOCK_RECALLS) return r;
      }
    } finally {
      signal?.removeEventListener('abort', onAbort);
    }
  };
}

/** Android `code` values that mean phone control itself is not set up (PhoneController.requireReady). */
export const SETUP_CODES: ReadonlySet<string> = new Set(['helper', 'accessibility', 'unsupported']);

/**
 * Readable error for a failed phone call. Setup problems carry the exact place to fix them and say plainly
 * that Shizuku / full-access is not needed, so the model never sends the user off to configure Shizuku (m2.8.1).
 */
export function phoneError(r: Data): string {
  const what = String(r.error ?? 'phone action failed');
  const code = r.code ? String(r.code) : '';
  if (!SETUP_CODES.has(code) && !r.setup) return what;
  const where = String(r.setup ?? '设置 → 设置手机操作');
  if (!SETUP_CODES.has(code)) return `${what}${code ? ` [${code}]` : ''} (${where})`;
  return `Phone control is not ready: ${what} [${code}]. Open ${where}. Check the external Shizuku service and accessibility separately. Do not request full-access.`;

}

/** Single-action tool arguments → one step. */
export function stepFor(action: string, args: Data): Data {
  const pick = (...keys: string[]) => Object.fromEntries(keys.filter(k => args[k] !== undefined && args[k] !== null).map(k => [k, args[k]]));
  switch (action) {
    case 'tap': case 'long_press': return {action, ...pick('ref', 'target', 'x', 'y', 'expect')};
    case 'type': return {action, ...pick('ref', 'target', 'x', 'y', 'text', 'enter', 'expect')};
    case 'clear': return {action, ...pick('ref', 'target', 'x', 'y')};
    case 'scroll': return {action, ...pick('ref', 'target', 'direction', 'expect')};
    case 'swipe': return {action, ...pick('x', 'y', 'x2', 'y2', 'duration_ms', 'expect')};
    case 'back': return {action, ...pick('expect')};
    case 'key': return {action, ...pick('key', 'expect')};
    case 'open_app': return {action, app: args.app, ...pick('cold', 'expect')};
    case 'wait': return {action, expect: args.expect};
    default: throw new Error(`unknown action ${action}`);
  }
}

/** Compact text for the model: the screen text as-is, the rest as one JSON line. */
export function render(r: Data): string {
  const {screen, ...rest} = r;
  return JSON.stringify(rest) + (screen ? '\n' + String(screen) : '');
}



/** System prompt for phone control. Exported so the wording the model sees is covered by tests. */
export const PHONE_PROMPT = [
  'Operate only the visible virtual display. The user opens one app manually and keeps the preview visible. Never use system_shell, the main screen, automatic launch, cross-app navigation or a fallback input route.',
  'Use phone_status then phone_observe. Prefer 2–4 known taps in phone_do_steps with observation_id. Each tap uses a unique exact target label and expect.text for the next newly visible label. One step may use a fresh ref or resource_id. Only focused non-secret draft fields without Enter, vertical node scroll and labeled taps are supported.',
  'For teaching use phone_annotate with the current observation_id and ref. It only highlights, never taps. Prefer text and request screenshots only with explicit consent.',
  'Local review is mandatory. Isolate send/delete/submit as one action. Hand off payment, verification and credentials. Stop on rejection, stale state or protection. Do not retry or switch tools.',
].join('\n');

/** Plain-language setup steps for each missing piece reported by the Android `diagnose` action. */
export function phoneSetupSteps(r: Data): string[] {
  const steps: string[] = [];
  if (r.supported === false) return ['This phone runs Android ' + String(r.sdk ?? '?') + ' (API level); phone control needs Android 13 or newer. Tell the user it is not available on this device.'];
  if (r.helper === false) steps.push('Phone helper not running: ask the user to open 设置 → 设置手机操作 and check the external Shizuku service and authorize it separately.');
  if (r.accessibility === false) steps.push('Accessibility off: ask the user to enable the 「Hoshino 手机操作」 accessibility service in 设置 → 设置手机操作.');
  if (r.locked === true) steps.push('The phone is locked: automatic control stopped.');
  return steps;
}

/** phone_status output: the Android report plus, when not ready, clear setup guidance and what to do next. */
export function phoneStatusText(r: Data): string {
  const {local_trace: _private, ...summary} = r;
  const steps = r.ready === false || r.locked === true ? phoneSetupSteps(r) : [];
  if (!steps.length) return render({...summary, next: r.ready === false ? 'Phone control is not ready; ask the user to open 设置 → 设置手机操作.' : 'Ask the user to open the app manually on the visible virtual display, then phone_observe.'});
  return render({...summary, setup: '设置 → 设置手机操作', next: steps});
}
