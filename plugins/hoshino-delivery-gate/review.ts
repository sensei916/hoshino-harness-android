import type {Context} from '../../node-host/src/platform.js';
import type {DeliveryLedger,Domain,Ticket} from './engine.js';
import {matrix} from './engine.js';

export class Reviews {
  private runs=new Map<string,string>();
  forget(id:string){this.runs.delete(id);}
  async crossCheck(ctx:Context,led:DeliveryLedger,t:Ticket,domains:Domain[],signal:AbortSignal){
    if(!domains.some(d=>['web','api','script','android'].includes(d)))return;
    const entry=ctx.get('hoshinoCodex'),rt=ctx.get('studioRuntime');
    if(!entry?.checkpoint(t.session)||!rt)return;
    const snap=led.snapshot(t.session,t.turn);
    const ready=domains.flatMap(d=>matrix[d].slice() as string[]).every(k=>(snap.proof as any)[k]?.ok);
    if(!ready&&!snap.status?.changeStrategy)return;
    const stamp=JSON.stringify([t.turn,t.revision,t.subject]);
    if(this.runs.get(t.session)===stamp)return;
    this.runs.set(t.session,stamp);
    let changes=false;
    try{
      const r=await rt.run('git',['--no-optional-locks','status','--porcelain=v1','--untracked-files=normal','--','.'],
        {cwd:t.subject,signal,sid:t.session,timeoutMs:10000,maxBytes:1024*1024});
      changes=r.stdout.length>0;
    }catch{signal.throwIfAborted();}
    if(!changes)return;
    try{
      const result=await entry.review(t.session,AbortSignal.any([signal,AbortSignal.timeout(150000)]));
      if(result.status==='received'&&result.sha256){
        const issues=(result.severe??0)>0;
        led.record(t,'codex_review',!issues,'P0/P1 '+result.severe+' · '+result.sha256+(issues?' · '+result.summary:''));
        return;
      }
    }catch{signal.throwIfAborted();}
    led.record(t,'codex_review',false,'未取得本轮代码复核结论。请检查审查服务和可用额度。');
    this.runs.delete(t.session);
  }
}
