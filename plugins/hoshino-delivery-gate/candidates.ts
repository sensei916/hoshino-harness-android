import {createHash} from 'node:crypto';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {DeliveryLedger,matrix} from './engine.js';
export type CandidateScore={ok:boolean;pass:number;tests:number;repeatable:boolean;keys:string[];tip:string;trace:string};

/** Judge independently of any agent-supplied claim. Suites are upstream contracts, not candidate files. */
export async function judgeCandidate(rt:StudioRuntime,session:string,root:string,tests:string[],signal:AbortSignal):Promise<CandidateScore>{
  if(!tests.length||tests.length>32)throw Error('缺少独立验收套件');
  const ledger=new DeliveryLedger(),t=ledger.begin(session,1,root);
  const run=async(exe:string,args:string[])=>{
    const r=await rt.run(exe,args,{cwd:root,timeoutMs:150000,signal,sid:session});
    return r.stdout.toString().replace(/\r/g,'');
  };
  const head=async()=>(await run('git',['rev-parse','HEAD'])).trim();
  const clean=async()=>!(await run('git',['status','--porcelain=v1','--untracked-files=all'])).trim();
  const tip=await head();if(!await clean())throw Error('验收前副本含未提交内容');
  for(const test of tests){
    if(!/\.[cm]?js$/.test(test))throw Error('需要项目内独立的 Node 测试');
    const path=await rt.file(root,test);
    await run(process.execPath,['--check',path]);
  }
  ledger.record(t,'static',true,'验收脚本已通过语法检查');
  const probe=async()=>{
    const output=await run(process.execPath,['--test','--test-reporter=tap','--test-concurrency=1',...tests.map(f=>'./'+f)]);
    const summary=Object.fromEntries(['tests','pass','fail','skipped','cancelled','todo'].map(k=>
      [k,Number(output.match(new RegExp('^# '+k+' (\\d+)$','m'))?.[1])]));
    if(!summary.pass||summary.pass!==summary.tests||summary.fail!==0||summary.skipped!==0||summary.cancelled!==0||summary.todo!==0)
      throw Error('套件包含遗漏、失败或空测试');
    if(!await clean()||await head()!==tip)throw Error('套件改变了候选副本');
    const names=output.split('\n').filter(v=>/^\s*ok \d+ - /.test(v)).map(x=>x.trim());
    return {tests:summary.tests,pass:summary.pass,trace:createHash('sha256').update(JSON.stringify(names)).digest('hex')};
  };
  const a=await probe(),b=await probe(),repeatable=a.trace===b.trace&&a.pass===b.pass;
  ledger.record(t,'deps',true,'套件在独立副本可完整加载');
  ledger.record(t,'execution',true,'通过 '+a.pass+' 项');
  ledger.record(t,'idempotency',repeatable,'两轮用例、结果与提交一致');
  const proof=ledger.snapshot(session,1).proof,keys=matrix.script.filter(k=>proof[k]?.ok);
  return {...a,repeatable,keys,tip,ok:keys.length===matrix.script.length};
}
