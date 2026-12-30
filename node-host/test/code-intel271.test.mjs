import {test} from 'node:test';import assert from 'node:assert/strict';import {mkdtemp,writeFile,rm,readFile,mkdir,symlink} from 'node:fs/promises';import {tmpdir} from 'node:os';import {join} from 'node:path';
import {transact,digest,proposed} from '../dist/plugins/hoshino-code-intel/patch.js';import {inspect} from '../dist/plugins/hoshino-code-intel/intel.js';
const setup=async t=>{const p=await mkdtemp(join(tmpdir(),'ci271-'));t.after(()=>rm(p,{recursive:true,force:true}));return p;};
const edit=(path,old,s)=>({path,sha256:digest(old),before:old,after:s});const nop=async()=>{};
test('multi-file anchored and unified operation preserves unrelated text and CRLF; stale second file leaves first unchanged',async t=>{
 const p=await setup(t);await writeFile(join(p,'a.ts'),'one\ntwo\n');await writeFile(join(p,'b.ts'),'a\r\nb\r\n');const e={path:'b.ts',sha256:digest('a\r\nb\r\n'),diff:'--- a/b.ts\n+++ b/b.ts\n@@ -1,2 +1,2 @@\n a\n-b\n+B\n'};
 await assert.rejects(transact(p,[edit('a.ts','one\ntwo\n','new'),{...e,sha256:'0'.repeat(64)}],nop),/Stale/);assert.equal(await readFile(join(p,'a.ts'),'utf8'),'one\ntwo\n');
 await transact(p,[{path:'a.ts',sha256:digest('one\ntwo\n'),before:'two',after:'dos'},e],nop);assert.equal(await readFile(join(p,'a.ts'),'utf8'),'one\ndos\n');assert.equal(await readFile(join(p,'b.ts'),'utf8'),'a\r\nB\r\n');
});
test('late ownership denial rolls back the first edit; link and traversal targets refused',async t=>{
 const p=await setup(t);for(const n of ['a','b'])await writeFile(join(p,n),n);let i=0;
 await assert.rejects(transact(p,[edit('a','a','A'),edit('b','b','B')],async()=>{if(++i===4)throw Error('lock changed')}),/rolled back/);assert.equal(await readFile(join(p,'a'),'utf8'),'a');assert.equal(await readFile(join(p,'b'),'utf8'),'b');
 await symlink(join(p,'a'),join(p,'link'));await assert.rejects(transact(p,[edit('link','a','x')],nop),/Linked/);await assert.rejects(transact(p,[edit('../a','a','x')],nop),/ordinary/);
});
test('declines overlapping anchored text, stale hunk positions, duplicate files, hidden configuration targets',async t=>{
 const p=await setup(t);await writeFile(join(p,'a'),'aaa');assert.throws(()=>proposed('aaa',{path:'a',sha256:digest('aaa'),before:'aa',after:'A'}),/ambiguous/);
 assert.throws(()=>proposed('a\n',{path:'b',sha256:digest('a\n'),diff:'@@ -2,1 +2,1 @@\n-a\n+b'}),/mismatch/);
 await assert.rejects(transact(p,[edit('a','aaa','a'),edit('a','aaa','b')],nop),/Duplicate/);await assert.rejects(transact(p,[edit('.git/config','a','b')],nop),/ordinary/);
});
test('real bundled TS language service: semantic error, exact definition/references from another file, tsconfig excludes, and map/exports/routes',async t=>{
 const p=await setup(t);await writeFile(join(p,'tsconfig.json'),JSON.stringify({include:['*.ts'],exclude:['ignored.ts'],compilerOptions:{strict:true,target:'ES2022',module:'ESNext',moduleResolution:'Bundler'}}));
 await writeFile(join(p,'a.ts'),'export function twice(n: number) { return n * 2; }\n');await writeFile(join(p,'b.ts'),"import {twice} from './a';\nexport const broken: string = twice(2);\n");await writeFile(join(p,'ignored.ts'),'let impossible: never = 1;');
 await writeFile(join(p,'routes.ts'),"declare const app: {get(path: string, fn: () => void): void};\napp.get('/health', () => {});");
 const d=await inspect(p,{operation:'diagnostics'});assert.equal(d.available,true);assert.equal(d.complete,true);assert.deepEqual(d.errors.map(x=>[x.path,x.line,x.code]),[['b.ts',2,'TS2322']]);assert.match(d.engine,/5\.9\.3/);
 const k=await inspect(p,{operation:'definition',path:'b.ts',line:2,column:33});assert.ok(k.items.some(i=>i.path==='a.ts'&&i.line===1),JSON.stringify(k));
 const ref=await inspect(p,{operation:'references',path:'a.ts',line:1,column:18});assert.ok(ref.items.some(i=>i.path==='b.ts'&&i.line===2));const m=await inspect(p,{operation:'map'});assert.equal(m.items.find(i=>i.path==='routes.ts').routes[0],'GET /health');
 assert.ok(m.items.find(i=>i.path==='a.ts').exports.some(x=>x.name==='twice'&&x.signature.includes('number')));await writeFile(join(p,'b.ts'),"import {twice} from './a';export const answer: number=twice(2)");assert.equal((await inspect(p,{operation:'diagnostics'})).errors.length,0);
});
test('unsupported language does not issue a false zero diagnostics PASS',async t=>{const p=await setup(t);await writeFile(join(p,'src.py'),'x = 1');const d=await inspect(p,{operation:'diagnostics',path:'src.py'});assert.equal(d.available,false);assert.equal(d.complete,false);});

test('all six tool definitions register against real upstream schema DSL with closed nested patch schema',async()=>{
 const {apply}=await import('../dist/plugins/hoshino-code-intel/index.js'),names=[];
 apply({androidBridge:{bootstrap:{workspace:'/unused',home:'/unused',safeMode:true}},hoshinoUnified:{component:()=>()=>{}},provide(){},effect(){},tools:{register(t){names.push(t.name)}}});
 assert.deepEqual(names,['codegraph_query','codegraph_refresh','apply_structured_patch','project_symbol_index','lsp_diagnostics','repo_map_snapshot']);
});
