import type {} from '../hoshino-delivery-gate/index.js';
import {liveTools} from './live-stream.js';
import { defineTool } from '@deepseek-ai/dsh-tools';
import type { ImageAttachmentRef } from '@deepseek-ai/dsh-attachment';
import type { Context } from '../../node-host/src/platform.js';
import type {} from '../android-policy/index.js';
import {askPhoneExecutor,registerTextPhoneAdapter} from './model-adapter.js';
import { READ_TOOLS, readArgs } from './read.js';
import { checkSteps, parseStepScript, phoneError, phoneStatusText, render, runSteps, repeatMoving, stepFor, withUnlockWait, PHONE_PROMPT, NO_APPROVAL_PHONE_PROMPT, type Data } from './steps.js';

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

const target = {ref: {type: 'string'}, target: {type: 'string'}, x: {type: 'number'}, y: {type: 'number'}};
const tapTarget = {...target, resource_id: {type: 'string'}};
/**
 * dsh-tools rejects an object schema without an explicit additionalProperties (JsonSchemaError at defineTool). Before m2.9
 * `expect` and the phone_do_steps items had none, so apply() threw, the optional android-phone entry "did not activate"
 * and NO phone_* tool reached any session (only a startup warning on stderr). Keep these schemas strict and tested
 * (node-host/test/m29-phone-tools.test.mjs boots the kernel and checks the tool list the model receives).
 * 287: keep nested property descriptions minimal because EXPECT_SCHEMA and target repeat across 10+ phone tools.
 */
export const EXPECT_SCHEMA = {type: 'object', additionalProperties: false, description: '等待条件：text/gone/app/quiet/timeout_ms',
  properties: {text: {type: 'string'}, gone: {type: 'string'}, app: {type: 'string'}, quiet: {type: 'boolean'}, timeout_ms: {type: 'number'}}};
export const STEP_SCHEMA = {type: 'object', additionalProperties: false, properties: {
  action: {type: 'string', enum: ['tap', 'long_press', 'type', 'clear', 'scroll', 'swipe', 'back', 'key', 'open_app', 'wait']},
  resource_id: {type:'string'}, ref: {type: 'string'}, target: {type: 'string'}, x: {type: 'number'}, y: {type: 'number'}, x2: {type: 'number'}, y2: {type: 'number'}, duration_ms: {type: 'number'},
  text: {type: 'string'}, enter: {type: 'boolean'}, direction: {type: 'string'}, key: {type: 'string'}, app: {type: 'string'}, cold: {type: 'boolean'}, expect: EXPECT_SCHEMA}};
const expect = {expect: EXPECT_SCHEMA};
const PHONE_INTENT_RE = /虚拟屏|玩机|手机|应用权限|自动化|工作流|\b(?:phone|android|mcp|automate|workflow)\b|(?:打开|启动|切到|切换到|进入|去|用|在)\s*(?:微信|QQ|抖音|淘宝|支付宝|小红书|微博|B站|哔哩哔哩|美团|饿了么|京东|拼多多|钉钉|飞书|高德|百度地图|网易云|知乎|快手|豆瓣|咸鱼|闲鱼|携程|12306|设置|相册|短信|电话|日历|闹钟|时钟|通讯录|应用|App\b)|(?:发微信|发短信|发消息|回消息|打电话|点外卖|刷视频|截屏|截图|点一下|点击屏幕|滑动屏幕)|\b(?:open|launch)\s+(?:wechat|tiktok|douyin|taobao|alipay|settings|app)\b/i;

export async function phoneImageInput(ctx: Context, exec: any, requireDeclaration = false): Promise<boolean> {
  // The B executor, including pure B, consumes the image independently of the local DSH model.
  if (!requireDeclaration && ctx.get?.('hoshinoUnified')?.sessions?.current(exec.agent?.id)?.driver === 'B') return true;
  const route = exec.agent?.session?.requestHeader?.()?.config;
  const provider = route?.provider ?? exec.agent?.options?.provider;
  const model = route?.model ?? exec.agent?.options?.model;
  return !!(provider && model && (await ctx.llm.resolveModelInfo(provider, model, exec.signal)).inputModalities?.includes('image'));
}

