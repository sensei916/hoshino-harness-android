import assert from 'node:assert/strict';
import {performance} from 'node:perf_hooks';
import {resolve} from 'node:path';
import {pathToFileURL} from 'node:url';
// The comparison module is the unmodified, locally compiled 280, not a hand-coded approximation.
if(!process.argv[2])throw Error('Pass the compiled 280 hoshino-stability/core.js');
const base=await import(pathToFileURL(resolve(process.argv[2])).href), current=await import('../dist/plugins/hoshino-stability/core.js');
const user=(i)=>({role:'user',source:{kind:'user'},content:[{type:'text',text:'B'+i}]});
const log=[];
for(let i=0;i<3600;i++){if(i%4===0)log.push(user(i));log.push({role:'assistant',content:[{type:'tool-call',id:'r0',name:'read',arguments:'{}'},{type:'tool-call',id:'r1',name:'read',arguments:'{}'}]});if(i%7)log.push({role:'tool',toolCallId:'r1',content:[{type:'text',text:String(i)}]});if(i%5)log.push({role:'tool',toolCallId:'r0',content:[{type:'text',text:String(i)}]});if(i%17===0)log.push({role:'tool',toolCallId:'orphan',content:[{type:'text',text:'unused'}]});}
const opts={mergeSameRole:false},run=fn=>fn(log,new Set(),opts);assert.deepEqual(run(base.guardTranscript),run(current.guardTranscript));
const times={before:[],after:[]},measure=(key,fn)=>{const a=performance.now();run(fn);times[key].push(Math.round((performance.now()-a)*10)/10);};
for(let i=0;i<7;i++){if(i%2){measure('after',current.guardTranscript);measure('before',base.guardTranscript);}else{measure('before',base.guardTranscript);measure('after',current.guardTranscript);}}
const mid=a=>[...a].sort((a,b)=>a-b)[Math.floor(a.length/2)];console.log(JSON.stringify({observedMessages:log.length,batches:3600,sameOutput:true,runs:times,medianMs:{before:mid(times.before),after:mid(times.after)},ratio:mid(times.before)/mid(times.after)}));
