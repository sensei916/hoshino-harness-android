import {createHash,randomBytes} from 'node:crypto';
import {redact} from './rtk.js';
const hash=(s:string)=>createHash('sha256').update(s).digest('hex');
const kind=/^(read|repo_map_snapshot|codegraph_query|project_symbol_index|lsp_diagnostics)$/;
export const memoAllowed=(tool:string)=>kind.test(tool);
export function normalizedArgs(obj:unknown){
  return JSON.stringify(obj,(_key,v)=>v&&typeof v==='object'&&!Array.isArray(v)?
    Object.fromEntries(Object.keys(v).sort().map(k=>[k,v[k]])):v);
}
type Row={sid:string;root:string;tool:string;sha:string;digest:string;handle:string;value:string;bytes:number;at:number};
const secret=/(?:-----BEGIN [\w -]+ KEY-----|(?:^|[/._-])(?:\.?env|credentials?|keystore|\.ssh|\.aws|private[_-]?key|secrets?)(?:[/. _-]|$)|(?:密码|口令|验证码|令牌|密钥)\s*[:=：])/im;
export class ToolResultMemo{
  private rows=new Map<string,Row>();
  private handles=new Map<string,string>();
  private bytes=0;
  constructor(private maxBytes=6*1024*1024,private maxRows=256,private ttl=15*60*1000){}
  private remove(key:string){
    const row=this.rows.get(key);if(!row)return;
    this.bytes-=row.bytes;this.handles.delete(row.handle);this.rows.delete(key);
  }
  private evict(sid:string,size:number){
    const max=Math.min(this.maxBytes,2*1024*1024);
    let used=0,count=0;
    const same=[];
    for(const [key,r] of this.rows)if(r.sid===sid){used+=r.bytes;same.push(key);count++;}
    for(const key of same){
      if(count<64&&used+size<=max)break;
      count--;used-=this.rows.get(key)!.bytes;this.remove(key);
    }
    while(this.rows.size&&(this.rows.size>=this.maxRows||this.bytes+size>this.maxBytes))
      this.remove(this.rows.keys().next().value!);
  }
  /** Post-execution projection only. A cache entry is never authority to reuse an action or stale content. */
  show(sid:string,root:string,tool:string,args:unknown,workspaceTreeSha:string,value:string,now=Date.now()){
    if(!sid||!root||!kind.test(tool)||!/^[0-9a-f]{64}$/.test(workspaceTreeSha)||
       value.includes('\0')||value.length<160||value.length>262144||value.includes('UNCHANGED_REF'))return value;
    const json=normalizedArgs(args);
    if(!json||json.length>8192||secret.test(json.replace(/["']/g,' '))||redact(json)!==json)return value;
    const key=hash(JSON.stringify([sid,root,tool,json,workspaceTreeSha]));
    const digest=hash(value),prior=this.rows.get(key);
    if(prior){
      if(prior.digest===digest&&now-prior.at<this.ttl&&now>=prior.at){
        prior.at=now;this.rows.delete(key);this.rows.set(key,prior);
        return 'UNCHANGED_REF '+prior.handle;
      }
      this.remove(key);
    }
    const bytes=Buffer.byteLength(value);
    if(bytes>Math.min(262144,this.maxBytes)||secret.test(value)||redact(value)!==value)return value;
    this.evict(sid,bytes);
    let handle:string;
    do{handle=randomBytes(6).readUIntBE(0,6).toString().padStart(15,'0');}while(this.handles.has(handle));
    this.rows.set(key,{sid,root,tool,sha:workspaceTreeSha,digest,handle,value,at:now,bytes});
    this.handles.set(handle,key);this.bytes+=bytes;
    return value;
  }
  recall(sid:string,root:string,ref:string,allowed:ReadonlySet<string>,now=Date.now()){
    const key=this.handles.get(ref.replace(/^UNCHANGED_REF /,''));
    const row=key&&this.rows.get(key);
    if(!row||row.sid!==sid||row.root!==root||!allowed.has(row.tool)||now<row.at||now-row.at>=this.ttl)
      throw Error('引用已失效或当前会话无权查看，请重新运行原读取操作');
    // The handle denotes the original observation. It is not a claim about current disk state.
    return row.value;
  }
  forget(sid?:string){
    for(const [k,r] of this.rows)if(!sid||r.sid===sid)this.remove(k);
  }
  get size(){return this.rows.size;}
  get used(){return this.bytes;}
}
