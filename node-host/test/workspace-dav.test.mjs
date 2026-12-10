import test from 'node:test';
import {request} from 'node:http';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,writeFile,readFile,rm,symlink,link} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {randomBytes} from 'node:crypto';
import {snapshot} from '../dist/plugins/hoshino-workspace-dav/paths.js';
import {listenSnapshot} from '../dist/plugins/hoshino-workspace-dav/dav.js';

async function setup(t,write){
  const root=await mkdtemp(join(tmpdir(),'hh-dav-fixture-'));t.after(()=>rm(root,{recursive:true,force:true}));
  await mkdir(join(root,'out')); await writeFile(join(root,'out','文 & 字.txt'),'first');
  await writeFile(join(root,'out','.env'),'excluded'); await writeFile(join(root,'unshared.txt'),'outside');
  const tree=await snapshot(root,'out'); const secret=randomBytes(32).toString('base64url');
  let live=true;
  const server=await listenSnapshot(tree,secret,write,()=>true,async()=>live);
  t.after(()=>server.close());
  const base='http://127.0.0.1:'+server.port+'/';
  const headers={authorization:'Basic '+Buffer.from('hoshino:'+secret).toString('base64')};
  const req=(method,key='',extra={},data)=>fetch(base+key,{method,headers:{...headers,...extra},...(data!=null&&{body:data})});
  return {root,tree,server,base,req,revoke:()=>{live=false;}};
}
test('owner-selected immutable snapshot: authentication, collection metadata, unicode, read-only default and immediate revoke',async t=>{
  const f=await setup(t,false);
  assert.equal((await fetch(f.base,{method:'OPTIONS'})).status,401);
  assert.equal((await fetch(f.base,{method:'PROPFIND'})).status,401);
  const response=await f.req('PROPFIND','',{depth:'1'});assert.equal(response.status,207);
  const list=await response.text();assert.match(list,/文 &amp; 字.txt/);assert.doesNotMatch(list,/excluded|unshared|\.env/);
  const key=encodeURIComponent('文 & 字.txt');
  const head=await f.req('HEAD',key);assert.equal(head.headers.get('content-length'),'5');assert.ok(head.headers.get('etag'));
  await writeFile(join(f.root,'out','文 & 字.txt'),'later');assert.equal(await (await f.req('GET',key)).text(),'first');
  assert.equal((await f.req('PUT','new.txt',{},'no')).status,405);
  assert.equal((await f.req('PROPFIND','',{depth:'infinity'})).status,403);
  assert.equal((await f.req('GET',key,{origin:'http://example.invalid'})).status,403);
  // fetch overwrites Host with the destination; put an actual mismatched authority on the wire.
  const wrongHost=await new Promise((resolve,reject)=>{const req=request(f.base+key,{headers:{host:'other.invalid'}},res=>{res.resume();resolve(res.statusCode)});req.on('error',reject);req.end();});
  assert.equal(wrongHost,403);
  f.revoke();assert.equal((await f.req('GET',key)).status,410);
  f.server.close();await assert.rejects(fetch(f.base));
});
test('write mode changes only in-memory export; precondition, size and non-supported operations fail without touching originals',async t=>{
  const f=await setup(t,true);const key=encodeURIComponent('文 & 字.txt');
  const old=(await f.req('HEAD',key)).headers.get('etag');
  assert.equal((await f.req('PUT',key,{'if-match':old},'revised')).status,204);
  assert.equal((await f.req('PUT',key,{'if-match':old},'bad')).status,412);
  assert.equal((await f.req('PUT',key,{},Buffer.alloc(2*1024*1024+1))).status,413);
  assert.equal((await f.req('MKCOL','folder')).status,201);
  assert.equal((await f.req('PUT','folder/new.txt',{'if-none-match':'*'},'new')).status,201);
  assert.equal((await f.req('PUT','folder/new.txt',{'if-none-match':'*'},'overwrite')).status,412);
  assert.equal((await f.req('DELETE',key)).status,405);
  assert.equal(await readFile(join(f.root,'out','文 & 字.txt'),'utf8'),'first');
  assert.deepEqual(f.server.changes().map(x=>[x.path,x.data&&Buffer.from(x.data,'base64').toString()]),
    [['文 & 字.txt','revised'],['folder',null],['folder/new.txt','new']]);
});
test('only direct visible regular files and anchored child directories can enter the share',async t=>{
  const root=await mkdtemp(join(tmpdir(),'hh-snap-fixture-'));t.after(()=>rm(root,{recursive:true,force:true}));
  await mkdir(join(root,'allowed'));await mkdir(join(root,'aside'));await writeFile(join(root,'aside','sample.txt'),'not selected');
  await symlink(join(root,'aside'),join(root,'shortcut'));await assert.rejects(snapshot(root,'shortcut'));
  await symlink(join(root,'aside'),join(root,'allowed','nested'));await assert.rejects(snapshot(root,'allowed'));
  await rm(join(root,'allowed','nested'));await link(join(root,'aside','sample.txt'),join(root,'allowed','linked'));await assert.rejects(snapshot(root,'allowed'));
  for(const path of ['', '.', '../aside', '.git','/root','aside%2ftest','a//b'])await assert.rejects(snapshot(root,path));
});
test('when the selected directory is replaced while a snapshot is copied, the session does not publish either directory',async t=>{
  // Deterministically reorder two ordinary owner edits instead of relying on timing or a stress loop.
  const f=(await import('node:fs')).default;
  const {syncBuiltinESMExports}=await import('node:module');
  const root=await mkdtemp(join(tmpdir(),'hh-snap-replace-'));t.after(()=>rm(root,{recursive:true,force:true}));
  await mkdir(join(root,'selection'));await writeFile(join(root,'selection','first.txt'),'first');
  const old=f.promises.opendir.bind(f.promises);
  let swapped=false;
  const hook=t.mock.method(f.promises,'opendir',async(path,...args)=>{
    if(!swapped&&String(path).startsWith('/proc/self/fd/')){
      swapped=true;
      await f.promises.rename(join(root,'selection'),join(root,'archive'));
      await mkdir(join(root,'selection'));await writeFile(join(root,'selection','second.txt'),'second');
    }
    return old(path,...args);
  });
  syncBuiltinESMExports();
  try {await assert.rejects(snapshot(root,'selection'));assert.ok(swapped);}
  finally{hook.mock.restore();syncBuiltinESMExports();}
});
