import {CodegraphClient} from '../dist/plugins/hoshino-code-intel/worker.js';
import {mkdtemp,rm,readFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import assert from 'node:assert/strict';
import {root,percentiles,comparison} from './tokens.mjs';
const home=await mkdtemp(join(tmpdir(),'graph-bench-'));
const project=join(root,'plugins'),graph=new CodegraphClient(project,home);
try{
  const start=performance.now();
  const stats=await graph.query({operation:'stats'},AbortSignal.timeout(300000));
  const coldMs=performance.now()-start;
  assert.ok(stats.rows.symbols>1000);assert.ok(!stats.truncated);
  const queries=[
    ['fusionRouter','hoshino-codex-native/fusion-router.ts'],
    ['modeAllows','hoshino-m2/tool-mask.ts'],
    ['AccountPool','hoshino-quota-router/pool.ts'],
    ['parseFile','hoshino-code-intel/indexer.ts'],
    ['recordRequest','hoshino-context/core.ts'],
    ['compress','hoshino-token-diet/rtk.ts']
  ];
  const samples=[],raw=[],slices=[];
  for(let i=0;i<330;i++){
    const [query,path]=queries[i%queries.length];
    const start=performance.now(),res=await graph.query({operation:'definition',query});
    const elapsed=performance.now()-start;
    const row=res.rows.find(x=>x.path===path);assert.ok(row,query+' has no definition at '+path);
    if(i>=30)samples.push(elapsed);
    if(i<queries.length){
      const text=await readFile(join(project,path),'utf8');
      assert.ok(text.split('\n')[row.line-1].includes(query));
      raw.push(text);slices.push({...row,signature:text.split('\n')[row.line-1]});
    }
  }
  const t=percentiles(samples),size=comparison('定位 6 个符号及其签名，完整文件与定位结果对比',raw,slices);
  const pass=t.p95<=25&&size.saved>=.7;
  console.log(JSON.stringify({benchmark:'codegraph',scope:'Linux, Hoshino plugins, worker + SQLite, o200k_base input',coldMs,stats,...t,token:size,pass}));
  if(!pass)process.exitCode=1;
}finally{graph.close();await rm(home,{recursive:true,force:true,maxRetries:4});}
