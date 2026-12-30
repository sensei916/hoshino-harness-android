import {digest} from './spec.js';
export type Watch={same:number;repeats:number;lastState?:string;failure?:string;spent:number;expected:number;mark?:string};
export type Axis='ZERO_STATE_DELTA'|'REPEAT_FAILURE'|'RUNAWAY_BURN';
export type Progress={diff?:string;tree?:string;failure?:string;tokens:number;expected:number;milestone?:string};
export function fingerprint(message:string){
  return digest(message.trim().toLowerCase().replace(/https?:\/\/[^\s/]+/gi,'host')
    .replace(/(?:^|\s)(?:\/\S+)+/g,' path').replace(/\b[0-9a-f]{12,}\b|\d{4}-\d\d-\d\d[t\s][\d:.z]+/gi,'*')
    .replace(/\b\d+(?:\.\d+)?\s*(?:ms|seconds?|s|毫秒)\b|\b(?:pid|port|line|request|attempt|id)[ :#=]+\w+/gi,'#')
    .replace(/\s+/g,' '));
}
export const initial=():Watch=>({same:0,repeats:0,spent:0,expected:0});
export class StallDetector{
  constructor(public state:Watch=initial()){}
  sample(p:Progress):Axis[]{
    const s=this.state;
    if(![p.tokens,p.expected].every(Number.isSafeInteger)||p.tokens<0||p.expected<1)throw Error('采样用量无效');
    const milestone=!!p.milestone&&p.milestone!==s.mark&&!p.failure;
    if(milestone){s.spent=0;s.expected=0;s.mark=p.milestone;}
    else{s.spent+=p.tokens;s.expected+=p.expected;}
    const key=p.diff&&p.tree?digest(JSON.stringify([p.diff,p.tree])):undefined;
    s.same=key?(s.lastState===key?s.same+1:1):0;
    s.lastState=key;
    const failure=p.failure?fingerprint(p.failure):undefined;
    s.repeats=failure?(s.failure===failure?s.repeats+1:1):0;
    s.failure=failure;
    const axes:Axis[]=[];
    if(s.same>=3)axes.push('ZERO_STATE_DELTA');
    if(s.repeats>=2)axes.push('REPEAT_FAILURE');
    if(s.spent*5>s.expected*9)axes.push('RUNAWAY_BURN');
    return axes;
  }
}
export const ladder=['normal','alternate','fork','review'] as const;
export type Strategy=typeof ladder[number];
