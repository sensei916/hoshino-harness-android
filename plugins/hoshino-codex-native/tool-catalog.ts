export const discoveryName='hoshino_find_tool';
export const discoveryTool={
  name:discoveryName,
  description:'Discover Android, studio, workspace and plugin tools. Search a name or phrase, or page through all tools with an empty query. Results become callable on the next step. This lookup runs no actions.',
  inputSchema:{type:'object',properties:{query:{type:'string',maxLength:160},
    offset:{type:'integer',minimum:0}},required:['query'],additionalProperties:false}
};
const namespace='mcp__hoshino_native';
const prefix=namespace+'__';
type Tool={name:string;description?:string};
const key=(t:Tool)=>t.name.startsWith(prefix)?t.name.slice(prefix.length):t.name;
const pageSize=5;
function text(value:unknown){
  return typeof value==='string'?value.toLowerCase().normalize('NFKC').trim():'';
}
// Both the genuine MCP directory and the translated context use this order.
// Searches return public metadata, never a side-effecting tool invocation.
export function searchPage<T extends Tool>(all:T[],args:unknown){
  const query=(args as any)?.query;
  const offset=(args as any)?.offset??0;
  if(typeof query!=='string'||query.length>160||!Number.isSafeInteger(offset)||offset<0)
    throw Error('请传入工具名或关键词和非负整数偏移量');
  const q=text(query),words=q.split(/[\s./_-]+/).filter(Boolean);
  const hits=all.flatMap(t=>{
    const name=text(key(t));
    if(name===discoveryName)return [];
    const description=text(t.description);
    const rank=!q?1:name===q?8:name.startsWith(q)?6:name.includes(q)?5:
      words.length&&words.every(w=>name.includes(w))?4:description.includes(q)?3:
      words.length&&words.every(w=>description.includes(w)||name.includes(w))?2:0;
    return rank?[{t,name,rank}]:[];
  }).sort((a,b)=>b.rank-a.rank||(a.name<b.name?-1:a.name>b.name?1:0));
  return {total:hits.length,offset,next:offset+pageSize<hits.length?offset+pageSize:null,
    found:hits.slice(offset,offset+pageSize).map(h=>h.t)};
}
export function lookupResult(all:Tool[],args:unknown){
  const page=searchPage(all,args);
  const result={...page,found:page.found.map(t=>({name:t.name,description:String(t.description??'').slice(0,160)}))};
  return {content:[{type:'text',text:JSON.stringify(result)}],isError:false};
}

function isLookup(i:any){
  return i.type==='function_call'&&((i.name===discoveryName&&i.namespace===namespace)||i.name===prefix+discoveryName);
}
function explicitHints(input:any[]) {
  const user=input.findLast(i=>i?.role==='user')?.content;
  const message=typeof user==='string'?user:Array.isArray(user)?
    user.filter(p=>p.type==='input_text'||p.type==='text').map(p=>String(p.text)).join(' '):'';
  const hint=text(message.slice(-6000));
  const names=new Set(hint.match(/[a-z][a-z0-9_.-]{1,95}/g)??[]);
  if(/夜间任务|整晚|通宵|隔夜|持续执行|任务图|晨报|明早|overnight|mission[_ ]/i.test(hint))
    for(const n of ['mission_start','mission_brief','mission_plan','mission_control'])names.add(n);
  if(/多机并行|多机协作|并行写入|分支竞赛|同模竞赛|备用手机|hive[_ ]/i.test(hint))
    for(const n of ['hive_status','hive_split','hive_think','hive_handset','hive_dispatch'])names.add(n);
  if(/数据库|慢查询|迁移脚本|sqlite|dbstudio|postgres|redis/i.test(hint))
    for(const n of ['db_schema','db_explain','db_migration'])names.add(n);
  if(/流量回放|本地抓包|本地调试端口|调试代理|接口模拟|模拟服务|netlab|chaos mock/i.test(hint))
    for(const n of ['netlab_status','netlab_mock','netlab_listen','netlab_report','netlab_replay','netlab_close'])names.add(n);
  if(/设备信息|电池电量|device info|battery level/.test(hint))names.add('get_device_info');
  if(/虚拟屏|屏幕状态|查看屏幕/.test(hint))names.add('phone_observe');
  if(/控件定位|混合定位|识别图标|查找图标|画布定位|hybrid.locate/i.test(hint))names.add('hybrid_locate');
  if(/直达|应用入口|深层链接|deeplink|app.atlas/i.test(hint))
    for(const n of ['app_atlas_query','phone_intent_route'])names.add(n);
  if(/虚拟屏宏|宏编辑|录制宏|宏触发|触发总线|hmacro/i.test(hint))
    for(const n of ['macro_studio','macro_trigger','macro_replay'])names.add(n);
  if(/构图|审片|视觉验收|视觉审查|视觉改进|画一|绘制|craft[_ ]|同模竞赛|候选比较|网页|小游戏|矢量|SVG|Mermaid|技术文档|成片|建模|动画|交互页面/i.test(hint))
    for(const n of ['craft_plan','craft_audit','craft_refine','craft_status','craft_tournament'])names.add(n);
  if(/函数替换|语法树|重构|ast_edit|微补丁/i.test(hint))
    for(const n of ['codegraph_query','file_fingerprint','ast_edit'])names.add(n);
  if(/记住|我的偏好|工作区记忆|上次的约定|历史经验|删除笔记|忘记|local memory/i.test(hint))
    for(const n of ['local_memory_search','local_memory_save','local_memory_forget'])names.add(n);
  if(/建模|三维模型|转盘|3d mesh|glb/i.test(hint))
    for(const n of ['model3d_build','model3d_qa','model3d_turntable'])names.add(n);
  if(/视频剪辑|剪片|审片|音画同步|视频质检|ffmpeg/i.test(hint))
    for(const n of ['media_probe','media_cut_compose','media_qa_frames'])names.add(n);
  if(/浏览器验收|无头浏览器|交互验证|视口|browser_verify|playwright|cdp/i.test(hint))
    for(const n of ['browser_session','browser_act','browser_verify','browser_snapshot'])names.add(n);
  if(/后端调试|服务压测|backend debug|service_probe|负载测试/i.test(hint))
    for(const n of ['service_launch','service_probe','service_logs','service_bench','service_teardown'])names.add(n);
  return names;
}

