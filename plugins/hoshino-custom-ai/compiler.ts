import { type Profile } from './schema.js';
export const axes=[['极简短答','深度长文'],['温和安抚','直接直率'],['严守事实','提出发散假设'],['直接给答案','先反问澄清'],['学术严谨','轻松口语'],['快速原型','严谨工程']] as const;
/** Estimated lexical units only; never presented as provider metering. Chinese characters generally consume more than ASCII words. */
export function estimate(text:string):number{let cjk=0,latin=0;for(const c of text){if(c.codePointAt(0)!>0x2ff)cjk+=1;else latin+=1;}return Math.ceil(cjk*1.1+latin/4);}
export function compile(p:Profile){
 const persona=axes.map(([a,b],i)=>{const v=p.radar[i]!;return v===50?`${a} / ${b}：平衡`:`${a} ↔ ${b}：${v<50?a:b}（${Math.abs(v-50)*2}%）`;}).join('；');
 const blocks:Record<string,string>={identity:`角色：${p.name}。`, persona:persona+(p.rules.length?'\n行为规则：'+p.rules.join('；'):''), skills:'',knowledge:p.mounts.length?'仅按需读取下列工作区资料，不把索引当正文：\n'+p.mounts.map(m=>`- ${m.path} · ${m.sha256}`).join('\n'):'',memory:{none:'本角色不读取或记录持久记忆。',private:'仅使用该角色的私有记忆。',shared:'使用由用户选择共享的工坊记忆。'}[p.memory],output:p.uiPreferences.length?'交互组件偏好：'+p.uiPreferences.join('、')+'；简单问题仍用纯文字。':''};
 const layers=p.layers.map(l=>{const text=!l.enabled?'':l.key==='persona'&&l.locked?l.text:[blocks[l.key],l.text].filter(Boolean).join('\n');return{key:l.key,text,tokens:estimate(text)};});
 const preview=(p.radar[1]!<40?'我们可以一起厘清。':p.radar[1]!>65?'直接说结论：':'我的建议是：')+(p.radar[3]!>=65?'先确认你最在意哪项约束。':'先确定目标，再选一个最小可行步骤。')+(p.radar[0]!>=55?' 接着比较两种做法，把取舍和验证方法列出来。':'')+(p.radar[2]!>=65?' 也可以并排试一种新思路。':'')+(p.radar[4]!<35?' 先记录依据。':p.radar[4]!>65?' 这样上手更轻松。':'')+(p.radar[5]!>65?' 最后核对边界情况。':'');
 return{prompt:layers.filter(l=>l.text).map(l=>l.text).join('\n\n'),layers,tokens:layers.reduce((n,l)=>n+l.tokens,0),preview};
}
