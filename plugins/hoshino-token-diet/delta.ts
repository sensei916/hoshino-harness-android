import {digest,redact} from './rtk.js';
export type RecordRow={id:string;[k:string]:unknown};
export type Delta<T>={base:string;hash:string;put:T[];remove:string[];order?:string[]};
export function delta<T extends RecordRow>(before:T[],after:T[]):Delta<T>{
  const old=new Map(before.map(x=>[x.id,JSON.stringify(x)]));
  const ids=new Set(after.map(x=>x.id));
  if(old.size!==before.length||ids.size!==after.length)throw Error('重复节点编号');
  const put=after.filter(x=>old.get(x.id)!==JSON.stringify(x));
  const remove=[...old.keys()].filter(x=>!ids.has(x));
  const predicted=[...old.keys()].filter(x=>ids.has(x)).concat(put.filter(x=>!old.has(x.id)).map(x=>x.id));
  return {base:digest(JSON.stringify(before)),hash:digest(JSON.stringify(after)),put,remove,
    ...(predicted.some((v,i)=>v!==after[i]?.id)?{order:[...ids]}:{})};
}
export function restore<T extends RecordRow>(before:T[],d:Delta<T>){
  if(digest(JSON.stringify(before))!==d.base)throw Error('快照版本过期');
  const rows=new Map(before.map(x=>[x.id,x]));
  d.remove.forEach(id=>rows.delete(id));d.put.forEach(x=>rows.set(x.id,x));
  const after=d.order?d.order.map(id=>rows.get(id)!):[...rows.values()];
  if(digest(JSON.stringify(after))!==d.hash)throw Error('增量损坏');
  return after;
}
export function handoff(q:{goal:string;facts:string[];changed_files_sha:Record<string,string>;current_step:string;next_action:string}){
  const safe=(v:unknown)=>redact(String(v)).trim().slice(0,2048);
  return {goal:safe(q.goal),facts:[...new Set(q.facts.map(safe))].slice(-20),
    changed_files_sha:Object.fromEntries(Object.entries(q.changed_files_sha).filter(([p,s])=>!/(?:secret|\.env|token|password|\.ssh)/i.test(p)&&/^[a-f0-9]{64}$/.test(s))),
    current_step:safe(q.current_step),next_action:safe(q.next_action)};
}
