import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,writeFile,rm,readFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {compose} from '../dist/plugins/hoshino-studio-media/cut-compose.js';
import {synth} from '../dist/plugins/hoshino-studio-media/foley.js';
import {qaGrid} from '../dist/plugins/hoshino-studio-media/qa-grid.js';
const rt=new StudioRuntime();
async function fixture(t,black=false){
  const cwd=await mkdtemp(join(tmpdir(),'media-'));t.after(()=>rm(cwd,{recursive:true,force:true}));
  await rt.run('ffmpeg',['-hide_banner','-f','lavfi','-i',(black?'color=black':'testsrc2')+':size=480x270:rate=30:duration=4'.replace(/^:/,black?':':'='),
    '-f','lavfi','-i',black?'anullsrc=d=4:r=48000':'sine=frequency=531:duration=4:sample_rate=48000',
    '-c:v','libx264','-threads','2','-pix_fmt','yuv420p','-c:a','aac','input.mp4'],{cwd});
  return cwd;
}
test('real frame ranges, SRT, BT.709, AAC sync and loudness measured on the exported movie',async t=>{
  const root=await fixture(t);
  await writeFile(join(root,'part.srt'),'1\n00:00:00,300 --> 00:00:01,100\n星野 · 工作台\n\n2\n00:00:01,300 --> 00:00:02,500\n第二段\n');
  const out='剪辑/preview.mp4',r=await compose(rt,root,{path:'input.mp4',out,srt:'part.srt',segments:[{start:41,end:90},{start:0,end:41}]});
  assert.equal(r.media.frames,90);assert.ok(r.checks.sync&&r.checks.bt709&&r.checks.codec);
  assert.equal(r.cues,2);
  const q=await qaGrid(rt,root,out,'sheet.jpg');
  assert.ok(q.ok,JSON.stringify(q));assert.equal(q.frames,9);assert.ok(q.jpegBytes<=120000);
  assert.equal((await readFile(join(root,q.out))).readUint16BE(0),0xffd8);
});
test('black frozen and silent video does not pass, path and invalid ranges rejected',async t=>{
  const root=await fixture(t,true),q=await qaGrid(rt,root,'input.mp4','bad.jpg');
  assert.equal(q.ok,false);assert.ok(q.freeze.length&&q.black.length&&q.silence.length);
  const a={path:'input.mp4',out:'a.mp4'};
  await assert.rejects(compose(rt,root,{...a,segments:[{start:60,end:200}]}));
  await assert.rejects(compose(rt,root,{...a,out:'../outside.mp4'}));
  await assert.rejects(compose(rt,root,{...a,out:a.path}));
  const audio=await synth(rt,root,'rhythm.wav',4);
  const mux=await compose(rt,root,{...a,audio:audio.out,fps:24});
  assert.equal(mux.media.frames,96);assert.equal(mux.media.audio.sample_rate,'48000');
});