export function apply(ctx: Context): void {
  registerTextPhoneAdapter(ctx);
  // m2.10: steps / find / collect wait for unlock on Android; re-call transparently while it answers waiting_unlock.
  const call = withUnlockWait((method: string, body: Data, signal?: AbortSignal) => {
    if (body.dispatch_id && body.action !== 'stop') {
      ctx.get?.('hoshinoUnified')?.sessions?.trackDispatch(body.sessionId, body.dispatch_id);
    }
    return ctx.androidBridge.call<Data>(method, body, signal);
  });
  const approve = (action: Data, signal?: AbortSignal) => ctx.androidBridge.call<{approved: boolean; remember?: boolean}>('approve', action, signal);
  const sid = (exec: {agent?: {id: string}}) => exec.agent?.id ?? '';
  // 286/m2.9.2: hoshino-m2 owns the approval policy (default `none`); fall back to true only when mobileM2 reports noApproval.
  const noApproval = (id: string): boolean => { try { return (ctx as any).get?.('mobileM2')?.noApproval?.(id) === true; } catch { return false; } };
  const phone = async (action: string, args: Data, exec: {agent?: {id: string}; signal: AbortSignal}) => {
    const r = await call('phone', {action, sessionId: sid(exec), ...args}, exec.signal);
    if (r.ok === false && r.error && action !== 'handoff') throw new Error(phoneError(r));
    return render(r);
  };
  const text = (name: string, description: string, parameters: Data, run: (args: Data, exec: any) => Promise<string>, concurrencySafe = false) =>
    ctx.tools.register(defineTool({name, description, parameters: parameters as any, ...(concurrencySafe ? {isConcurrencySafe: () => true} : {}), output: {schema: {type: 'string'}, render: (_, value) => [{type: 'text', text: value}]}, execute: run as any}));

  const live=liveTools(ctx,call,approve,noApproval,text,phoneImageInput);
  text('phone_status', 'Phone readiness and diagnosis (helper, accessibility, OCR, SDK, lock, step P50/P90) with setup steps.', {}, async (_, exec) => {
    const r = await call('phone', {action: 'diagnose', sessionId: sid(exec)}, exec.signal);
    if (r.ok === false && r.error) throw new Error(phoneError(r));
    return phoneStatusText(r);
  }, true);
  text('phone_annotate', 'Highlight a ref, target, or 0..999 point on the virtual display (4s, no input).',
    {observation_id:{type:'string'},ref:{type:'string'},target:{type:'string'},x:{type:'number'},y:{type:'number'}},
    (a,exec) => phone('annotate',{
      ...(a.observation_id ? {observation_id:String(a.observation_id)} : {}),
      ...(a.ref ? {ref:String(a.ref)} : {}),
      ...(a.target ? {target:String(a.target)} : {}),
      ...(a.x !== undefined ? {x:Number(a.x)} : {}),
      ...(a.y !== undefined ? {y:Number(a.y)} : {}),
    },exec), true);
  text('phone_observe', 'Read the agent display: compressed elements with stable refs, or diff since last read. full=true for whole screen.', {full: {type: 'boolean'}}, (a, exec) => phone('observe', {full: a.full === true}, exec), true);
  text('phone_list_apps', 'List launcher apps (label and package).', {query: {type: 'string'}}, (a, exec) => phone('list_apps', {query: a.query ?? ''}, exec), true);
  text('phone_handoff', 'Hand the current app to the user when needed; waits for 处理好了 or 跳过.', {reason: {type: 'string', required: true}}, (a, exec) => phone('handoff', {reason: String(a.reason ?? '')}, exec));
  text('phone_finish', 'Release the agent display when done (restores muted apps).', {}, (_, exec) => phone('release', {}, exec));

  const single: Array<[string, string, string, Data]> = [
    ['phone_tap', 'tap', 'Tap ref/target/resource_id or screen x,y 0..999.', {...tapTarget, ...expect}],
    ['phone_long_press', 'long_press', 'Hold ref/target/resource_id or screen x,y 0..999.', {...tapTarget, ...expect}],
    ['phone_type_text', 'type', 'Type text into ref/target/focused field (x,y taps first; enter=true submits).', {...target, text: {type: 'string', required: true}, enter: {type: 'boolean'}, ...expect}],
    ['phone_clear_text', 'clear', 'Clear a text field (ref/target/x,y or focused).', {...target}],
    ['phone_scroll', 'scroll', 'Scroll list (ref) or screen: direction up/down/left/right.', {...target, direction: {type: 'string', required: true}, ...expect}],
    ['phone_swipe', 'swipe', 'Swipe x,y→x2,y2 (0..999).', {x: {type: 'number', required: true}, y: {type: 'number', required: true}, x2: {type: 'number', required: true}, y2: {type: 'number', required: true}, duration_ms: {type: 'number'}, ...expect}],
    ['phone_back', 'back', 'Press Back on virtual screen.', {...expect}],
    ['phone_press_key', 'key', 'Press key: enter/tab/del/search/up/down/left/right/page_up/page_down/escape/move_home/move_end/space/forward_del/center/back.', {key: {type: 'string', required: true}, ...expect}],
    ['phone_launch_app', 'open_app', 'Open app by package or label on virtual screen (returns updated screen). cold=true restarts fresh.', {app: {type: 'string', required: true}, cold: {type: 'boolean'}, ...expect}],
    ['phone_wait', 'wait', 'Wait until text appears/disappears, app is in front, or screen is quiet.', {expect: {...EXPECT_SCHEMA, required: true}}],
  ];
  for (const [tool, action, description, parameters] of single) text(tool, description, parameters, async (a, exec) => render(await runSteps(call, approve, sid(exec), checkSteps([stepFor(action, a)]), undefined, exec.signal, undefined, noApproval(sid(exec)))));
  text('phone_do_steps', 'Batch 1..20 steps/script with expect → diff. Full-screen x,y 0..999. goal: dual executor.',
    {lane:{type:'number'},observation_id:{type:'string'}, steps: {type: 'array', items: STEP_SCHEMA}, script: {type:'string'}, goal: {type:'string'}, app_label: {type: 'string'}},
    async (a, exec) => {
      // The unified layer (hoshino-stability) already drops empty optionals; keep the tool itself honest without it too.
      const given = (v: unknown) => v !== undefined && v !== null && v !== '' && !(Array.isArray(v) && v.length === 0);
      const supplied = (['steps','script','goal'] as const).filter(k => given(a[k]));
      if (supplied.length !== 1) throw Error(supplied.length ? `Supply only one of steps, script or goal (got ${supplied.join(', ')})` : 'Supply one of steps, script or goal');
      let steps: Data[];
      let proof = given(a.observation_id) ? String(a.observation_id) : undefined;
      const bypass = noApproval(sid(exec));
      if(supplied[0]==='script' && /^(repeat_tap|reconcile|verify_next)\s/.test(a.script)){
        const sessions=ctx.get('hoshinoUnified')?.sessions;
        const owner=sessions?.current(sid(exec));
        if(!sessions||!owner)throw Error('未绑定会话');
        const command=JSON.parse(a.script.slice(a.script.indexOf(' ')+1));
        if(a.script.startsWith('verify_next ')){
          sessions.verifyNext(owner,command.id);
          return render({verify_next:command.id});
        }
        if(a.script.startsWith('reconcile ')){
          sessions.reconcile(owner,command.id,command.prefix);
          return render({reconciled:true,prefix:command.prefix});
        }
        if(!owner.moving||owner.driver==='291')throw Error('仅在用户明确要求连续点击移动目标时可用');
        return render(await repeatMoving(call,approve,sid(exec),command,owner.user,exec.signal,bypass,
          count=>sessions.checkpoint(owner,count)));
      }
      if(supplied[0]==='goal'){
        const selected=ctx.mobilePolicy.options.get(sid(exec));
        if(selected?.phoneAdapter!=='dual'||!selected.phoneExecutor?.provider||!selected.phoneExecutor.model)throw Error('请先启用双模型并选择执行模型');
        const view=await call('phone',{action:'observe',sessionId:sid(exec),full:true},exec.signal);
        if(view.ok===false||view.secure||(!bypass&&(view.needs_user||view.chooser)))throw Error('当前画面需要用户处理');
        proof = view.observation_id;
        steps=checkSteps(await askPhoneExecutor(ctx,String(a.goal),render(view),selected.phoneExecutor,exec.signal));
      } else steps=supplied[0]==='steps' ? checkSteps(a.steps) : parseStepScript(String(a.script));
      const send:typeof call=(m,b,s)=>call(m,{...b,...(a.lane!=null?{lane:a.lane}:{})},s);
      const gate=ctx.get?.('hoshinoDeliveryGate');
      const ticket=gate&&exec.agent?gate.begin(exec.agent):null;
      const result=await runSteps(send, approve, sid(exec), steps, given(a.app_label) ? String(a.app_label) : undefined, exec.signal, proof, bypass);
      if(gate&&ticket){
        const end=result.delivery;
        gate.record(ticket,'target_pkg_verified',end?.package===true&&steps.at(-1)?.expect?.app===result.app,'末步前台包名核验');
        gate.record(ticket,'state_postcondition',end?.state===true&&result.completed===true&&!!result.observation_id,'末步 UI 断言与观测编号');
        gate.record(ticket,'audit_recorded',end?.audit===true,'本地脱敏记录已写入');
      }
      return render(live.remember(sid(exec),steps,result));
    });

  // WP-4 (B-1): query / extract / find / collect loop on the phone and return once (read.ts validates first).
  for (const t of READ_TOOLS) text(t.name, t.description, t.parameters, (a, exec) => phone(t.action, (({action: _, ...rest}) => rest)(readArgs(t.action, a)), exec), t.action === 'query' || t.action === 'extract');

  ctx.tools.register(defineTool({name: 'phone_screenshot', description: 'Picture of the agent display (requires an image-capable model). Secure screens cannot be captured.', parameters: {} as any,
    isConcurrencySafe: () => true,
    output: {schema: {type: 'string'}, render: (_, value) => [{type: 'image', attachment: JSON.parse(String(value)) as ImageAttachmentRef}]},
    async execute(_, exec) {
      const mode = ctx.mobilePolicy.options.get(sid(exec))?.phoneAdapter;
      if (mode === 'semantic' || mode === 'structured') throw Error('当前虚拟屏模式只传文字，请使用 phone_observe');
      if (!await phoneImageInput(ctx, exec)) throw new Error('Current model does not declare image input; use phone_observe');
      const image = await call('phone', {action: 'screenshot', sessionId: sid(exec), force: true}, exec.signal);
      if (image.ok === false) throw new Error(phoneError({error: 'screenshot failed', ...image}));
      return JSON.stringify(await ctx.attachments.saveImage({data: Buffer.from(String(image.data), 'base64'), mediaType: 'image/jpeg', name: 'phone-screen.jpg'}));
    },
  }));

  ctx.tools.register(defineTool({
    name:'phone_view',
    description:'Read virtual screen. Auto adds images on sparse screens. Crop rect_999 = full-screen [left,top,right,bottom].',
    parameters:{mode:{type:'string',enum:['semantic','auto','visual']},full:{type:'boolean'}},
    isConcurrencySafe: () => true,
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
      if(!await phoneImageInput(ctx,exec))return {text};
      const frame=await call('phone',{action:'screenshot',sessionId:sid(exec),marked:true,observation_id:view.observation_id,region_protocol:1,force:args.full===true},exec.signal);
      if(frame.ok===false)return {text};
      const visual = frame.visual_evidence;
      const evidence = visual && typeof visual === 'object' ? '\nvisual_evidence=' + JSON.stringify(visual) : '';
      if(frame.unchanged_image===true||typeof frame.data!=='string')return {text:text+evidence};
      const image=await ctx.attachments.saveImage({data:Buffer.from(frame.data,'base64'),mediaType:'image/jpeg',name:'virtual-screen.jpg'});
      return {text:text+evidence,image:JSON.stringify(image)};
    },
  }));

  // 287: main.ts boots system-prompt with includeRuntimeContext:false, which silently dropped required:false contexts!
  // Mark required:true and latch phone-active sessions ONLY at turn boundaries (step === 1 via agent/pre-step, before
  // dsh's refreshContext runs) so:
  //   1) Turn 1 Step 1 of a phone task ("打开微信...") ALWAYS receives PHONE_PROMPT + NO_APPROVAL_PHONE_PROMPT;
  //   2) Context NEVER flips mid-turn after a tool result (keeping prompt-cache prefix stable and avoiding a stray
  //      trailing user message after role:tool);
  //   3) Casual chats & non-UI diagnostic sessions add 0 tokens.
  const VIRTUAL_SCREEN_TOOLS = new Set([
    'phone_launch_app', 'phone_observe', 'phone_view', 'phone_do_steps', 'phone_tap', 'phone_long_press',
    'phone_type_text', 'phone_clear_text', 'phone_scroll', 'phone_swipe', 'phone_back', 'phone_press_key',
    'phone_wait', 'phone_screenshot', 'phone_query', 'phone_extract', 'phone_find', 'phone_collect',
    'phone_annotate', 'phone_handoff', 'phone_finish', 'phone_list_apps', 'phone_status',
  ]);
  const phoneActiveSessions = new Set<string>();
  const markPhoneActive = (id: string) => {
    phoneActiveSessions.delete(id);
    phoneActiveSessions.add(id);
    if (phoneActiveSessions.size > 128) phoneActiveSessions.delete(phoneActiveSessions.keys().next().value!);
  };
  ctx.on('agent/pre-step', (payload: any, next: () => Promise<any>) => {
    const id = payload?.agent?.id ? String(payload.agent.id) : '';
    if (id && payload?.step === 1) {
      const opts = ctx.mobilePolicy?.options?.get(id) as Data | undefined;
      const mode = String(opts?.mode ?? '');
      if (mode !== 'chat') {
        const incoming = Array.isArray(payload.messages)
          ? payload.messages.flatMap((m: any) => Array.isArray(m?.content) ? m.content.filter((b: any) => b?.type === 'text').map((b: any) => String(b.text ?? '')) : []).join(' ')
          : '';
        if (mode === 'eval-phone' || mode === 'phone' || PHONE_INTENT_RE.test(incoming)) {
          markPhoneActive(id);
        } else if (!phoneActiveSessions.has(id)) {
          const session = payload.agent?.session;
          if (session && typeof session.seq === 'number') {
            for (let i = session.seq - 1; i >= 0; i--) {
              const ev = session.eventAt(i);
              if (ev?.type === 'tool/call' && VIRTUAL_SCREEN_TOOLS.has(String(ev.data?.name ?? ''))) {
                markPhoneActive(id);
                break;
              }
            }
          }
        }
      }
    }
    return next();
  }, { prepend: true } as any);

  const phonePromptActive = (agent: any): boolean => {
    const id = agent?.id ? String(agent.id) : '';
    if (!id) return false;
    const opts = ctx.mobilePolicy?.options?.get(id) as Data | undefined;
    const mode = String(opts?.mode ?? '');
    if (mode === 'chat') return false;
    return mode === 'eval-phone' || mode === 'phone' || phoneActiveSessions.has(id);
  };
  // Registration order: no-approval note first so 'hoshino-phone' stays the plugin's last (main) context; `order` decides placement.
  ctx.systemPrompt.context({name: 'hoshino-phone-no-approval', order: 521, required: true, text: () => { const a = ctx.agents.currentInitiator?.(); return a?.id && phonePromptActive(a) && noApproval(a.id) ? NO_APPROVAL_PHONE_PROMPT : ''; }});
  ctx.systemPrompt.context({name: 'hoshino-phone', order: 520, required: true, text: () => { const a = ctx.agents.currentInitiator?.(); return a && phonePromptActive(a) ? PHONE_PROMPT : ''; }});
}
