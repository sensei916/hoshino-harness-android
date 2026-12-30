import {createHash} from 'node:crypto';
import {appendFile,mkdir} from 'node:fs/promises';
import {join} from 'node:path';
const hash=(v:string)=>createHash('sha256').update(v).digest('hex');
export type Pin={system:string;tools:string;model:string;key:string;since:number;last:number;hits:number;breaks:number;reason:string};
export class CacheGuard{
  private pins=new Map<string,Pin>();
  status(id:string){return this.pins.get(id);}
  observe(id:string,model:string,system:unknown,tools:unknown,now=Date.now()){
    const old=this.pins.get(id);
    const a=hash(JSON.stringify(system??'')),b=hash(JSON.stringify(tools??[]));
    const reason=!old?'initial':old.model!==model?'model':old.system!==a?'system':old.tools!==b?'tools':'hit';
    const pin:Pin={system:a,tools:b,model,key:hash(JSON.stringify([id,model,a,b])).slice(0,56),last:now,
      since:reason==='hit'?old!.since:now,hits:(old?.hits??0)+Number(reason==='hit'),
      breaks:(old?.breaks??0)+Number(!!old&&reason!=='hit'),reason};
    this.pins.delete(id);this.pins.set(id,pin);
    if(this.pins.size>512)this.pins.delete(this.pins.keys().next().value!);
    return pin;
  }
}
export class AuditOnly{
  readonly taintAction='audit-only';
  constructor(readonly dir:string){}
  async record(session:string,tool:string,bytes:number){
    // No prompt, clipboard, arguments, headers, URLs or untrusted text enter the journal.
    const entry={at:Date.now(),session:hash(session).slice(0,16),tool:hash(tool).slice(0,16),bytes,action:this.taintAction};
    await mkdir(this.dir,{recursive:true,mode:0o700});
    await appendFile(join(this.dir,'untrusted.jsonl'),JSON.stringify(entry)+'\n',{mode:0o600});
  }
}
