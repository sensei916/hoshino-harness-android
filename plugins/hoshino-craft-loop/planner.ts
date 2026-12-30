import type {Kind,Plan,Recipe} from './types.js';

export const kinds=['vector','web','document','model','video','image','api','code','phone','android'] as const;
export const visual=(k:Kind)=>['vector','web','document','model','video','image'].includes(k);
const checks:Record<Kind,string[]>={
  vector:['统一坐标系、比例与前后图层','按部件标 data-part 或 id，接触边用 data-connect 指向对应部件','留出描边安全区并核对标签和图底对比'],
  web:['规划窄屏、横屏和桌面层级','触控后应有可见状态变化','核对控制台、遮挡、裁切与标签对比'],
  document:['单一标题层级，表格逐行对齐','Mermaid 逐图渲染','核对引用与原始资料'],
  model:['确定单位、原点与面数预算','验证闭合拓扑和法线','检查四视图轮廓和遮挡'],
  video:['确定帧率与剪点','核对色彩、音画同步和响度','九帧抽检并扫描黑屏和冻结'],
  image:['明确主体、负空间与层次','核对清晰度、对比和边缘'],
  api:['实际冷启动与健康检查','正常、非法及边界请求','进程回收与断言'],
  code:['明确可复现输入及预期','语法与依赖','运行测试并验证重复执行'],
  phone:['确认目标屏幕与应用','验证最终状态与审计回执'],
  android:['编译与单测','核对包名、签名、权限和资源一致性']
};
export function kindFor(name:string):Kind|undefined{
  if(/\.svg$/i.test(name))return 'vector';
  if(/\.html?$/i.test(name))return 'web';
  if(/\.(md|markdown|mmd|mermaid)$/i.test(name))return 'document';
  if(/\.glb$/i.test(name))return 'model';
  if(/\.(mp4|mkv|webm|mov)$/i.test(name))return 'video';
  if(/\.(png|jpe?g|webp|avif)$/i.test(name))return 'image';
  if(/\.(kt|kts|apk)$/i.test(name))return 'android';
  if(/\.(py|sh|[cm]?[jt]s|tsx|jsx|java|go|rs|cpp|c)$/i.test(name))return 'code';
}
const intent=/生成|制作|绘制|画|做|编写|写一|新建|改造|重构|重绘|开发|实现|优化|创建|设计|交付|渲染|输出|修复|搭建|建模|修改|剪辑|\b(?:draw|make|design|improve|render|create|build|develop|implement|generate|fix|write|produce|compose|refactor|deliver)\b/i;
const topics:[Kind,RegExp][]=[
  ['vector',/矢量|插画|图画|场景图|动态图|画一(?!张?表)|SVG|canvas|\b(?:draw|illustrat\w*|vector)\b/i],
  ['web',/网页|网站|前端|交互界面|小游戏|HTML|web\s*(app|site|page)|frontend|mini.?game/i],
  ['model',/3D|三维|建模|\b(?:glb|mesh|blender)\b/i],
  ['video',/剪辑|成片|视频|宣传片|\b(?:movie|video|mp4|ffmpeg)\b/i],
  ['document',/技术文档|架构图|架构文档|研究报告|流程图|技术报告|Markdown|Mermaid|\b(?:diagram|report)\b|\.md\b/i],
  ['image',/海报|图片|图像|壁纸|封面|\b(?:image|poster|png|jpe?g)\b/i],
  ['api',/后端|服务端|接口服务|\b(?:api|backend)\b/i],
  ['android',/安卓应用|Android|\bapk\b/i],
  ['phone',/控屏|跨应用|跨\s*app|cross.app/i],
  ['code',/代码|程序|脚本|函数|重构|\b(?:script|function|refactor)\b/i]
];
export function blueprint(kind:Kind,text=''):Plan{
  const checklist=checks[kind].slice();
  const animate=kind==='vector'||kind==='web'?/动画|动效|动态|animat|motion/i.test(text)&&!/不要动|无动画|静态图|no animation/i.test(text):false;
  const interactive=kind==='vector'||kind==='web'?/交互|点击|触控|互动|游戏|interactiv|\btap\b|click|game/i.test(text):false;
  const linked=kind==='vector'&&/连接|接触|骑|握|坐在|站在|贴合|铰接|锚点|contact|attach|rid(?:e|ing)|hold(?:s|ing)?\b|connected/i.test(text);
  if(animate)checklist.push('实测 0、400、900 毫秒帧差');
  if(interactive)checklist.push('给出 actions 与 expect 触控验收');
  return {kind,checklist,animate,interactive,linked,audio:kind==='video'&&/配音|音频|音乐|混音|audio|sound|music/i.test(text),
    citations:kind==='document'&&/引用|引文|出处|参考资料|citation|reference/i.test(text)};
}
export function plans(text:string):Plan[]{
  const clean=text.slice(-12000).replace(/```[\s\S]*?(?:```|$)|<untrusted\b[^>]*>[\s\S]*?<\/untrusted>|^\s*>.*$/gim,' ').trim();
  if(!intent.test(clean)||/仅(?:需|做)?(?:解释|比较|讲解|分析|回答)|不要(?:修改|生成|编写|执行)|如何|怎么(?:做|写|画)|能否|什么是|^(?:what|why|how|explain|compare|describe)\b/i.test(clean))return [];
  return topics.filter(([,r])=>r.test(clean)).map(([k])=>blueprint(k,clean)).slice(0,6);
}
export function guidance(text:string){
  const ps=plans(text);if(!ps.length)return '';
  return '【交付预检】'+[...new Set(ps.flatMap(p=>p.checklist))].slice(0,9).join('、')+'。'+
    (ps.some(p=>visual(p.kind))?'先定构图，再对实际文件运行 craft_audit。按坐标局部修复并重测，不能用自报结果替代截图。':'用交付账本验证。');
}
export function resolveRecipe(raw:Recipe,ps:Plan[]=[]):Recipe & {kind:Kind}{
  if(typeof raw.path!=='string'||!raw.path.trim())throw Error('需要明确的交付路径');
  const detected=kindFor(raw.path),kind=raw.kind??detected;
  if(!kind||!kinds.includes(kind))throw Error('请选择受支持的交付类型');
  if(visual(kind)&&detected!==kind&&!(kind==='vector'&&detected==='web'))throw Error('交付类型与文件不匹配');
  const plans=ps.filter(p=>p.kind===kind||(['vector','web'].includes(kind)&&['vector','web'].includes(p.kind)));
  const result={...raw,kind};
  for(const k of ['animate','interactive','linked','audio','citations'] as const)if(plans.some(p=>p[k]))result[k]=true;
  return result;
}
