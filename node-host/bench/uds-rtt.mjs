import {createServer,Socket} from 'node:net';
import {spawn} from 'node:child_process';
import {once} from 'node:events';
import {randomUUID} from 'node:crypto';
import {strict as assert} from 'node:assert';
import {fstatSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {UdsClient,Frames,header} from '../dist/node-host/src/uds-client.js';
function echo(socket){
  let ready=false;
  const frames=new Frames((id,b)=>{
    const r=JSON.parse(b);
    if(!ready){assert.ok(r.auth);ready=true;}
    const bytes=Buffer.from(JSON.stringify({ok:true,value:r.body}));
    socket.cork();socket.write(header(id,bytes.length));socket.write(bytes);socket.uncork();
  });
  socket.on('data',data=>frames.push(data));
}
if(process.argv.includes('--echo')){
  // Node's IPC pipes on Linux are a pair of connected AF_UNIX stream sockets.
  assert.equal(fstatSync(3).isSocket(),true);
  echo(new Socket({fd:3,readable:true,writable:true}));
  process.stdout.write('ready');
}else{
  const address='\0hoshino-'+randomUUID();
  const server=createServer(echo);
  const samples=[];
  let startupMs,child,kind='abstract',bound=false;
  const client=new UdsClient(address,randomUUID());
  try{
    try{server.listen(address);await once(server,'listening');bound=true;}
    catch(e){
      if(!['EACCES','EPERM'].includes(e.code))throw e;
      kind='socketpair';
      const spawning=performance.now();
      child=spawn(process.execPath,[fileURLToPath(import.meta.url),'--echo'],{stdio:['ignore','pipe','inherit','pipe']});
      // Await server readiness exactly as we do for the abstract listener. Do not relax auth deadlines.
      const ready=await Promise.race([once(child.stdout,'data'),once(child,'exit').then(()=>{throw Error('echo exited');}),
        new Promise((_,reject)=>setTimeout(()=>reject(Error('echo startup')),30000).unref())]);
      assert.equal(ready[0].toString(),'ready');
      startupMs=performance.now()-spawning;
      client.attach(child.stdio[3]);
    }
    for(let i=0;i<1100;i++){
      const start=performance.now();
      const r=await client.call('phone',{i,action:'observe',source:'fixture',summary:'步'.repeat(320)});
      const elapsed=performance.now()-start;
      assert.equal(r.i,i);if(i>=100)samples.push(elapsed);
    }
    samples.sort((a,b)=>a-b);
    const p50=samples[499],p95=samples[949];
    console.log(JSON.stringify({benchmark:'uds-rtt',scope:'Linux AF_UNIX, Node echo, 1 KiB, no Android',kind,startupMs,warmup:100,samples:samples.length,p50,p95,unit:'ms',pass:p50<=1.5&&p95<=4}));
    if(p50>1.5||p95>4)process.exitCode=1;
  }finally{client.close();if(bound)server.close();child?.kill();}
}
