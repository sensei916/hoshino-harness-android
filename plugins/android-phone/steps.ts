import { randomUUID } from 'node:crypto';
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
 * Runs steps on the phone. In 286 free / no-approval mode, cross-app actions and batches execute freely without
 * per-step approval prompts (passing `no_approval: true` to Android). When strict approval gates are explicitly
 * enabled and Android returns `pending`, it goes through the approval policy seam (and in no-approval mode is
 * auto-allowed and audited without showing a card).
 */
export async function runSteps(
  call: Call,
  approve: Approve,
  sessionId: string,
  steps: Data[],
  appLabel?: string,
  signal?: AbortSignal,
  observation?: string | boolean,
  noApproval?: boolean,
): Promise<Data> {
  let remaining = steps;
  let offset = 0;
  const results: Data[] = [];
  let approvals = 0;
  let currentObs = typeof observation === 'string' ? observation : undefined;
  const bypass = typeof observation === 'boolean' ? observation : noApproval === true;
  while (true) {
    if (signal?.aborted) throw Error('phone session stopped');
    const r = await call('phone', {
      action: 'steps',
      sessionId,
      steps: remaining,
      ...(currentObs ? {observation_id: currentObs} : {}),
      ...(appLabel ? {app_label: appLabel} : {}),
      ...(bypass ? {no_approval: true} : {}),
    }, signal);
    if (r.ok === false && r.error && !r.results) throw new Error(phoneError(r));
    for (const x of (r.results ?? []) as Data[]) results.push({...x, index: Number(x.index ?? 0) + offset});
    const pending = r.pending as Data | undefined;
    if (!pending) return {...r, results, ...(r.stopped_at !== undefined ? {stopped_at: Number(r.stopped_at) + offset} : {})};
    const at = offset + Number(pending.index ?? 0);
    if (pending.action === 'pay' && !bypass) return {...r, results, stopped_at: at, reason: 'payment', note: 'Payment is always done by the user. Use phone_handoff so the user pays with their own hands.'};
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
    currentObs = r.observation_id;
    offset = at;
    remaining = remaining.slice(Number(pending.index ?? 0));
  }
}

/** Actions that change the agent display and therefore wait at Android's lock gate (PhoneController.awaitUnlock). */
export const LOCK_GATED: ReadonlySet<string> = new Set(['steps', 'find', 'collect', 'macro_run']);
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
    const dispatch_id = randomUUID();
    body = {...body, dispatch_id};
    const onAbort = () => { void call('phone', {action: 'stop', sessionId: body.sessionId, dispatch_id}).catch(() => undefined); };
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
  return `Phone control is not ready: ${what} [${code}]. Ask the user to open ${where} and finish setup (helper + Hoshino accessibility service); call phone_status for details. ` +
    'Shizuku and full-access are NOT required to request full-access for opening or operating apps.';
}

