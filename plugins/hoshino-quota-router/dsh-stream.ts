import type {Provider} from '../../node-host/src/platform.js';
import type {AccountPool} from './pool.js';
type Options={provider:string;model:string;signal?:AbortSignal};
type Chunk={type:string;reason?:{kind:string;failure?:{status?:number;code:string;message:string;providerRetryAfterMs?:number}}};
export class DshStream{
  private replay=new WeakSet<object>();
  constructor(private pool:AccountPool){}
  retrying(options:object){return this.replay.has(options);}
  stream<T extends Options,C extends Chunk>(options:T,providers:Provider[],next:()=>AsyncIterable<C>,
    issue:(other:T)=>AsyncIterable<C>):AsyncIterable<C>{
    if(this.replay.has(options))return next();
    const primary=options.provider.replace(/--responses$/,'');
    const suffix=options.provider.slice(primary.length);
    const family=providers.filter(p=>!suffix||p.id===primary||p.metadata?.models?.some(m=>
      m.id===options.model&&m.webSearchMode!=='off'&&m.webSearchMethod?.startsWith('responses:')));
    const candidates=this.pool.candidates(family,primary,options.model);
    if(candidates.length===0)return next();
    return this.route(candidates,options,suffix,next,issue);
  }
  private async *route<T extends Options,C extends Chunk>(accounts:Provider[],options:T,suffix:string,next:()=>AsyncIterable<C>,
    issue:(other:T)=>AsyncIterable<C>){
    for(const [i,p] of accounts.entries()){
      options.signal?.throwIfAborted();
      const route=p.id+suffix;
      const request={...options,provider:route};
      this.replay.add(request);
      let exposed=false,retry=false;
      try{
        const stream=route===options.provider?next():issue(request);
        for await(const chunk of stream){
          if(chunk.type==='finish'){
            const f=chunk.reason?.failure;
            if(chunk.reason?.kind==='error'&&f){
              const reason=f.code==='RATE_LIMITED'?429:0;
              const status=f.status??Number(f.message.match(/(?:^|\b)(402|429|50[0-9])\b/)?.[1]??reason);
              const ms=f.providerRetryAfterMs??(/(?:5h|5 hours|5 小时)/i.test(f.message)?18000000:undefined);
              const change=this.pool.report(p.id,status,ms!=null?new Headers({'Retry-After':String(ms/1000)}):undefined);
              if(!exposed&&change&&i+1<accounts.length&&!options.signal?.aborted){
                this.pool.entry(p.id).switches++;
                retry=true;
                break;
              }
            }else if(chunk.reason?.kind!=='aborted')this.pool.report(p.id,200);
          }
          // Neither a partial reply nor a tool call can be replayed.
          exposed=true;yield chunk;
        }
      }finally{this.replay.delete(request);}
      if(!retry)return;
    }
  }
}
