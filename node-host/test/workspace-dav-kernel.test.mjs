import test from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {randomBytes} from 'node:crypto';
import {mkdtemp,mkdir,writeFile,readFile,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join,resolve} from 'node:path';
import {once} from 'node:events';
import {spawn} from 'node:child_process';

test('real Cordis boot + mobile control: native one-use consent, local DAV edit, separate explicit export and revocation', {timeout:35000},async t=>{
 const root=await mkdtemp(join(tmpdir(),'hh-dav-entry-')), workspace=join(root,'work');
 await mkdir(join(workspace,'handpicked'),{recursive:true});await writeFile(join(workspace,'handpicked','actual.txt'),'initial');
 const secret=()=>randomBytes(32).toString('base64url'),id=secret(),pass=secret(),key=secret();
 let claim=secret(),claimed=false,live=true,exportClaim='',ready;
 const up=new Promise(r=>ready=r);
 const bridge=createServer(async(req,res)=>{
   if(req.headers.authorization!=='Bearer '+key){res.writeHead(401).end();return;}
   let raw='';for await(const piece of req)raw+=piece;
   const a=JSON.parse(raw||'{}');let v={};
   if(req.url==='/ready')ready(a);
   if(req.url==='/workspace-dav-claim'){
     if(a.op==='start'&&a.proof===claim&&!claimed){claimed=true;v={id,password:pass,write:true,directory:'handpicked'};}
     else if(a.op==='export'&&a.proof===exportClaim&&exportClaim){exportClaim='';v={id};}
     else{res.writeHead(403).end('{}');return;}
   }
   if(req.url==='/workspace-dav-active')v={ok:live&&a.id===id};
   if(req.url==='/providers')v=[];
   res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(v));
 });
 bridge.listen(0,'127.0.0.1');await once(bridge,'listening');
 const child=spawn(process.execPath,['dist/node-host/src/main.js'],{cwd:resolve('.'),stdio:['pipe','ignore','pipe']});
 let log='';child.stderr.on('data',v=>log=(log+v).slice(-5000));
 child.stdin.end(JSON.stringify({callbackPort:bridge.address().port,callbackToken:key,home:join(root,'home'),workspace})+'\n');
 t.after(async()=>{if(child.exitCode===null&&child.signalCode===null){const end=once(child,'exit');child.kill();await end;} bridge.closeAllConnections();await new Promise(r=>bridge.close(r));await rm(root,{recursive:true,force:true});});
 const info=await Promise.race([up,once(child,'exit').then(()=>{throw Error('Startup failed: '+log);})]);
 const base='http://127.0.0.1:'+info.port;
 const cookie=(await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'})).headers.get('set-cookie').split(';')[0];
 const control=(op,arg)=>fetch(base+'/mobile/control',{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify({action:'workspace-dav-'+op,request:arg})});
 assert.equal((await control('start',{proof:secret()})).status,400);
 const started=await control('start',{proof:claim});assert.equal(started.status,200);const out=await started.json();
 assert.deepEqual(Object.keys(out).sort(),['count','port']);
 const url='http://127.0.0.1:'+out.port+'/actual.txt';
 const headers={Authorization:'Basic '+Buffer.from('hoshino:'+pass).toString('base64')};
 assert.equal(await(await fetch(url,{headers})).text(),'initial');
 assert.equal((await fetch(url,{method:'PUT',headers,body:'local edit'})).status,204);
 assert.equal(await readFile(join(workspace,'handpicked','actual.txt'),'utf8'),'initial');
 assert.equal((await control('export',{proof:claim})).status,400);
 exportClaim=secret();const onceProof=exportClaim;
 const exported=await(await control('export',{proof:onceProof})).json();
 assert.equal(Buffer.from(exported.changes[0].data,'base64').toString(),'local edit');
 assert.equal((await control('export',{proof:onceProof})).status,400);
 live=false; assert.equal((await fetch(url,{headers})).status,410);
 await control('stop',{id});await assert.rejects(fetch(url));
 assert.equal((await control('start',{proof:claim})).status,400);
 const registry=JSON.parse(await readFile('dist/generated-self-root/self/manifest.json','utf8')).tools;
 const {READ_TOOLS}=await import('../dist/plugins/android-policy/tier.js');
 assert.equal(READ_TOOLS.has('phone_workspace_share_status'),true);
 assert.equal([...READ_TOOLS].filter(name=>name.includes('workspace_share')||name.includes('workspace_dav')).length,1);
 const dav=registry.filter(x=>x.name.includes('workspace_share')||x.name.includes('workspace_dav'));
 assert.deepEqual(dav.map(x=>x.name),['phone_workspace_share_status']);
 assert.doesNotMatch(log,new RegExp(pass+'|'+onceProof+'|'+claim));
});
