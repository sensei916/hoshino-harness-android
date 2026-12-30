import test from 'node:test';
import assert from 'node:assert/strict';
import {Duplex} from 'node:stream';
import {Frames,header,UdsClient,LIMIT} from '../dist/node-host/src/uds-client.js';
test('binary frame parser handles one-byte fragments, coalescing and invalid lengths',()=>{
  const rows=[],f=new Frames((id,b)=>rows.push([id,b.toString()]));
  const b=Buffer.from('你好'),payload=Buffer.concat([header(3,b.length),b,header(4,1),Buffer.from('x')]);
  for(const n of payload)f.push(Buffer.from([n]));f.push(payload);
  assert.deepEqual(rows,[[3,'你好'],[4,'x'],[3,'你好'],[4,'x']]);
  for(const h of [Buffer.alloc(12),header(1,0),header(3,LIMIT+1)])assert.throws(()=>new Frames(()=>{}).push(h));
});
test('auth first, cancellation and disconnect do not replay side effects',async()=>{
  const frames=[],client=new UdsClient('unused','fixture');
  const sock=new Duplex({read(){},write(b,_,cb){parser.push(b);cb();}});
  const parser=new Frames((id,b)=>{
    const body=JSON.parse(b);frames.push(body);
    if(body.auth||body.method==='ok'){
      const reply=Buffer.from(JSON.stringify({ok:true,value:42}));sock.push(Buffer.concat([header(id,reply.length),reply]));
    }else if(body.method==='disconnect')sock.destroy();
  });
  client.attach(sock);
  assert.equal(await client.call('ok'),42);assert.equal(frames[0].auth,'fixture');
  const ctrl=new AbortController(),waiting=client.call('slow',{},ctrl.signal);
  await new Promise(setImmediate);ctrl.abort();
  await assert.rejects(waiting);await new Promise(setImmediate);
  assert.ok(frames.some(x=>x.cancel===2));
  await assert.rejects(client.call('disconnect'),/没有自动重放/);
  assert.equal(frames.filter(x=>x.method==='disconnect').length,1);
});
