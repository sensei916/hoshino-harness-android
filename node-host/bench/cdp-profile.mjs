// Diagnose slow phases of the same render path without discarding slow samples.
import {BrowserPool} from '../dist/plugins/hoshino-browser-cdp/pool.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {Pipe} from '../dist/plugins/hoshino-browser-cdp/pipe.js';
import {percentiles} from './tokens.mjs';
import {project,tap} from './browser-fixture.mjs';
import {strict as assert} from 'node:assert';

const common={width:390,height:844,sessionId:'profile',tab:'touch'};
const rows=[];
const pool=new BrowserPool(new StudioRuntime());
let phase;
const request=Pipe.prototype.command;
Pipe.prototype.command=async function(method,params,sid,...rest){
  const opened=performance.now();
  let label=method;
  if(method==='Runtime.evaluate'){
    label=params.expression.includes('requestAnimationFrame')?'rAF':params.expression.includes('querySelectorAll')?'DOM':'target';
  }else if(method==='Input.dispatchTouchEvent')label=params.type;
  try{return await request.call(this,method,params,sid,...rest);}
  finally{if(phase)phase[label]=performance.now()-opened;}
};
try{
  const initial=await pool.dispatch({...common,action:'open',html:project});
  const count=Number(process.argv[2]??60);
  for(let i=1;i<=10+count;i++){
    phase={};
    const start=performance.now();
    const out=await pool.dispatch({...common,action:'step',actions:[tap],picture:true,delta:true});
    phase.total=performance.now()-start;
    assert.ok(out.touch&&out.nodes.some(n=>n.label==='完成 '+i));
    assert.ok(out.image&&out.issues.length===0);
    if(i>10)rows.push(phase);
  }
  const phases=Object.fromEntries(Object.keys(rows[0]).map(key=>[key,percentiles(rows.map(r=>r[key]))]));
  const worst=rows.toSorted((a,b)=>b.total-a.total).slice(0,5);
  console.log(JSON.stringify({device:initial.engine,samples:count,phases,worst,rows}));
}finally{await pool.dispose();}
