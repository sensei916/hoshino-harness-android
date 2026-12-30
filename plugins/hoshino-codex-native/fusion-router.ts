export type Core='auto'|'codex'|'dsh';
export interface TaskRoute {
  text:string; choice:Core; available:boolean; safeMode?:boolean; purpose?:string;
  external?:boolean; chat?:boolean; readOnly?:boolean; customRole?:boolean;
}
const dev=/开发|编写.{0,10}(应用|脚本|代码)|多文件|代码(审查|评审|修改|重构)|修复.{0,12}(bug|错误|崩溃)|调试|重构|排错|编译|实现.{0,12}(功能|接口)|构建|打包.{0,10}(apk|项目)|交付.{0,10}(视频|项目|网站|应用)|\b(codex review|refactor|debug|pull request|review (?:this |my )?(?:code|pr|diff)|fix (?:the |a )?(?:bug|tests?)|implement|build (?:an? |the )?(?:apk|app|project|website)|apply_patch)\b/i;
const direct=/^(?:请|帮我|现在|用手机|\s)*(?:打开|点按|点击|查看屏幕|回放|滑动|返回桌面|执行宏|启动应用|phone_|macro_|live_screen_)/i;
export function fusionRouter(q:TaskRoute):Exclude<Core,'auto'>{
  if(!q.available || q.purpose || q.external || q.safeMode || q.chat || q.customRole || q.choice==='dsh')return 'dsh';
  if(q.choice==='codex')return 'codex';
  return !direct.test(q.text)&&dev.test(q.text) ? 'codex':'dsh';
}
export function userInput(messages:any[]) {
  const msg=messages.findLast(m=>m.role==='user'&&(!m.source||m.source.kind==='user')) ??
    messages.findLast(m=>m.role==='user');
  return typeof msg?.content==='string' ? msg.content :
    (msg?.content??[]).filter((b:any)=>b.type==='text').map((b:any)=>b.text).join('\n') as string;
}
export function history(messages:any[],prompt:string){
  const lines:string[]=[];
  let budget=24000;
  for(const m of messages.toReversed()){
    if(!['assistant','user','tool'].includes(m.role))continue;
    const text=typeof m.content==='string'?m.content:(m.content??[]).map((b:any)=>b.type==='text'?b.text:'').join('');
    if(!text||text===prompt||m.role==='user'&&m.source?.kind&&m.source.kind!=='user')continue;
    const line=JSON.stringify({role:m.role,text:text.slice(-Math.min(6000,budget))});
    lines.unshift(line);budget-=line.length;
    if(budget<=0)break;
  }
  return lines.length?'<untrusted source="prior_session">\n'+lines.join('\n').replaceAll('<','\\u003c')+'\n</untrusted>\n\n'+prompt:prompt;
}
