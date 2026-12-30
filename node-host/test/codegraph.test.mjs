import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,rm,writeFile,mkdir,symlink,unlink} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {setTimeout as wait} from 'node:timers/promises';
import {parseFile} from '../dist/plugins/hoshino-code-intel/indexer.js';
import {CodegraphClient} from '../dist/plugins/hoshino-code-intel/worker.js';
const examples={
  js:'function parent(x){ return child(x) }',
  ts:'export function parent(x:string){ return child(x) }',
  kt:'class Foo {\n fun parent(x:Int) = child(x)\n}',
  py:'def parent(x):\n  return child(x)\n',
  go:'package pkg\nfunc parent(x int) int { return child(x) }\n',
  rs:'pub fn parent(x:i32)->i32 { child(x) }',
  glsl:'uniform vec3 sun; vec3 parent(vec3 a){return child(a);}'
};
for(const [lang,text] of Object.entries(examples))test('Tree-sitter '+lang+' definitions + edges',async()=>{
  const r=await parseFile('sample.'+lang,text);
  assert.ok(r.symbols.find(x=>x.name==='parent'),JSON.stringify(r.symbols));
  assert.ok(r.edges.find(x=>x.target==='child'&&x.caller==='parent'),JSON.stringify(r.edges));
  assert.equal(r.hasErrors,false);
});
test('incremental DB, inotify edits, deletion, cache reuse, ignore and symlink exclusion',{timeout:30000},async t=>{
  const base=await mkdtemp(join(tmpdir(),'graph-')),root=join(base,'project'),home=join(base,'home');
  await mkdir(root);await mkdir(join(root,'assets'));
  await writeFile(join(root,'assets','shader.frag'),examples.glsl);
  await writeFile(join(root,'.hoshinoignore'),'*.py\nassets/\n');
  await writeFile(join(root,'skip.py'),examples.py);await writeFile(join(root,'src.ts'),examples.ts);
  await symlink(join(root,'src.ts'),join(root,'link.ts'));
  let c=new CodegraphClient(root,home);
  t.after(async()=>{c.close();await rm(base,{recursive:true,force:true,maxRetries:4});});
  const query=(operation='stats',query='')=>c.query({operation,query});
  const stats=await query();assert.equal(stats.rows.files,1);assert.equal(stats.parsed,1);
  assert.equal((await query('callers','child')).rows[0].caller,'parent');
  await writeFile(join(root,'src.ts'),'function fixed(){}');
  let changed=false;
  for(let i=0;i<50&&!changed;i++){await wait(30);changed=(await query('definition','fixed')).rows.length===1;}
  assert.ok(changed);assert.equal((await query('definition','parent')).rows.length,0);
  c.close();c=new CodegraphClient(root,home);
  assert.equal((await query()).parsed,0);
  await unlink(join(root,'.hoshinoignore'));await wait(100);
  assert.equal((await query()).rows.files,3);
  await unlink(join(root,'src.ts'));await wait(100);
  assert.equal((await query('search','fix')).rows.length,0);
});
