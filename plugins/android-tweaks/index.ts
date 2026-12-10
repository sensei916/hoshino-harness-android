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
export const SETTINGS=['wifi','bluetooth','mobile_data','airplane','location','nfc','dnd','dark_mode','brightness','auto_brightness','volume_media','volume_ring','volume_alarm','rotation','screen_timeout','battery_saver','density','size','animation','show_touches','stay_awake_charging','lock_screen','refresh_rate'] as const;
export const PERMISSIONS=['camera','microphone','location','contacts','sms','phone','storage','notifications','overlay','calendar','body_sensors','nearby_devices','install_apps'] as const;

type Data=Record<string,unknown>;
const out=(v:unknown)=>JSON.stringify(v);

export function apply(ctx:Context):void {
  const call=async(op:string,args:Data,exec:{agent?:{id?:string};signal:AbortSignal})=>out(await ctx.androidBridge.call('tweaks',{...args,op,sessionId:exec.agent?.id??''},exec.signal));
  const tool=(name:string,description:string,parameters:Data,op:string)=>ctx.tools.register(defineTool({
    name,description,parameters:parameters as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>call(op,args,exec)) as any,
  }));
  const apps={type:'array',items:{type:'string'},required:true,description:'App names as the user says them (微信, 抖音) or package names; one or more.'};

  // dsh-tools implicitly emits an open root for the property-map DSL. Close the same
  // object used by defineTool's execution validator, not just its provider projection.
  const preview=defineTool({
    name:'phone_app_configure_preview',
    description:'Read permission states for one owner-selected app/profile.',
    parameters:{
      packageName:{type:'string',required:true,description:'Exact package, max 255; dotted ASCII identifiers starting with letters.'},
      profile:{type:'string',required:true,enum:['mt_workspace','developer_tools','accessibility_helper']}
    },
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:async({packageName,profile},exec)=>{
      if(packageName.length>255 || !/^[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+$/.test(packageName) || packageName.trim()!==packageName)
        throw new TypeError('Invalid exact Android package name');
      return call('app_configure_preview',{packageName,profile},exec);
    }
  });
  preview.parameters.additionalProperties=false;
  ctx.tools.register(preview);
  const audit=defineTool({
    name:'phone_device_security_audit',
    description:'Compare the reported patch with an offline Android bulletin.',
    parameters:{scope:{type:'string',required:true,enum:['patch_status']}},
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:async({scope},exec)=>call('device_security_audit',{scope},exec)
  });
  audit.parameters.additionalProperties=false;
  ctx.tools.register(audit);
  tool('phone_apps','List or search apps installed on the phone with their state (frozen, suspended, system, uninstalled-but-restorable, in the auto-freeze list). Use before phone_tweak when unsure of the exact app. Read-only.',
    {query:{type:'string',description:'Name or package fragment; empty lists all.'},filter:{type:'string',enum:['all','user','system','frozen','suspended','removed','auto_freeze']},limit:{type:'number'}},'apps');

  tool('phone_device_status','Read battery, storage, memory, display, connectivity and Android system-channel status.',
    {},'status');

  tool('phone_tweak','Manage apps: freeze, unfreeze, suspend, stop, set background limits, change permission, or manage auto-freeze. Restorable batches save a local snapshot. Critical packages are protected. Use phone_apps to resolve names.',
    {action:{type:'string',enum:[...APP_ACTIONS],required:true},apps:{type:'array',items:{type:'string'},description:'App names (微信, 抖音) or package names; not needed for freeze_auto_list.'},permission:{type:'string',enum:[...PERMISSIONS]}},'app');

  tool('phone_package_control','Read/set selected AppOps or Doze exemption, restore last app batch, or open the system share sheet for an APK backup.',
    {action:{type:'string',enum:['app_op','doze','restore','backup'],required:true},
      package:{type:'string'},access:{type:'string',enum:['clipboard_read','location_background','notifications','activity_recognition','body_sensors','run_background']},
      value:{type:'string',enum:['allow','ignore','deny','foreground','default']}},'package_control');

  tool('phone_tweak_destructive','Irreversible app operations, each asked to the user separately: clear_data (wipes all of an app\'s data, logins and chats) or uninstall (for the current user; system apps restorable with phone_tweak reinstall). Only when the user explicitly asked.',
    {action:{type:'string',enum:[...DESTRUCTIVE_ACTIONS],required:true},apps},'app_destructive');

  tool('phone_setting','Set an Android setting. Switches use on/off; DND off/priority/alarms/silence; dark_mode on/off/auto; brightness and volume percent; timeout seconds; animation multiplier; refresh_rate Hz or reset. Density (160–640) and size (WIDTHxHEIGHT) revert after 15 seconds unless confirmed on the phone.',
    {setting:{type:'string',enum:[...SETTINGS],required:true},value:{type:'string'}},'setting');

  tool('phone_firewall','List or save local app firewall rules. The user enables VPN on the device.',
    {action:{type:'string',enum:['list','save'],required:true},package:{type:'string'},wifi:{type:'boolean'},mobile:{type:'boolean'},dark:{type:'boolean'}},'firewall');
  tool('phone_tuning_profile','Apply or restore display settings. Compile a selected app with ART.',
    {action:{type:'string',enum:['list','apply','restore','compile'],required:true},profile:{type:'string'},package:{type:'string'}},'tuning_profile');
  tool('phone_component_control','Inspect or change an installed app component. Preview the target before changing it; restore uses its saved state.',
    {action:{type:'string',enum:['list','inspect','enable','disable','default','restore'],required:true},
      package:{type:'string'},component:{type:'string'},offset:{type:'integer'}},'component_control');

  const kcall=(op:string)=>async(args:Data,exec:any)=>out(await ctx.androidBridge.call('app-knowledge',{...args,op,sessionId:exec.agent?.id??''},exec.signal));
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

  const ncall=(op:string)=>async(args:Data,exec:any)=>out(await ctx.androidBridge.call('notifications',{...args,op,sessionId:exec.agent?.id??''},exec.signal));
  const ntool=(name:string,description:string,parameters:Data,op:string)=>ctx.tools.register(defineTool({
    name,description,parameters:parameters as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:ncall(op) as any,
  }));
  ntool('phone_notifications','Read the phone\'s current notifications (read-only). Returns key, app, title, text, age_min, action button names, can_reply, and a detected verification `code` if any. Use app / query to narrow. include_ongoing=true also shows persistent ones (music, downloads). First call may say permission missing: then call phone_notification_act op=grant.',
    {app:{type:'string'},query:{type:'string'},include_ongoing:{type:'boolean'},limit:{type:'number'}},'list');
  ctx.tools.register(defineTool({
    name:'phone_notification_act',
    description:'Use keys from phone_notifications. Dismiss targets a key, an app, or all dismissible notifications. Action uses the button title. Reply sends a real message; require a user request.',
    parameters:{op:{type:'string',enum:['grant','status','dismiss','open','action','reply'],required:true},key:{type:'string'},app:{type:'string'},title:{type:'string'},text:{type:'string'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('notifications',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));

  ctx.tools.register(defineTool({
    name:'phone_intent',
    description:'Android actions. Dial opens the dialer. SMS, email and calendar open drafts. Use HH:MM for alarms and seconds or minutes for timers.',
    parameters:{op:{type:'string',enum:['open_url','dial','sms','email','map','navigate','alarm','timer','calendar_event','share','settings','list_settings','app_info','camera','copy','intent'],required:true},
      url:{type:'string'},number:{type:'string'},to:{type:'string'},subject:{type:'string'},text:{type:'string'},query:{type:'string'},destination:{type:'string'},time:{type:'string'},label:{type:'string'},
      seconds:{type:'number'},minutes:{type:'number'},title:{type:'string'},start_ms:{type:'number'},end_ms:{type:'number'},location:{type:'string'},description:{type:'string'},page:{type:'string'},
      package:{type:'string'},mode:{type:'string'},action:{type:'string'},data:{type:'string'},type:{type:'string'},extras:{type:'object',additionalProperties:true}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('intents',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
  ctx.tools.register(defineTool({
    name:'phone_data',
    description:'Read contacts, calls, SMS, calendar or app usage. Add contacts or primary-calendar events. Status checks permissions; grant uses wireless debugging. Timestamps are epoch milliseconds.',
    parameters:{op:{type:'string',enum:['contacts','contact_add','calls','sms','calendar','calendar_add','status','grant','usage'],required:true},
      query:{type:'string'},name:{type:'string'},number:{type:'string'},type:{type:'string'},box:{type:'string'},address:{type:'string'},code:{type:'boolean'},
      since_ms:{type:'number'},from_ms:{type:'number'},to_ms:{type:'number'},limit:{type:'number'},days:{type:'number'},title:{type:'string'},start_ms:{type:'number'},end_ms:{type:'number'},
      location:{type:'string'},description:{type:'string'},remind_minutes:{type:'number'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('data',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
  ctx.tools.register(defineTool({
    name:'phone_media',
    description:'Control media on the phone. now_playing/sessions read any app\'s current track (needs notification access). play/pause/toggle/next/prev/stop/seek (position_ms or delta_ms)/volume_app (percent) act on the playing session or on package. torch on/off, vibrate (ms or pattern, max 5s total), speak reads text aloud with the local TTS engine.',
    parameters:{op:{type:'string',enum:['now_playing','sessions','play','pause','toggle','next','prev','stop','seek','volume_app','torch','vibrate','speak'],required:true},
      package:{type:'string'},position_ms:{type:'number'},delta_ms:{type:'number'},percent:{type:'number'},on:{type:'boolean'},ms:{type:'number'},pattern:{type:'array',items:{type:'number'}},text:{type:'string'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('media',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
  ctx.tools.register(defineTool({
    name:'phone_location',
    description:'Where the phone is and what its sensors say. locate = fresh GPS/network fix (falls back to last known) with accuracy and address; geocode (address) and reverse (lat, lon) use the system Geocoder; distance gives straight-line meters and bearing from the current position (or lat/lon) to to_lat/to_lon; sensor reads one value of light, pressure, proximity, steps, temperature, humidity, accelerometer, gyroscope, magnetic or heading (compass); sensors lists them; status shows permissions; grant asks for all via wireless debugging. Missing permissions are granted automatically when possible.',
    parameters:{op:{type:'string',enum:['status','locate','geocode','reverse','distance','sensors','sensor','grant'],required:true},
      address:{type:'string'},lat:{type:'number'},lon:{type:'number'},to_lat:{type:'number'},to_lon:{type:'number'},sensor:{type:'string'},timeout_ms:{type:'number'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('location',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
}
