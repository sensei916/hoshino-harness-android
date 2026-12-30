import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,readFile,writeFile,mkdir,rm,symlink} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {createHash} from 'node:crypto';
import {unzipSync} from 'fflate';
import {capsule} from '../dist/plugins/hoshino-outcome/capsule.js';
import {redact} from '../dist/plugins/hoshino-token-diet/rtk.js';
import {Worktrees} from '../dist/plugins/hoshino-unified/worktree.js';
import {TimeTravel} from '../dist/plugins/hoshino-unified/time-travel.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
async function fixture(t){
  const base=await mkdtemp(join(tmpdir(),'m4-timeline-'));t.after(()=>rm(base,{recursive:true,force:true}));
  const root=join(base,'project');await mkdir(root);
  await writeFile(join(root,'project.js'),'v1');await writeFile(join(root,'.env'),'sensitive');
  return {base,root};
}
test('restore two independent worktrees at a durable cut, diff branches, original unaffected and torn objects rejected',async t=>{
  const {base,root}=await fixture(t);
  const wt=new Worktrees(join(root,'hoshino-isolated'),join(base,'state.json'));
  let id=0;
  const travel=new TimeTravel(join(base,'history'),root,wt,{forkDsh:async(parent,seq)=>{assert.equal(parent,'main');assert.equal(seq,4);return 'child-'+(++id);}});
  const r=await travel.capture({root,owner:'main',seq:4,turn:1});
  assert.equal(r.files,1);
  await writeFile(join(root,'project.js'),'v2');
  await travel.capture({root,owner:'main',seq:8,turn:2});
  const {items}=await travel.list('main');assert.deepEqual(items.map(i=>i.seq),[8,4]);
  const a=await travel.fork('main',4,'left'),b=await travel.fork('main',4,'right');
  assert.equal(await readFile(join(root,a.path,'project.js'),'utf8'),'v1');
  await writeFile(join(root,b.path,'project.js'),'variant');
  const diff=await travel.compare(a.workspaceId,b.workspaceId);
  assert.equal(diff.total,1);assert.equal(diff.files[0].kind,'changed');
  assert.equal(await readFile(join(root,'project.js'),'utf8'),'v2');
  const sha=createHash('sha256').update('v1').digest('hex');
  await writeFile(join(base,'history','objects',sha.slice(0,2),sha),'torn');
  await assert.rejects(travel.fork('main',4),/校验/);
  assert.equal(wt.list().length,2);
});
test('capsule is a verified five-member handoff, excludes credential files, links and embedded secrets',async t=>{
  const {root}=await fixture(t);
  await writeFile(join(root,'private.conf'),'password=placeholder-sensitive');
  await symlink(join(root,'.env'),join(root,'linked'));
  const rt=new StudioRuntime();
  const result=await capsule(rt,root,{goal:'continue',next:'password=fixture-sensitive'},redact);
  const outer=unzipSync(await readFile(join(root,result.path)));
  assert.equal(Object.keys(outer).length,5);
  for(const line of Buffer.from(outer['SHA256SUMS.txt']).toString().trim().split('\n')){
    const [sum,file]=line.split('  ');assert.equal(createHash('sha256').update(outer[file]).digest('hex'),sum);
  }
  const note=Buffer.from(outer['HANDOFF.md']).toString();
  assert.ok(note.split('\n').length<=60&&!note.includes('fixture-sensitive'));
  const src=unzipSync(outer['source.zip']);assert.deepEqual(Object.keys(src),['project.js']);
  assert.equal(result.state,'UNVERIFIED');
});

test('forgetting a session retains shared blobs and removes exclusive history',async t=>{
  const {base,root}=await fixture(t);
  const wt=new Worktrees(join(root,'hoshino-isolated'),join(base,'state.json'));
  const history=new TimeTravel(join(base,'history'),root,wt,{});
  const shared=createHash('sha256').update('v1').digest('hex');
  const blob=join(base,'history','objects',shared.slice(0,2),shared);
  await Promise.all(['a','b'].map(owner=>history.capture({root,owner,seq:1,turn:1})));
  await history.forget('a');
  assert.equal(await readFile(blob,'utf8'),'v1');
  assert.equal((await history.list('b')).items.length,1);
  await history.forget('b');
  await assert.rejects(readFile(blob),{code:'ENOENT'});
});

test('native red/green comparison, compare-and-replace and one-step undo reject an intervening change',async t=>{
  const {base,root}=await fixture(t);
  const wt=new Worktrees(join(root,'hoshino-isolated'),join(base,'state.json'));
  const history=new TimeTravel(join(base,'history'),root,wt,{});
  await history.capture({root,owner:'a',seq:1,turn:1});
  const target=join(root,'project.js');
  await writeFile(target,'v2');
  const {files}=await history.changes('a',1,root);
  const [item]=files;
  const {diff}=await history.changes('a',1,root,{path:item.path,expected:item.after,scrub:redact});
  assert.deepEqual(diff.after,['v2']);
  await writeFile(target,'concurrent');
  await assert.rejects(history.restore('a',1,root,item.path,item.after));
  assert.equal(await readFile(target,'utf8'),'concurrent');
  await writeFile(target,'v2');
  const r=await history.restore('a',1,root,item.path,item.after);
  assert.equal(await readFile(target,'utf8'),'v1');
  await history.restore('a',1,root,item.path,r.digest,true);
  assert.equal(await readFile(target,'utf8'),'v2');
});
