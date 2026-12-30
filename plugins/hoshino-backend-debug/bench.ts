import {probe,type Case,assertLocal} from './probe.js';
export async function bench(port:number,cases:Case[],seeds:number[],count=24,concurrency=3,signal?:AbortSignal){
  if(!Array.isArray(cases)||!cases.length||cases.length>32)throw Error('请提供一组本地服务用例');
  if(!Array.isArray(seeds)||seeds.length<2||seeds.length>16||seeds.some(s=>!Number.isSafeInteger(s))||
    new Set(seeds).size!==seeds.length)throw Error('需要 2 至 16 个不同的种子');
  if(!Number.isSafeInteger(count)||count<cases.length||count>500||!Number.isInteger(concurrency)||concurrency<1||concurrency>8)
    throw Error('请求总数或并发超出调试预算');
  for(const item of cases)assertLocal(item);
  const results=[];
  for(const seed of seeds){
    let state=seed>>>0;
    const next=()=>((state=(Math.imul(state,1664525)+1013904223)>>>0)/4294967296);
    const order=Array.from({length:count},(_,i)=>i%cases.length);
    for(let i=order.length-1;i>0;i--){
      const j=Math.floor(next()*(i+1));[order[i],order[j]]=[order[j],order[i]];
    }
    const start=performance.now(),samples:number[]=[];
    let pos=0,errors=0;
    const statuses:Record<string,number>={};
    await Promise.all(Array.from({length:Math.min(concurrency,count)},async()=>{
      while(pos<count){
        signal?.throwIfAborted();
        const i=pos++,item=cases[order[i]],before=performance.now();
        try{
          const r=await probe(port,item,signal);
          statuses[r.status]=(statuses[r.status]??0)+1;
          if(!r.pass)errors++;
        }catch{signal?.throwIfAborted();errors++;}
        samples.push(performance.now()-before);
      }
    }));
    const total=performance.now()-start;
    samples.sort((a,b)=>a-b);
    const pct=(p:number)=>samples[Math.ceil(p*count)-1];
    results.push({seed,requests:count,errors,statuses,p50:pct(.5),p95:pct(.95),p99:pct(.99),rps:1000*count/total,
      caseCounts:cases.map((_,i)=>order.filter(j=>j===i).length)});
  }
  return {pass:results.every(r=>!r.errors),unit:'ms',concurrency,results};
}
