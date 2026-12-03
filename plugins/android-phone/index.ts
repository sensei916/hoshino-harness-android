import { defineTool } from '@deepseek-ai/dsh-tools';
import type { ImageAttachmentRef } from '@deepseek-ai/dsh-attachment';
import type { Context } from '../../node-host/src/platform.js';
import type {} from '../android-policy/index.js';
import {askPhoneExecutor,registerTextPhoneAdapter} from './model-adapter.js';
import { READ_TOOLS, readArgs } from './read.js';
import { checkSteps, parseStepScript, phoneError, phoneStatusText, render, runSteps, stepFor, withUnlockWait, PHONE_PROMPT, NO_APPROVAL_PHONE_PROMPT, type Data } from './steps.js';

/**
 * Phone control tools (m2.8). Every tool is a thin client of the Android single execution entry
 * (PhoneController, bridge method `phone`). Approval: all phone_* tools go through android-policy's
 * existing approval seam (default manual) and share one "allow for this session" decision; irreversible steps
 * additionally need a one-shot approval bound to that step on that screen (see steps.ts).
 * Approval modes (hoshino-m2 resolveApproval): irreversible steps count as high risk, so with 高危确认 on they are asked
 * per step even in auto mode; in the user-enabled no-approval mode they proceed and are audited (approver=auto-none,
 * risk=irreversible:<kind>). Payment and password/captcha/verification-code screens never reach the approval seam:
 * they stop on the Android side and go to phone_handoff in every mode (docs/decisions.md 2026-10-31 M2.8).
 */
export const name = 'android-phone';
export const inject = ['tools', 'androidBridge', 'attachments', 'llm', 'systemPrompt', 'agents', 'mobilePolicy'];

const target = {ref: {type: 'string', description: 'Element ref from the last phone_observe (e.g. e12)'}, target: {type: 'string', description: 'Visible text of the element'}, x: {type: 'number', description: '0..999 from left'}, y: {type: 'number', description: '0..999 from top'}};
/**
 * dsh-tools rejects an object schema without an explicit additionalProperties (JsonSchemaError at defineTool). Before m2.9
 * `expect` and the phone_do_steps items had none, so apply() threw, the optional android-phone entry "did not activate"
 * and NO phone_* tool reached any session (only a startup warning on stderr). Keep these schemas strict and tested
 * (node-host/test/m29-phone-tools.test.mjs boots the kernel and checks the tool list the model receives).
 */
export const EXPECT_SCHEMA = {type: 'object', additionalProperties: false, description: 'Wait by code after the action',
  properties: {text: {type: 'string', description: 'Text that must appear'}, gone: {type: 'string', description: 'Text that must disappear'}, app: {type: 'string', description: 'Package that must be in front'}, quiet: {type: 'boolean', description: 'Wait until the screen stops changing'}, timeout_ms: {type: 'number'}}};
export const STEP_SCHEMA = {type: 'object', additionalProperties: false, properties: {
  action: {type: 'string', enum: ['tap', 'long_press', 'type', 'clear', 'scroll', 'swipe', 'back', 'key', 'open_app', 'wait']},
  resource_id: {type:'string'}, ref: {type: 'string'}, target: {type: 'string'}, x: {type: 'number'}, y: {type: 'number'}, x2: {type: 'number'}, y2: {type: 'number'}, duration_ms: {type: 'number'},
  text: {type: 'string'}, enter: {type: 'boolean'}, direction: {type: 'string'}, key: {type: 'string'}, app: {type: 'string'}, cold: {type: 'boolean', description: 'open_app only: restart the app from its first page'}, expect: EXPECT_SCHEMA}};
const expect = {expect: EXPECT_SCHEMA};

