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
  tool('phone_apps','只读查应用状态，可按名称、包名片段或状态筛选。操作前先核对应用。',
    {query:{type:'string',description:'名称或包名片段，可空。'},filter:{type:'string',enum:['all','user','system','frozen','suspended','removed','auto_freeze']},limit:{type:'number'}},'apps');

  tool('phone_device_status','查看电池、存储、内存、显示、连接与系统通道。',
    {},'status');

  tool('phone_tweak','管理应用、冻结、后台与权限。先用 phone_apps 查名。关键包受保护，可恢复的批次保存本地快照。',
    {action:{type:'string',enum:[...APP_ACTIONS],required:true},apps:{type:'array',items:{type:'string'},description:'应用名或包名，列清单时可空。'},permission:{type:'string',enum:[...PERMISSIONS]}},'app');

  tool('phone_package_control','查看或设置 AppOps/Doze，恢复上批操作或打开 APK 备份分享页。',
    {action:{type:'string',enum:['app_op','doze','restore','backup'],required:true},
      package:{type:'string'},access:{type:'string',enum:['clipboard_read','location_background','notifications','activity_recognition','body_sensors','run_background']},
      value:{type:'string',enum:['allow','ignore','deny','foreground','default']}},'package_control');

  tool('phone_tweak_destructive','仅限用户明确要求，逐个按策略处理。clear_data 清除登录、聊天等全部数据，uninstall 卸载当前用户的应用，系统应用可用 phone_tweak reinstall 恢复。',
    {action:{type:'string',enum:[...DESTRUCTIVE_ACTIONS],required:true},apps},'app_destructive');

  tool('phone_setting','开关 on/off，DND off/priority/alarms/silence，dark_mode on/off/auto，亮度音量用百分比，超时秒，动画倍数，刷新率 Hz/reset。密度160–640或分辨率 WIDTHxHEIGHT，如未在手机确认，15秒后回退。',
    {setting:{type:'string',enum:[...SETTINGS],required:true},value:{type:'string'}},'setting');

  tool('phone_firewall','查看或保存本机防火墙规则，VPN 须用户在手机启用。',
    {action:{type:'string',enum:['list','save'],required:true},package:{type:'string'},wifi:{type:'boolean'},mobile:{type:'boolean'},dark:{type:'boolean'}},'firewall');
  tool('phone_tuning_profile','应用或恢复显示配置，ART 编译指定应用。',
    {action:{type:'string',enum:['list','apply','restore','compile'],required:true},profile:{type:'string'},package:{type:'string'}},'tuning_profile');
  tool('phone_component_control','先预览组件，再更改，可恢复原状态。',
    {action:{type:'string',enum:['list','inspect','enable','disable','default','restore'],required:true},
      package:{type:'string'},component:{type:'string'},offset:{type:'integer'}},'component_control');

  const kcall=(op:string)=>async(args:Data,exec:any)=>out(await ctx.androidBridge.call('app-knowledge',{...args,op,sessionId:exec.agent?.id??''},exec.signal));
  const ktool=(name:string,description:string,parameters:Data,op:string)=>ctx.tools.register(defineTool({
    name,description,parameters:parameters as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:kcall(op) as any,
  }));
  ktool('phone_app_note_get','操作前按应用名只读查阅已验证的路径、按钮和注意事项，优先复用。空名称列出有记录的应用。',
    {app:{type:'string'}},'app_notes_get');
  ktool('phone_app_note_save','完成或失败后只记一条可复用路径 howto 或教训 pitfall，最多300字。严禁个人信息、口令和消息内容。',
    {app:{type:'string',required:true},kind:{type:'string',enum:['howto','pitfall'],required:true},text:{type:'string',required:true}},'app_notes_save');
  ktool('phone_app_note_forget','按用户要求或清理过时笔记。删除应用下含 match 的记录，留空删除该应用全部笔记。',
    {app:{type:'string',required:true},match:{type:'string'}},'app_notes_forget');

  const ncall=(op:string)=>async(args:Data,exec:any)=>out(await ctx.androidBridge.call('notifications',{...args,op,sessionId:exec.agent?.id??''},exec.signal));
  const ntool=(name:string,description:string,parameters:Data,op:string)=>ctx.tools.register(defineTool({
    name,description,parameters:parameters as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:ncall(op) as any,
  }));
  ntool('phone_notifications','只读查询通知及可用操作。按 app/query 筛选，include_ongoing 含常驻通知。缺权限时用 phone_notification_act 的 grant。',
    {app:{type:'string'},query:{type:'string'},include_ongoing:{type:'boolean'},limit:{type:'number'}},'list');
  ctx.tools.register(defineTool({
    name:'phone_notification_act',
    description:'先查通知取 key。按键名操作，可单条、按应用或全部清除。回复会真发消息，仅限用户明确要求。',
    parameters:{op:{type:'string',enum:['grant','status','dismiss','open','action','reply'],required:true},key:{type:'string'},app:{type:'string'},title:{type:'string'},text:{type:'string'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('notifications',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));

  ctx.tools.register(defineTool({
    name:'phone_intent',
    description:'打开拨号或短信、邮件、日历草稿。闹钟 HH:MM，计时器秒或分钟。',
    parameters:{op:{type:'string',enum:['open_url','dial','sms','email','map','navigate','alarm','timer','calendar_event','share','settings','list_settings','app_info','camera','copy','intent'],required:true},
      url:{type:'string'},number:{type:'string'},to:{type:'string'},subject:{type:'string'},text:{type:'string'},query:{type:'string'},destination:{type:'string'},time:{type:'string'},label:{type:'string'},
      seconds:{type:'number'},minutes:{type:'number'},title:{type:'string'},start_ms:{type:'number'},end_ms:{type:'number'},location:{type:'string'},description:{type:'string'},page:{type:'string'},
      package:{type:'string'},mode:{type:'string'},action:{type:'string'},data:{type:'string'},type:{type:'string'},extras:{type:'object',additionalProperties:true}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('intents',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
  ctx.tools.register(defineTool({
    name:'phone_data',
    description:'读取联系人、通话、短信、日历或使用情况。可新增联系人和主日历事件。status 查权限，grant 经无线调试授权。时间用 Unix 毫秒。',
    parameters:{op:{type:'string',enum:['contacts','contact_add','calls','sms','calendar','calendar_add','status','grant','usage'],required:true},
      query:{type:'string'},name:{type:'string'},number:{type:'string'},type:{type:'string'},box:{type:'string'},address:{type:'string'},code:{type:'boolean'},
      since_ms:{type:'number'},from_ms:{type:'number'},to_ms:{type:'number'},limit:{type:'number'},days:{type:'number'},title:{type:'string'},start_ms:{type:'number'},end_ms:{type:'number'},
      location:{type:'string'},description:{type:'string'},remind_minutes:{type:'number'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('data',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
  ctx.tools.register(defineTool({
    name:'phone_media',
    description:'需通知权限。按当前会话或包名查询、控制播放。seek 用 position_ms/delta_ms，volume_app 用百分比。torch 开关，vibrate 用 ms 或 pattern 共≤5秒，speak 本地朗读。',
    parameters:{op:{type:'string',enum:['now_playing','sessions','play','pause','toggle','next','prev','stop','seek','volume_app','torch','vibrate','speak'],required:true},
      package:{type:'string'},position_ms:{type:'number'},delta_ms:{type:'number'},percent:{type:'number'},on:{type:'boolean'},ms:{type:'number'},pattern:{type:'array',items:{type:'number'}},text:{type:'string'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('media',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
  ctx.tools.register(defineTool({
    name:'phone_location',
    description:'locate 取 GPS/网络定位、精度和地址，失败回退末次。geocode 用地址，reverse 用经纬度。distance 返回当前位置或 lat/lon 到 to_lat/to_lon 的直线米数和方位。先用 sensors 列传感器，再用 sensor 读单值。status 查权限，grant 经无线调试。',
    parameters:{op:{type:'string',enum:['status','locate','geocode','reverse','distance','sensors','sensor','grant'],required:true},
      address:{type:'string'},lat:{type:'number'},lon:{type:'number'},to_lat:{type:'number'},to_lon:{type:'number'},sensor:{type:'string'},timeout_ms:{type:'number'}} as any,
    output:{schema:{type:'string'},render:(_,value)=>[{type:'text',text:value}]},
    execute:(async(args:Data,exec:any)=>out(await ctx.androidBridge.call('location',{sessionId:exec.agent?.id??'',...args},exec.signal))) as any,
  }));
}
