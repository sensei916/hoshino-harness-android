/** Hints are applied to an already authorized, per-session tool catalog. */
export const activations:Array<[RegExp,readonly string[]]>=[
  [/UNCHANGED_REF|取回引用|读取引用|恢复原文/i,['tool_result_read']],
  [/夜间任务|整晚|通宵|隔夜|持续执行|任务图|晨报|明早|overnight|mission[_ ]/i,
    ['mission_start','mission_brief','mission_plan','mission_control']],
  [/蜂巢|多机并行|多机协作|算力网格|并行写入|同模竞赛|think race|\bhive\b/i,
    ['hive_status','hive_split','hive_think','compute_mesh','hive_handset','hive_dispatch']],
  [/流量回放|本地抓包|本地调试端口|调试代理|接口模拟|模拟服务|netlab|chaos mock/i,
    ['netlab_status','netlab_listen','netlab_report','netlab_replay','netlab_mock','netlab_close']],
  [/数据库|慢查询|迁移脚本|sqlite|dbstudio|postgres|redis/i,['db_schema','db_explain','db_migration']],
  [/虚拟屏|定位控件|应用跳转|定时宏|自动化宏|宏录制|macro studio/i,
    ['hybrid_locate','app_atlas_query','phone_intent_route','macro_studio','macro_trigger']],
  [/建模|模型转盘|\bglb\b|网格渲染|三维模型/i,['model3d_build','model3d_qa','model3d_turntable']],
  [/视频剪辑|剪片|帧级剪辑|音画同步|视频质检|ffmpeg/i,['media_probe','media_cut_compose','media_qa_frames']],
  [/浏览器验收|无头浏览器|交互验证|视口|browser_verify|playwright|cdp/i,['browser_session','browser_act','browser_verify','browser_snapshot']],
  [/后端调试|服务压测|backend debug|service_probe|负载测试/i,['service_launch','service_probe','service_logs','service_bench','service_teardown']],
  [/构图|审片|视觉验收|视觉审查|视觉改进|创作插图|画一|绘制|craft[_ ]|同模竞赛|候选比较|网页|小游戏|矢量|SVG|Mermaid|技术文档|成片|建模|动画|交互页面/i,
    ['craft_plan','craft_audit','craft_refine','craft_tournament','craft_status']],
  [/函数替换|语法树|重构|ast_edit|微补丁/i,['codegraph_query','file_fingerprint','ast_edit']],
  [/记住|我的偏好|工作区记忆|上次的约定|历史经验|删除笔记|忘记|local memory/i,
    ['local_memory_search','local_memory_save','local_memory_forget']],
];
export function offer(text:string,available:readonly {name:string}[],selected:ReadonlySet<string>,max=8){
  const eligible=new Set(available.map(t=>t.name)),out=new Set([...selected].filter(t=>eligible.has(t)));
  const clipped=text.slice(-12000);
  const add=(name:string)=>{if(eligible.has(name)&&out.size<max)out.add(name);};
  for(const token of clipped.match(/\b[a-z][\w.]{1,95}\b/g)??[])if(token.includes('_'))add(token);
  for(const [pattern,names] of activations)if(pattern.test(clipped))for(const n of names)add(n);
  return out;
}
export function appendOnly(prior:readonly string[],selected:ReadonlySet<string>,available:readonly {name:string}[]){
  const allowed=new Set(available.map(t=>t.name));
  return [...new Set([...prior,...selected])].filter(n=>allowed.has(n));
}
declare module '@deepseek-ai/cordis'{interface Context{hoshinoCatalog:{offer:typeof offer;appendOnly:typeof appendOnly}}}
