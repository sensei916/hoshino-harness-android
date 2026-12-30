import {getEncoding} from 'js-tiktoken';
import {fileURLToPath} from 'node:url';
const encoding=getEncoding('o200k_base');
export const root=fileURLToPath(new URL('../../',import.meta.url));
export const tokens=s=>encoding.encode(typeof s==='string'?s:JSON.stringify(s),'all').length;
export function comparison(scenario,before,after){
  const input=tokens(before),result=tokens(after);
  return {scenario,input,result,saved:1-result/input};
}
export function percentiles(samples){
  const sorted=[...samples].sort((a,b)=>a-b);
  const read=p=>sorted[Math.ceil(sorted.length*p)-1];
  return {samples:samples.length,p50:read(.5),p95:read(.95),p99:read(.99),unit:'ms'};
}
