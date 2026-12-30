import test from 'node:test';
import assert from 'node:assert/strict';
import {writeFile,mkdtemp,rm,symlink,link,mkdir} from 'node:fs/promises';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import sharp from 'sharp';
import {kernel} from '../fixtures/m45.mjs';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {projectView} from '../dist/plugins/hoshino-codex-native/project.js';
import {redact} from '../dist/plugins/hoshino-token-diet/rtk.js';
const rt=new StudioRuntime();
const scene='<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 350 200"><defs><linearGradient id="a"><stop stop-color="#007467"/></linearGradient></defs><circle r="60" cx="140" cy="95" fill="url(#a)"/></svg>';
test('chat mobile/control renders the current SVG, notices revisions, redacts and pages the current project',async t=>{
  const k=await kernel(t),sid=await k.create();
  const src='src/test.ts',svg='drawing.svg';
  await mkdir(join(k.workspace,'src'));
  await writeFile(join(k.workspace,svg),scene);
  await writeFile(join(k.workspace,src),'const password = "sample_only";\n'.repeat(170));
  const read=q=>k.ctl(sid,{op:'project-view',action:'read',...q});
  const index=await read({action:'list'});
  assert.ok(index.files.some(x=>x.path===src));
  const a=await read({path:src});
  assert.equal(a.masked,true);assert.equal(a.lines.length,160);
  assert.doesNotMatch(JSON.stringify(a),/sample_only/);
  assert.equal((await read({path:src,sha256:a.sha256})).unchanged,true);
  const b=await read({path:src,line:161});
  assert.equal(b.line,161);assert.equal(b.lines.length,11);
  await writeFile(join(k.workspace,src),'export const x = 19;');
  const c=await read({path:src,sha256:a.sha256});
  assert.notEqual(c.sha256,a.sha256);assert.match(c.lines[0],/19/);
  const d=await read({path:svg});
  assert.ok(d.webp,d.previewNote);
  const out=await sharp(Buffer.from(d.webp,'base64')).metadata();
  assert.equal(out.format,'webp');assert.equal(out.width,1080);
  assert.ok(!k.callbacks.includes('/approve'));
});
test('private directories, ambiguous paths and dynamic SVG cannot enter a preview',async t=>{
  const root=await mkdtemp(join(tmpdir(),'project-entry-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const read=(path,action='read')=>projectView(rt,root,{action,path},redact);
  await mkdir(join(root,'private'));
  await writeFile(join(root,'private/local.ts'),'private data');
  await writeFile(join(root,'secrets.json'),'{}');
  await writeFile(join(root,'large.ts'),'x'.repeat(400*1024));
  await writeFile(join(root,'bad.ts'),Buffer.from([0,1,255]));
  await symlink('private/local.ts',join(root,'alias.ts'));
  await link(join(root,'private/local.ts'),join(root,'alias2.ts'));
  for(const path of ['private/local.ts','secrets.json','large.ts','bad.ts','alias.ts','alias2.ts','../user.ts','/tmp/foo.ts','.git/config.js'])
    await assert.rejects(read(path));
  assert.ok((await read('','list')).files.every(x=>x.path==='bad.ts'));
  for(const tag of ['<script>console.log(1)</script>','<image href="asset.jpg"/>','<use href="other.svg"/>','<path fill="url(other.svg)"/>','<g onload="a()"/>']){
    await writeFile(join(root,'safe.svg'),scene.replace('</svg>',tag+'</svg>'));
    const r=await read('safe.svg');
    assert.ok(r.previewNote&&!r.webp,tag);
  }
  await writeFile(join(root,'cert.txt.ts'),'-----BEGIN PRIVATE KEY-----\nfixture_only\n-----END PRIVATE KEY-----');
  const value=await read('cert.txt.ts');
  assert.ok(value.masked&&!JSON.stringify(value).includes('fixture_only'));
});
