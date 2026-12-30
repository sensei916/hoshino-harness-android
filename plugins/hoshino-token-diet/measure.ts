import {Worker,parentPort,workerData} from 'node:worker_threads';
type Pair={source:string;shown:string};
type Batch={items:Pair[];bytes:number;skipped:number};
type Result={saved:number;count:number;skipped:number};
const max=320*1024;
if(workerData?.dietMeter&&parentPort){
  const {getEncoding}=await import('js-tiktoken');
  const bpe=getEncoding('o200k_base');
  const count=(s:string)=>bpe.encode(s,'all').length;
  parentPort.on('message',({id,items}:{id:number;items:Pair[]})=>{
    try{
      let saved=0;
      for(const {source,shown} of items)saved+=count(source)-count(shown);
      parentPort!.postMessage({id,saved});
    }catch{parentPort!.postMessage({id});}
  });
}
/** Only mission windows opt into exact BPE measurement. Unmeasured bytes never become savings. */
export class DietMeter{
  private batches=new Map<string,Batch>();
  private actor?:Worker;
  private next=1;
  private expiry?:NodeJS.Timeout;
  private pending=new Map<number,(n?:number)=>void>();
  start(sid:string){this.batches.set(sid,{items:[],bytes:0,skipped:0});}
  add(sid:string,source:string,shown:string){
    const b=this.batches.get(sid);
    if(!b||source===shown)return;
    const bytes=Buffer.byteLength(source)+Buffer.byteLength(shown);
    if(bytes+b.bytes>max||b.items.length>=32||/([^\n])\1{600}/u.test(source)){b.skipped++;return;}
    b.items.push({source,shown});b.bytes+=bytes;
  }
  cancel(sid:string){this.batches.delete(sid);}
  private open(){
    if(this.actor)return this.actor;
    const w=new Worker(new URL('./measure.js',import.meta.url),{workerData:{dietMeter:true},name:'token-meter'});
    w.on('message',({id,saved})=>this.pending.get(id)?.(saved));
    const close=()=>{if(this.actor===w){this.actor=undefined;for(const f of this.pending.values())f();}};
    w.once('error',close);w.once('exit',close);
    return this.actor=w;
  }
  async finish(sid:string,signal?:AbortSignal):Promise<Result>{
    const b=this.batches.get(sid);this.cancel(sid);
    if(!b?.items.length)return {count:0,saved:0,skipped:b?.skipped??0};
    const lost={count:0,saved:0,skipped:b.skipped+b.items.length};
    if(signal?.aborted)return lost;
    try{
      const w=this.open(),id=this.next++;
      clearTimeout(this.expiry);
      return await new Promise<Result>(resolve=>{
        const stop=()=>done();
        const timer=setTimeout(stop,6000);
        const done=(saved?:number)=>{
          this.pending.delete(id);clearTimeout(timer);signal?.removeEventListener('abort',stop);
          if(!this.pending.size&&this.actor)this.expiry=setTimeout(()=>this.close(),30000).unref();
          resolve(typeof saved==='number'?{saved:Math.max(0,saved),count:b.items.length,skipped:b.skipped}:lost);
        };
        this.pending.set(id,done);signal?.addEventListener('abort',stop,{once:true});
        w.postMessage({id,items:b.items});
      });
    }catch{return lost;}
  }
  close(){
    clearTimeout(this.expiry);
    const w=this.actor;this.actor=undefined;
    for(const f of this.pending.values())f();
    if(w)void w.terminate();
  }
}
