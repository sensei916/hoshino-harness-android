import { defineTool } from '@deepseek-ai/dsh-tools';
import type { Context } from '../../node-host/src/platform.js';

/**
 * m2.15 玩机工具（Agent 可直接调用）：应用冻结 / 解冻 / 挂起 / 禁止后台 / 权限、系统开关（Wi-Fi、蓝牙、数据、飞行、定位、
 * 勿扰、深色、亮度、音量、旋转、省电、DPI、动画…）、设备状态。命令在 Android 侧以 shell uid（Shizuku 或内置无线调试助手，
 * 已 root 且用户开启时用 root）执行；关键系统组件由 Android 侧一律拒绝。
 * phone_apps / phone_device_status 只读；phone_tweak / phone_setting 共用 phone_* 的会话审批；phone_tweak_destructive
 * （清数据、卸载）每次都单独审批（无审批模式除外）。
 */
export const name='android-tweaks';
export const inject=['tools','androidBridge'];

export const APP_ACTIONS=['freeze','unfreeze','suspend','unsuspend','force_stop','restrict_background','allow_background','revoke_notifications','clear_cache','reinstall','launch','grant_permission','revoke_permission','auto_freeze_add','auto_freeze_remove','freeze_auto_list'] as const;
export const DESTRUCTIVE_ACTIONS=['clear_data','uninstall'] as const;
export const SETTINGS=['wifi','bluetooth','mobile_data','airplane','location','nfc','dnd','dark_mode','brightness','auto_brightness','volume_media','volume_ring','volume_alarm','rotation','screen_timeout','battery_saver','density','animation','show_touches','stay_awake_charging','lock_screen','refresh_rate'] as const;
export const PERMISSIONS=['camera','microphone','location','contacts','sms','phone','storage','notifications','overlay','calendar','body_sensors','nearby_devices','install_apps'] as const;

type Data=Record<string,unknown>;
const out=(v:unknown)=>JSON.stringify(v);

