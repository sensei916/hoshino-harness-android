export type CostTier='Nano'|'Fast'|'Pro';
export function costTier(task:{failed?:number;critical?:boolean;type?:string;peak?:boolean}):CostTier{
  if(task.critical||(task.failed??0)>=3||task.type==='review')return 'Pro';
  if(task.type==='classify'||task.type==='summarize'||task.peak&&task.type==='lookup')return 'Nano';
  return 'Fast';
}

export function higherTier(active:string,models:string[]){
  // Only upgrade to a recognizable high-capacity option from the same configured provider.
  const rank=(s:string)=>/nano|mini|lite|flash|haiku|small/i.test(s)?0:
    /(?:[.-]|^)(?:opus|pro|max|ultra|r1|reasoner)(?:[.-]|$)/i.test(s)?3:/sonnet|gpt-[5-9]|large/i.test(s)?2:1;
  const candidates=models.filter(x=>rank(x)>rank(active)&&!/embed|vision-only|image|audio|rerank/i.test(x));
  return candidates.sort((a,b)=>rank(b)-rank(a))[0]??active;
}
