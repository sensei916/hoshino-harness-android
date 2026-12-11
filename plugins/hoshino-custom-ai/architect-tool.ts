import { randomUUID } from 'node:crypto';
import { object, PATCHABLE, profile, type Profile } from './schema.js';
export type Proposal={id:string;key:string;base:number;changes:{field:string;before:unknown;after:unknown}[];candidate:Profile;created:number};
export class Architect {
 private queue=new Map<string,Proposal>();
 list(id?:string){this.prune();return [...this.queue.values()].filter(x=>!id||x.id===id).map(({candidate,created,...view})=>view);}
 propose(p:Profile,patch:unknown){
  this.prune();const o=object(patch),fields=Object.keys(o);
  if(!fields.length||fields.some(k=>!PATCHABLE.includes(k as typeof PATCHABLE[number])))throw Error('建议仅可改人格、输出和推理偏好；权限、模型和身份要由本人手动修改');
  const next=profile({...p,...o});const changes=fields.filter(k=>JSON.stringify(p[k as keyof Profile])!==JSON.stringify(next[k as keyof Profile])).map(field=>({field,before:p[field as keyof Profile],after:next[field as keyof Profile]}));
  if(!changes.length)throw Error('配置没有变化');if(this.queue.size>=32||this.list(p.id).length>=4)throw Error('请先处理待审批的修改');
  const key=randomUUID();this.queue.set(key,{key,id:p.id,base:p.version,candidate:next,changes,created:Date.now()});return {id:p.id,key,base:p.version,changes};
 }
 take(id:string,key:string){this.prune();const x=this.queue.get(key);if(!x||x.id!==id)throw Error('修改草案不存在，请重新生成');this.queue.delete(key);return x;}
 private prune(){for(const [k,p] of this.queue)if(Date.now()-p.created>86400_000)this.queue.delete(k);}
}
