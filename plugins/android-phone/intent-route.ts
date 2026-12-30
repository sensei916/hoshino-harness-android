import type {Data} from './steps.js';
export function intentRoute(input:string):Data{
  const text=input.trim().replace(/^(?:(?:请|帮我|现在)\s*)+/,'');
  if(/^(?:返回|回退|back)$/i.test(text))return {action:'back'};
  const launch=/^(?:打开|启动|切换到|进入|launch\s+|open\s+)\s*([^\/\r\n;:]{1,100})$/i.exec(text);
  if(launch)return {action:'open_app',app:launch[1]!.trim()};
  const tap=/^(?:点击|点按|tap\s+)\s*(.{1,160})$/i.exec(text);
  if(tap)return {action:'tap',target:tap[1]!.trim()};
  const scroll=/^(?:向)?(上|下|左|右)(?:滑动|滑|滚动)$/.exec(text);
  if(scroll)return {action:'scroll',direction:({上:'up',下:'down',左:'left',右:'right'} as Record<string,string>)[scroll[1]!]};
  throw Error('未匹配本地语义动作，请明确打开的 App、点击目标、滑动方向或返回');
}
export function lane(value:unknown){
  const n=value==null?1:Number(value);
  if(!Number.isInteger(n)||n<1||n>3)throw Error('屏幕编号必须为 1、2 或 3');
  return n;
}
