import {createHash,randomUUID} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {mkdir,rename,rm,writeFile} from 'node:fs/promises';
import {join} from 'node:path';

export type Preferences={pin:string;trim:boolean};
const defaults=():Preferences=>({pin:'',trim:false});
const summary='[这份早期工具回执已按用户选择从本次上下文省略。原文仍在会话中。]';
const bytes=(x:unknown)=>Buffer.byteLength(typeof x==='string'?x:JSON.stringify(x??''));
const chunk=(value:any,pin:string,kind='text')=>{
  const intro='[用户在本会话固定的需求]\n'+pin+'\n[本轮消息]\n';
  return typeof value==='string'?intro+value:[{type:kind,text:intro},...(Array.isArray(value)?value:[])];
};
export function transform(messages:any[],p:Preferences,responses=false){
  const cut=messages.findLastIndex(x=>x.role==='user' &&
    (responses||!x.source||x.source.kind==='user'));
  let removedBytes=0;
  const out=messages.map((m,i)=>{
    if(p.pin&&i===cut)return {...m,content:chunk(m.content,p.pin,responses?'input_text':'text')};
    if(!p.trim||i>=cut||i===cut-1)return m;
    if(responses&&m.type==='function_call_output'&&typeof m.output==='string'&&bytes(m.output)>4096){
      removedBytes+=bytes(m.output)-bytes(summary);
      return {...m,output:summary};
    }
    if(!responses&&m.role==='tool'&&m.isError!==true&&bytes(m.content)>4096){
      if(Array.isArray(m.content)&&!m.content.every((x:any)=>x.type==='text'))return m;
      removedBytes+=bytes(m.content)-bytes(summary);
      return {...m,content:Array.isArray(m.content)?[{type:'text',text:summary}]:summary};
    }
    return m;
  });
  return {out,removedBytes};
}
// A DSH compaction or a mid-turn model switch can append our own recovery
// hint after a completed tool group. Keep that group last on the model wire.
// Never split a tool pair, move a human correction or mutate the session log.
export function recoveryOrder(rows:any[]){
  // DSH rebuilds runtime and skill notices after compaction. On *later*
  // requests keep the same projection to preserve the cached history prefix.
  const result:any[]=[];
  let changed=false;
  for(let i=0;i<rows.length;i++){
    const m=rows[i];
    if(m.role==='user'&&m.source?.kind==='hoshino-turn-policy'&&m.source.summary==='任务进度'){
      let first=result.length;
      while(first>0&&result[first-1].role==='user'&&
        ['runtime-context','skill-catalog'].includes(result[first-1].source?.kind))first--;
      let call=first-1;
      while(call>=0&&result[call].role==='tool')call--;
      if(call>=0&&call<first-1&&result[call].role==='assistant'){
        const notices=result.splice(first);
        result.splice(call,0,...notices,m);changed=true;continue;
      }
    }
    result.push(m);
  }
  return changed?result:rows;
}
export class ContextPreferences{
  private cached=new Map<string,Preferences>();
  private stats=new Map<string,number>();
  constructor(private dir:string,private redact:(s:string)=>string){}
  private path(id:string){
    if(!id||id.length>256)throw Error('请选择会话');
    return join(this.dir,createHash('sha256').update(id).digest('hex')+'.json');
  }
  get(id:string){
    const saved=this.cached.get(id);if(saved)return saved;
    const path=this.path(id);
    let data=defaults();
    try{
      const p=JSON.parse(readFileSync(path,'utf8'));
      if(typeof p.pin==='string'&&p.pin.length<=2048&&typeof p.trim==='boolean')data={pin:p.pin,trim:p.trim};
    }catch{}
    if(this.cached.size>=256){const old=this.cached.keys().next().value!;this.cached.delete(old);this.stats.delete(old);}
    this.cached.set(id,data);return data;
  }
  status(id:string){return {...this.get(id),omittedBytes:this.stats.get(id)??0};}
  async save(id:string,p:Partial<Preferences>){
    const now=this.get(id),value={...now};
    if(p.pin!==undefined){
      if(typeof p.pin!=='string'||p.pin.length>2048||this.redact(p.pin)!==p.pin)throw Error('最多固定 2048 个字，请移除凭据或敏感内容');
      value.pin=p.pin.trim();
    }
    if(typeof p.trim==='boolean')value.trim=p.trim;
    await mkdir(this.dir,{recursive:true,mode:0o700});
    const file=this.path(id),tmp=file+'.'+randomUUID();
    try{await writeFile(tmp,JSON.stringify(value),{mode:0o600,flag:'wx'});await rename(tmp,file);}
    finally{await rm(tmp,{force:true});}
    this.cached.set(id,value);return this.status(id);
  }
  project(sid:string,msgs:any[],responses=false){
    if(!sid||!Array.isArray(msgs))return msgs;
    if(!responses)msgs=recoveryOrder(msgs);
    const p=this.get(sid);
    if(!p.trim&&!p.pin){this.stats.delete(sid);return msgs;}
    const r=transform(msgs,responses?{...p,pin:''}:p,responses);this.stats.set(sid,r.removedBytes);return r.out;
  }
  async forget(id:string){
    this.cached.delete(id);this.stats.delete(id);await rm(this.path(id),{force:true});
  }
}
