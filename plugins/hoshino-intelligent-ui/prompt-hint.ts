export const promptHint='For comparisons, calculations, diagrams, checklists, plans, structured input, data trends or a reusable mini-tool, you may call render_interactive_ui if it improves understanding. Use plain text for ordinary conversation. Always supply a readable fallback; never claim an action has run merely because a button exists. Never put private tokens or credentials in cards.';

export const uiToolNames = ['render_interactive_ui','pin_interactive_ui'] as const;
/** Suggest from the already-approved per-session catalog, never add a new capability. */
export function surfaceOffer(text:string,available:ReadonlyArray<{name:string}>,selected:ReadonlySet<string>,previous:readonly string[]){
 const current=new Set(selected),allowed=new Set(available.map(t=>t.name));
 const q=text.slice(0,8000);
 const plain=/只(?:要|用)(?:纯)?文字|不要(?:做|用|生成)?(?:互动|交互|图表|卡片)|plain text only|no (?:cards?|widgets?)/i.test(q);
 const asksArtifact=/(?:独立|单文件|源码|源代码|\.html\b|standalone\s+html|source code)/i.test(q)&&!/(?:在聊天|本条回复|in (?:this|the) chat)/i.test(q);
 if(!plain&&!asksArtifact){
  if(/(?:钉选|钉到工作台|收藏这.{0,4}(?:卡片|面板)|\bpin (?:this|the) (?:card|tool)|ピン留め)/i.test(q)&&allowed.has('pin_interactive_ui'))current.add('pin_interactive_ui');
  if(/对比|比较表|方案比较|计算器|推演|算预算|预算估算|参数滑块|图表|走势|趋势图|结构(?:拆解|图)|热点图|流程图|时间轴|甘特图|分步规划|计划表|检查清单|调查表|填写表单|交互(?:式|卡片|工具)|互动(?:卡片|图表)|\b(?:compare|comparison|calculator|forecast|timeline|checklist|form builder|interactive chart|plot a|trend chart|what.if)\b|比較表|計算機|チェックリスト/i.test(q)&&allowed.has('render_interactive_ui'))current.add('render_interactive_ui');
 }
 return {selected:current,previous:previous.filter(n=>!(uiToolNames as readonly string[]).includes(n)||current.has(n))};
}