export function apply(ctx:Context):void {
  const call=async(op:string,args:Data,exec:{agent?:{id?:string};signal:AbortSignal})=>out(await ctx.androidBridge.call('tweaks',{op,sessionId:exec.agent?.id??'',...args},exec.signal));
  const tool=(name:string,description:string,parameters:Data,op:string)=>ctx.tools.register(defineTool({
    name,description,parameters:parameters as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>call(op,args,exec)) as any,
  }));
  const apps={type:'array',items:{type:'string'},required:true,description:'App names as the user says them (微信, 抖音) or package names; one or more.'};

  tool('phone_apps','List or search apps installed on the phone with their state (frozen, suspended, system, uninstalled-but-restorable, in the auto-freeze list). Use before phone_tweak when unsure of the exact app. Read-only.',
    {query:{type:'string',description:'Name or package fragment; empty lists all.'},filter:{type:'string',enum:['all','user','system','frozen','suspended','removed','auto_freeze']},limit:{type:'number'}},'apps');

  tool('phone_device_status','Read phone status: battery level/temperature/charging, storage free, memory, screen brightness, volume, Wi-Fi/Bluetooth/mobile data/airplane/location/DND/dark mode states, DPI, Android version, system channel (Shizuku / built-in helper / root). Read-only.',
    {},'status');

  tool('phone_tweak','Manage apps on the user\'s phone without root: freeze (disable, icon disappears, data kept), unfreeze, suspend/unsuspend (greyed icon), force_stop, restrict_background/allow_background, revoke_notifications, clear_cache, reinstall (restore an app uninstalled for this user), launch (unfreeze if needed and open it on the user\'s screen), grant_permission/revoke_permission (permission: camera, microphone, location, contacts, sms, phone, storage, notifications, overlay, calendar, body_sensors, nearby_devices, install_apps), auto_freeze_add/auto_freeze_remove (the list frozen on screen-off), freeze_auto_list (freeze everything in that list now). Several apps at once. Critical system components (system UI, settings, launcher, keyboard, Hoshino) are always refused.',
    {action:{type:'string',enum:[...APP_ACTIONS],required:true},apps:{type:'array',items:{type:'string'},description:'App names (微信, 抖音) or package names; not needed for freeze_auto_list.'},permission:{type:'string',enum:[...PERMISSIONS]}},'app');

  tool('phone_tweak_destructive','Irreversible app operations, each asked to the user separately: clear_data (wipes all of an app\'s data, logins and chats) or uninstall (for the current user; system apps restorable with phone_tweak reinstall). Only when the user explicitly asked.',
    {action:{type:'string',enum:[...DESTRUCTIVE_ACTIONS],required:true},apps},'app_destructive');

  tool('phone_setting','Change a phone system setting without root. setting: wifi/bluetooth/mobile_data/airplane/location/nfc/hotspot/battery_saver/auto_brightness/rotation/show_touches/stay_awake_charging value on|off; dnd value off|priority|alarms|silence; dark_mode value on|off|auto; brightness 0-100 (percent); volume_media/volume_ring/volume_alarm 0-100 (percent); screen_timeout seconds; density dpi number or "reset"; animation 0|0.5|1|1.5; refresh_rate 60|90|120|max|reset (if the device supports it); lock_screen (no value) turns the screen off.',
    {setting:{type:'string',enum:[...SETTINGS],required:true},value:{type:'string'}},'setting');

  const kcall=(op:string)=>async(args:Data,exec:any)=>out(await ctx.androidBridge.call('app-knowledge',{op,sessionId:exec.agent?.id??'',...args},exec.signal));
  const ktool=(name:string,description:string,parameters:Data,op:string)=>ctx.tools.register(defineTool({
    name,description,parameters:parameters as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:kcall(op) as any,
  }));
  ktool('phone_app_note_get','App knowledge base (self-learned). BEFORE operating an app on the phone, call this with the app name to read what worked and what failed last time (shortcuts, exact button names, login/captcha pitfalls) and follow it instead of exploring. Empty app lists apps that have notes. Read-only.',
    {app:{type:'string'}},'app_notes_get');
  ktool('phone_app_note_save','After finishing or failing a task in an app, save ONE short reusable lesson (<=300 chars) for next time: kind howto (a path that worked, e.g. "搜索框在首页顶部，点后输入直接回车") or pitfall (what failed / what to avoid). Do not store personal data, passwords or message content.',
    {app:{type:'string',required:true},kind:{type:'string',enum:['howto','pitfall'],required:true},text:{type:'string',required:true}},'app_notes_save');
  ktool('phone_app_note_forget','Delete notes of an app: those containing `match`, or all of the app\'s notes if match is empty. Use when a note is outdated or the user asks to forget.',
    {app:{type:'string',required:true},match:{type:'string'}},'app_notes_forget');

  const ncall=(op:string)=>async(args:Data,exec:any)=>out(await ctx.androidBridge.call('notifications',{op,sessionId:exec.agent?.id??'',...args},exec.signal));
  const ntool=(name:string,description:string,parameters:Data,op:string)=>ctx.tools.register(defineTool({
    name,description,parameters:parameters as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:ncall(op) as any,
  }));
  ntool('phone_notifications','Read the phone\'s current notifications (read-only). Returns key, app, title, text, age_min, action button names, can_reply, and a detected verification `code` if any. Use app / query to narrow. include_ongoing=true also shows persistent ones (music, downloads). First call may say permission missing: then call phone_notification_act op=grant.',
    {app:{type:'string'},query:{type:'string'},include_ongoing:{type:'boolean'},limit:{type:'number'}},'list');
  ctx.tools.register(defineTool({
    name:'phone_notification_act',
    description:'Act on notifications. op=grant (auto-enable notification access via the system channel), status, dismiss (key=<one> | app=<all of that app> | neither = all clearable; ongoing ones never), open (key: tap the notification), action (key + title of the button, e.g. "标记已读"), reply (key + text: inline reply, e.g. WeChat/SMS). Get keys from phone_notifications first. Reply sends a real message: only when the user asked.',
    parameters:{op:{type:'string',enum:['grant','status','dismiss','open','action','reply'],required:true},key:{type:'string'},app:{type:'string'},title:{type:'string'},text:{type:'string'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('notifications',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));

  ctx.tools.register(defineTool({
    name:'phone_intent',
    description:'Do things through Android system actions, without driving the UI: open_url (url, optional package), dial (number; opens dialer, does not call), sms (number, text: opens a draft), email (to, subject, text: draft), map (query), navigate (destination), alarm (time "HH:MM", label; set silently), timer (seconds or minutes, label), calendar_event (title, start_ms, end_ms, location, description: opens the prefilled event), share (text: system share sheet), settings (page: wifi, bluetooth, display, sound, battery, location, apps, notifications, accessibility, developer, vpn, overlay, battery_optimization, default_apps, input, ... ; op=list_settings lists all), app_info (package: app details page), camera (mode photo|video), copy (text: put on the clipboard), intent (raw: action, data, package, type, extras{}). Faster and more reliable than tapping through an app. Drafts are never sent: the user taps send.',
    parameters:{op:{type:'string',enum:['open_url','dial','sms','email','map','navigate','alarm','timer','calendar_event','share','settings','list_settings','app_info','camera','copy','intent'],required:true},
      url:{type:'string'},number:{type:'string'},to:{type:'string'},subject:{type:'string'},text:{type:'string'},query:{type:'string'},destination:{type:'string'},time:{type:'string'},label:{type:'string'},
      seconds:{type:'number'},minutes:{type:'number'},title:{type:'string'},start_ms:{type:'number'},end_ms:{type:'number'},location:{type:'string'},description:{type:'string'},page:{type:'string'},
      package:{type:'string'},mode:{type:'string'},action:{type:'string'},data:{type:'string'},type:{type:'string'},extras:{type:'object',additionalProperties:true}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('intents',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
  ctx.tools.register(defineTool({
    name:'phone_data',
    description:'Read and write the phone owner\'s personal data directly (no UI): contacts (query: name or number), contact_add (name, number), calls (call log; type missed|incoming|outgoing|rejected, number, since_ms, limit), sms (read-only; box inbox|sent|all, address, query, since_ms, limit; code=true returns the newest verification code), calendar (events between from_ms and to_ms, default next 7 days), calendar_add (title, start_ms, end_ms, location, description, remind_minutes: writes silently to the primary calendar), usage (foreground duration over the last 1 to 7 days, requires the phone owner to grant Usage access), status (which permissions are granted), grant (try to grant all via wireless debugging). Missing permissions are granted automatically when pairing is set up. Times are epoch milliseconds. Never send or delete anything with this tool.',
    parameters:{op:{type:'string',enum:['contacts','contact_add','calls','sms','calendar','calendar_add','status','grant','usage'],required:true},
      query:{type:'string'},name:{type:'string'},number:{type:'string'},type:{type:'string'},box:{type:'string'},address:{type:'string'},code:{type:'boolean'},
      since_ms:{type:'number'},from_ms:{type:'number'},to_ms:{type:'number'},limit:{type:'number'},days:{type:'number'},title:{type:'string'},start_ms:{type:'number'},end_ms:{type:'number'},
      location:{type:'string'},description:{type:'string'},remind_minutes:{type:'number'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('data',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
}
