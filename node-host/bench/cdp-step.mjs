import assert from 'node:assert/strict';
import {BrowserPool} from '../dist/plugins/hoshino-browser-cdp/pool.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {percentiles} from './tokens.mjs';
import {project,tap} from './browser-fixture.mjs';
const pool=new BrowserPool(new StudioRuntime());
const samples=[],sizes=[];
const header={tab:'active',width:390,height:844,sessionId:'benchmark'};
try{
  const p=await pool.dispatch({...header,action:'open',html:project});
  for(let i=1;i<=110;i++){
    const t=performance.now();
    const r=await pool.dispatch({...header,action:'step',actions:[tap],picture:true,delta:true});
    const dt=performance.now()-t;
    assert.ok(r.nodes.some(n=>n.label==='完成 '+i),'actual touch missing '+i);
    assert.ok(r.touch&&r.image&&r.issues.length===0);
    if(i>10){samples.push(dt);sizes.push(Buffer.byteLength(r.image,'base64'));}
  }
  const stats=percentiles(samples),pass=stats.p95<=276;
  console.log(JSON.stringify({benchmark:'cdp-step',platform:'Linux desktop',engine:p.engine,capture:p.capture,method:'CDP touch + rAF + AX delta + JPEG72',width:390,height:844,
    meanJpegBytes:Math.round(sizes.reduce((a,b)=>a+b,0)/sizes.length),...stats,pass}));
  if(!pass)process.exitCode=1;
}finally{await pool.dispose();}
