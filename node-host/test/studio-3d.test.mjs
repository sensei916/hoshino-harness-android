import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,readFile,symlink,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {meshTask} from '../dist/plugins/hoshino-studio-3d/mesh-qa.js';
const rt=new StudioRuntime();
const setup=async t=>{const root=await mkdtemp(join(tmpdir(),'model-'));t.after(()=>rm(root,{recursive:true,force:true}));return root;};
test('Sculta WASM bevel GLB comes back through Python topology and actual four-view depth renderer',{timeout:90000},async t=>{
  const root=await setup(t);
  const a={code:'form = box(2,1.4,1) | bevel("all",0.1,3)',path:'studio/part.glb'};
  const built=await meshTask(rt,root,a,'build');
  assert.ok(built.ok,JSON.stringify(built));assert.equal(built.nonmanifoldEdges,0);
  assert.ok(built.faces>12);assert.equal((await readFile(join(root,a.path))).subarray(0,4).toString(),'glTF');
  const views=await meshTask(rt,root,a,'turntable');
  assert.equal(views.sha256,built.sha256);assert.equal(views.plate.coverage.length,4);
  assert.equal(views.plate.ok,true);assert.ok(views.plateSha);
  const over=await meshTask(rt,root,{...a,budget:1},'qa');
  assert.equal(over.ok,false);assert.equal(over.checks.poly_budget,false);
});
test('Python rounded corners, constrained output and rejected paths',async t=>{
  const root=await setup(t);
  const r=await meshTask(rt,root,{shape:'box',bevel:.08,path:'rounded.glb'},'build');
  assert.ok(r.ok);assert.equal(r.flippedNormals,0);
  await symlink(tmpdir(),join(root,'outside'));
  for(const path of ['outside/other.glb','../escape.glb','wrong.format']){
    await assert.rejects(meshTask(rt,root,{path},'build'));
  }
});