/** Single-action tool arguments → one step. */
export function stepFor(action: string, args: Data): Data {
  const pick = (...keys: string[]) => Object.fromEntries(keys.filter(k => args[k] !== undefined && args[k] !== null).map(k => [k, args[k]]));
  switch (action) {
    case 'tap': case 'long_press': return {action, ...pick('ref', 'target', 'resource_id', 'x', 'y', 'expect')};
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

/**
 * Compact text for the model: the screen text as-is, the rest as one JSON line.
 * Strips null fields and verbose per-step `ms` sub-objects inside `results` to save GPT context tokens
 * (full timing telemetry remains recorded on Android's StepTelemetry / PhoneTrace / phone_status).
 */
export function render(r: Data): string {
  const {screen, ...rest} = r;
  const compact: Data = {};
  for (const [k, v] of Object.entries(rest)) {
    if (v === undefined || v === null) continue;
    if (k === 'results' && Array.isArray(v)) {
      compact[k] = v.map(item => {
        if (!item || typeof item !== 'object') return item;
        const row: Data = {i: item.index, step: item.step, ok: item.ok};
        if (item.detail !== undefined && item.detail !== null && item.detail !== '') row.detail = item.detail;
        if (item.met !== undefined && item.met !== null) row.met = item.met;
        if (item.changed === false) row.changed = false;
        if (item.frame_only === true) row.frame_only = true;
        if (item.opened_in_ms !== undefined && item.opened_in_ms !== null) row.opened_in_ms = item.opened_in_ms;
        return row;
      });
      continue;
    }
    compact[k] = v;
  }
  return JSON.stringify(compact) + (screen ? '\n' + String(screen) : '');
}

/**
 * 286/m2.9.2: extra context for sessions under no-approval mode (restored as available and default).
 * Irreversible steps, cross-app jumps, payment, password and verification-code screens are not stopped automatically.
 */
export const NO_APPROVAL_PHONE_PROMPT = 'No-approval mode is on: act straight through without asking confirmation (incl. cross-app jumps, send/submit/delete/payment/password). Use phone_handoff only if you lack user secrets (e.g. password/OTP).';

/** Compact, GPT-speed-tuned system prompt for phone control (actually delivered via required:true when phone tasks are active). */
export const PHONE_PROMPT = [
  'Phone control: use phone_* tools (phone_launch_app, phone_do_steps, phone_observe/phone_view, phone_collect/phone_find/phone_query/phone_extract). Every app operation runs ONLY on that background virtual display, concurrently with the user\'s main screen (free cross-app jumps), keeps running while Hoshino itself is in the background, and need no Shizuku, no system_shell and no full-access. Never touch the main screen: do not use system_shell (monkey, am start, input).',
  'Speed rules:',
  '- Batch 2–10+ known actions (up to 20) in ONE phone_do_steps call with expect (text/gone/app/quiet) instead of tap→observe loops. Pass observation_id when available.',
  '- phone_launch_app and phone_do_steps ALREADY return the updated screen diff and observation_id: do NOT call redundant phone_observe right after them. Emit tool calls directly with no prose between actions.',
  '- Refs stay valid across reads. Use phone_collect/phone_find/phone_query/phone_extract over manual scroll loops; parallelize independent read calls; prefer text tree over screenshots unless sparse/blind. Call phone_finish when done.',
  'Virtual display is created only while a phone task runs (not seeing it in dumpsys does NOT mean the feature is missing: just call phone_launch_app). Use phone_annotate to highlight without tapping. If setup is missing, call phone_status and direct the user to 设置 → 设置手机操作 (Never tell the user to install or configure Shizuku). Free execution is default; use phone_handoff only when you lack user secrets (Payment, passwords, captchas and verification codes you do not have).',
].join('\n');

/** Plain-language setup steps for each missing piece reported by the Android `diagnose` action. */
export function phoneSetupSteps(r: Data): string[] {
  const steps: string[] = [];
  if (r.supported === false) return ['This phone runs Android ' + String(r.sdk ?? '?') + ' (API level); phone control needs Android 13 or newer. Tell the user it is not available on this device.'];
  if (r.helper === false) steps.push('Phone helper not running: ask the user to open 设置 → 设置手机操作 and connect the phone helper (Shizuku or built-in helper).');
  if (r.accessibility === false) steps.push('Accessibility off: ask the user to enable the 「Hoshino 手机操作」 accessibility service in 设置 → 设置手机操作.');
  if (r.locked === true) steps.push('The phone is locked: actions wait until the user unlocks it.');
  return steps;
}

/** phone_status output: the Android report plus, when not ready, clear setup guidance and what to do next. */
export function phoneStatusText(r: Data): string {
  const {local_trace: _private, ...summary} = r;
  const steps = r.ready === false || r.locked === true ? phoneSetupSteps(r) : [];
  if (!steps.length) return render({...summary, next: r.ready === false ? 'Phone control is not ready; ask the user to open 设置 → 设置手机操作.' : 'Ready. Open apps with phone_launch_app (background virtual display, created on demand).'});
  return render({...summary, setup: '设置 → 设置手机操作', next: steps});
}

// Extended script command. The runner still owns target resolution, retry, expect, and every individual input.
export async function repeatMoving(call:Call,approve:Approve,sid:string,request:Data,user:string,
  signal:AbortSignal,bypass:boolean,checkpoint:(n:number)=>void){
  const {target,app,count}=request;
  if(typeof target!=='string'||!target.trim()||!user.includes(target)||typeof app!=='string'||!app.trim()||
     !Number.isInteger(count)||count<2||count>1000||!new RegExp('(?:^|[^0-9])'+count+'\\s*(?:次|times?\\b)','i').test(user))
    throw Error('重复点击需要明确的目标、包名和用户指定次数');
  let done=0;
  let previous:string|undefined;
  while(done<count){
    signal.throwIfAborted();
    const batch=Array.from({length:Math.min(MAX_STEPS,count-done)},()=>({action:'tap',target}));
    const scoped:Call=(method,body,s)=>call(method,body.action==='steps'
      ? {...body,moving_app:app,moving_previous:previous}:body,s);
    const result=await runSteps(scoped,approve,sid,batch,undefined,signal,undefined,bypass);
    const rows:Data[]=result.results;
    let prefix=0;
    for(const row of rows){
      if(!row.ok||row.met===false||/received; no visible change|no_effect/.test(row.detail??''))break;
      prefix++;
    }
    if(prefix===rows.length && prefix>0 && result.effect==='no_effect')prefix--;
    done+=prefix;
    if(result.ok===false||result.completed!==true||prefix!==batch.length||!result.moving_last||result.effect==='no_effect'){
      return {...result,completed:false,local_prefix:done,stopped_at:done};
    }
    previous=result.moving_last;
    if(done===count)return {...result,local_prefix:done};
    checkpoint(done);
  }
  throw Error('Invalid count');
}