export function apply(ctx: Context): void {
  registerTextPhoneAdapter(ctx);
  // m2.10: steps / find / collect wait for unlock on Android; re-call transparently while it answers waiting_unlock.
  const call = withUnlockWait((method: string, body: Data, signal?: AbortSignal) => ctx.androidBridge.call<Data>(method, body, signal));
  const approve = (action: Data, signal?: AbortSignal) => ctx.androidBridge.call<{approved: boolean; remember?: boolean}>('approve', action, signal);
  const sid = (exec: {agent?: {id: string}}) => exec.agent?.id ?? '';
  // m2.9.2: hoshino-m2 owns the approval policy; optional so this plugin still loads without it (then: never no-approval).
  const noApproval = (id: string): boolean => { try { return (ctx as any).get?.('mobileM2')?.noApproval?.(id) === true; } catch { return false; } };
  const phone = async (action: string, args: Data, exec: {agent?: {id: string}; signal: AbortSignal}) => {
    const r = await call('phone', {action, sessionId: sid(exec), ...args}, exec.signal);
    if (r.ok === false && r.error && action !== 'handoff') throw new Error(phoneError(r));
    return render(r);
  };
  const text = (name: string, description: string, parameters: Data, run: (args: Data, exec: any) => Promise<string>) =>
    ctx.tools.register(defineTool({name, description, parameters: parameters as any, output: {schema: {type: 'string'}, render: (_, value) => [{type: 'text', text: value}]}, execute: run as any}));

  text('phone_status', 'Phone control readiness and diagnosis (helper, accessibility, OCR, Android version, lock state, P50/P90 timing of the last 50 steps) with setup steps when something is missing. No screen content. Call it first when a phone_* tool reports that phone control is not ready.', {}, async (_, exec) => {
    const r = await call('phone', {action: 'diagnose', sessionId: sid(exec)}, exec.signal);
    if (r.ok === false && r.error) throw new Error(phoneError(r));
    return phoneStatusText(r);
  });
  text('phone_observe', 'Read the agent display (a background screen the user does not see): compressed elements with stable refs, or only what changed since your last read. Set full=true for the whole screen.', {full: {type: 'boolean'}}, (a, exec) => phone('observe', {full: a.full === true}, exec));
  text('phone_list_apps', 'List launcher apps (label and package).', {query: {type: 'string'}}, (a, exec) => phone('list_apps', {query: a.query ?? ''}, exec));
  text('phone_handoff', 'Hand the current app to the user (login, captcha, payment, password, anything you must not do). Waits until the user taps 处理好了 or 跳过; skipped means NOT done.', {reason: {type: 'string', required: true}}, (a, exec) => phone('handoff', {reason: String(a.reason ?? '')}, exec));
  text('phone_finish', 'Release the agent display when the phone task is finished (restores muted apps).', {}, (_, exec) => phone('release', {}, exec));

  const single: Array<[string, string, string, Data]> = [
    ['phone_tap', 'tap', 'Tap an element (ref or visible text) or a 0..999 point on the agent display.', {...target, ...expect}],
    ['phone_long_press', 'long_press', 'Long-press an element or point.', {...target, ...expect}],
    ['phone_type_text', 'type', 'Type text into a field (ref/target, else the focused field; x/y taps that point first and types into what takes focus, for fields missing from the element list). Replaces its content and reads it back. enter=true submits.', {...target, text: {type: 'string', required: true}, enter: {type: 'boolean'}, ...expect}],
    ['phone_clear_text', 'clear', 'Clear a text field (ref/target, x/y, else the focused field).', {...target}],
    ['phone_scroll', 'scroll', 'Scroll a list (ref) or the screen: direction up/down/left/right.', {...target, direction: {type: 'string', required: true}, ...expect}],
    ['phone_swipe', 'swipe', 'Straight swipe from x,y to x2,y2 (0..999).', {x: {type: 'number', required: true}, y: {type: 'number', required: true}, x2: {type: 'number', required: true}, y2: {type: 'number', required: true}, duration_ms: {type: 'number'}, ...expect}],
    ['phone_back', 'back', 'Press Back on the agent display.', {...expect}],
    ['phone_press_key', 'key', 'Press a navigation key: enter, tab, del, search, up, down, left, right, page_up, page_down, escape, move_home, move_end, space, forward_del, center, back.', {key: {type: 'string', required: true}, ...expect}],
    ['phone_launch_app', 'open_app', 'Open an app (e.g. 抖音, WeChat) on the background agent display by package or label (never Hoshino itself), without disturbing the user\'s main screen. This is how to open apps; it needs no Shizuku and no full-access. The display is created on demand, so call it directly. Returns once the app is usable (past its splash screen) with opened_in_ms; cold=true restarts it from its first page.', {app: {type: 'string', required: true}, cold: {type: 'boolean', description: 'Force-stop and start fresh (only when the app has no task outside the agent display)'}, ...expect}],
    ['phone_wait', 'wait', 'Wait until text appears/disappears, an app is in front, or the screen is quiet.', {expect: {...EXPECT_SCHEMA, required: true}}],
  ];
  for (const [tool, action, description, parameters] of single) text(tool, description, parameters, async (a, exec) => render(await runSteps(call, approve, sid(exec), checkSteps([stepFor(action, a)]), undefined, exec.signal, noApproval(sid(exec)))));
  text('phone_do_steps', 'Run 1-20 known actions in a row without a round-trip per step; each step: {action: tap|long_press|type|clear|scroll|swipe|back|key|open_app|wait, ref?, target?, x?, y?, text?, enter?, direction?, key?, app?, cold?, expect?}. Stops early on handoff or failed steps. Supply steps or script. In dual mode, goal asks the selected execution model to plan.',
    {steps: {type: 'array', items: STEP_SCHEMA}, script: {type:'string'}, goal: {type:'string'}, app_label: {type: 'string'}},
    async (a, exec) => {
      if ([a.steps,a.script,a.goal].filter(arg=>arg!==undefined).length!==1)throw Error('Supply one of steps, script or goal');
      let steps: Data[];
      if(a.goal!==undefined){
        const selected=ctx.mobilePolicy.options.get(sid(exec));
        if(selected?.phoneAdapter!=='dual'||!selected.phoneExecutor?.provider||!selected.phoneExecutor.model)throw Error('请先启用双模型并选择执行模型');
        const view=await call('phone',{action:'observe',sessionId:sid(exec),full:true},exec.signal);
        if(view.ok===false||view.secure||view.needs_user||view.chooser)throw Error('当前画面需要用户处理');
        steps=checkSteps(await askPhoneExecutor(ctx,String(a.goal),render(view),selected.phoneExecutor,exec.signal));
      } else steps=a.script === undefined ? checkSteps(a.steps) : parseStepScript(a.script);
      return render(await runSteps(call, approve, sid(exec), steps, a.app_label ? String(a.app_label) : undefined, exec.signal, noApproval(sid(exec))));
    });

  // WP-4 (B-1): query / extract / find / collect loop on the phone and return once (read.ts validates first).
  for (const t of READ_TOOLS) text(t.name, t.description, t.parameters, (a, exec) => phone(t.action, (({action: _, ...rest}) => rest)(readArgs(t.action, a)), exec));

  ctx.tools.register(defineTool({name: 'phone_screenshot', description: 'Picture of the agent display (requires an image-capable model). Secure screens cannot be captured.', parameters: {} as any,
    output: {schema: {type: 'string'}, render: (_, value) => [{type: 'image', attachment: JSON.parse(String(value)) as ImageAttachmentRef}]},
    async execute(_, exec) {
      const mode = ctx.mobilePolicy.options.get(sid(exec))?.phoneAdapter;
      if (mode === 'semantic' || mode === 'structured') throw Error('当前虚拟屏模式只传文字，请使用 phone_observe');
      const route = exec.agent?.session.requestHeader()?.config; const provider = route?.provider ?? exec.agent?.options.provider; const model = route?.model ?? exec.agent?.options.model;
      if (!provider || !model || !(await ctx.llm.resolveModelInfo(provider, model, exec.signal)).inputModalities?.includes('image')) throw new Error('Current model does not declare image input; use phone_observe');
      const image = await call('phone', {action: 'screenshot', sessionId: sid(exec)}, exec.signal);
      if (image.ok === false) throw new Error(phoneError({error: 'screenshot failed', ...image}));
      return JSON.stringify(await ctx.attachments.saveImage({data: Buffer.from(String(image.data), 'base64'), mediaType: 'image/jpeg', name: 'phone-screen.jpg'}));
    },
  }));

  ctx.tools.register(defineTool({
    name:'phone_view',
    description:'Observe the virtual screen with semantic text. mode=semantic sends zero images; auto adds a compact image only for sparse screens when the selected model declares image input; visual requests an image if supported. Secure and handoff screens never attach an image.',
    parameters:{mode:{type:'string',enum:['semantic','auto','visual']},full:{type:'boolean'}},
    output:{
      schema:{type:'object',additionalProperties:false,properties:{text:{type:'string',required:true},image:{type:'string'}}},
      render:(_,result)=>[{type:'text',text:result.text ?? ''},...(result.image?[{type:'image' as const,attachment:JSON.parse(result.image) as ImageAttachmentRef}]:[])],
    },
    async execute(args,exec){
      const view=await call('phone',{action:'observe',sessionId:sid(exec),full:args.full===true},exec.signal);
      if(view.ok===false)throw Error(phoneError(view));
      const text=render(view);
      const adapter=ctx.mobilePolicy.options.get(sid(exec))?.phoneAdapter;
      const mode=adapter==='semantic'||adapter==='structured'?'semantic':args.mode??(adapter==='visual'?'visual':'auto');
      if(mode==='semantic'||view.secure||view.needs_user||view.chooser||(mode==='auto'&&Number(view.actionable_nodes)>2&&!(Number(view.unchanged_actions)>=2)))return {text};
      const route=exec.agent?.session.requestHeader()?.config;
      const provider=route?.provider??exec.agent?.options.provider;
      const model=route?.model??exec.agent?.options.model;
      if(!provider||!model||!(await ctx.llm.resolveModelInfo(provider,model,exec.signal)).inputModalities?.includes('image'))return {text};
      const frame=await call('phone',{action:'screenshot',sessionId:sid(exec),marked:true},exec.signal);
      if(frame.ok===false||typeof frame.data!=='string')return {text};
      const image=await ctx.attachments.saveImage({data:Buffer.from(frame.data,'base64'),mediaType:'image/jpeg',name:'virtual-screen.jpg'});
      return {text,image:JSON.stringify(image)};
    },
  }));

  // Registration order: the no-approval note first so 'hoshino-phone' stays the plugin's last (main) context; `order` decides placement.
  ctx.systemPrompt.context({name: 'hoshino-phone-no-approval', order: 521, required: false, text: () => { const id = ctx.agents.currentInitiator()?.id; return id && noApproval(id) ? NO_APPROVAL_PHONE_PROMPT : ''; }});
  ctx.systemPrompt.context({name: 'hoshino-phone', order: 520, required: false, text: () => PHONE_PROMPT});
}