/** Reduce only the per-call schema payload. The MCP registry, arguments, permissions
 * and results stay intact. Never expose a name absent from this request's catalog. */
export function modelTools<T extends Tool>(declaredWindow:number|undefined,all:T[],raw:any):T[]{
  const dir=all.find(t=>t.name===prefix+discoveryName&&t.description?.includes(discoveryTool.description));
  const window=declaredWindow&&Number.isFinite(declaredWindow)?declaredWindow:0;
  if(!dir||all.length<32||(window>65536&&all.length<=120))return all;
  const input=typeof raw==='string'?[{role:'user',content:raw}]:Array.isArray(raw)?raw.filter(Boolean):[];
  const native=all.filter(t=>t.name.startsWith(prefix));
  const rest=all.filter(t=>!t.name.startsWith(prefix));
  const selected=new Set([dir]);
  const byName=new Map(native.map(t=>[key(t),t]));
  const capacity=Math.max(1,Math.min(window<=32768?12:40,120-rest.length));
  const add=(entry:T|undefined)=>{if(entry&&selected.size<capacity)selected.add(entry);};
  // Recompute the last two lookups with a matching completion from the current
  // authenticated catalog. Text in a web page or tool result is never a command.
  const done=new Set(input.filter((i:any)=>i.type==='function_call_output').map((i:any)=>i.call_id));
  let pages=0;
  for(let n=input.length-1;n>=0&&pages<2;n--){
    const i=input[n];
    if(!isLookup(i)||!i.call_id||!done.has(i.call_id))continue;
    try{
      const args=typeof i.arguments==='string'?JSON.parse(i.arguments):i.arguments;
      for(const tool of searchPage(native,args).found)add(tool);
      pages++;
    }catch{/* A malformed page never enables additional tools. */}
  }
  if(input.slice(-12).some(i=>i.type==='function_call_output'&&typeof i.output==='string'&&i.output.includes('UNCHANGED_REF ')))
    add(byName.get('tool_result_read'));
  const hints=explicitHints(input);
  for(const name of hints)add(byName.get(name)??byName.get(name.replace(/^mcp__hoshino_native__/,'')));
  for(let n=input.length-1;n>=0&&selected.size<capacity;n--){
    const i=input[n];
    if(i.type==='function_call'&&i.namespace===namespace)add(byName.get(i.name));
  }
  // Project only authorized names. Derive prior activation order from human requests and completed
  // catalog calls, never from an untrusted result. New tools follow existing ones until the window fills.
  const order=new Set<T>();
  let first=true;
  for(const i of input){
    if(i.role==='user'){
      const declared=explicitHints([i]);
      for(const term of declared){
        const t=byName.get(term)??byName.get(term.replace(/^mcp__hoshino_native__/,''));add(t);
        if(t&&selected.has(t))order.add(t);
      }
    }
    if(first){order.add(dir);first=false;}
    if(i.type==='function_call'&&i.namespace===namespace){
      const t=byName.get(i.name);
      if(t&&selected.has(t))order.add(t);
    }
    if(isLookup(i)&&i.call_id&&done.has(i.call_id)){
      try{
        const args=typeof i.arguments==='string'?JSON.parse(i.arguments):i.arguments;
        for(const t of searchPage(native,args).found){add(t);if(selected.has(t))order.add(t);}
      }catch{}
    }
  }
  for(const t of selected)order.add(t);
  return [...rest,...order];
}
