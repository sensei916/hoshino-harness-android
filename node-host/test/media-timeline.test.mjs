import test from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,rm,writeFile,stat} from 'node:fs/promises';
import {join} from 'node:path';
import {randomUUID} from 'node:crypto';
import {tmpdir} from 'node:os';
import {kernel} from '../fixtures/m45.mjs';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {MediaTimeline} from '../dist/plugins/hoshino-studio-media/timeline.js';
import sharp from 'sharp';
const rt=new StudioRuntime();
async function sample(cwd,audio=true,vfr=false){
  const path='clip.mp4';
  const args=['-hide_banner','-nostdin','-loglevel','error','-f','lavfi','-i',
    'testsrc2=size=320x240:rate=30:duration=4'];
  if(audio)args.push('-f','lavfi','-i','sine=duration=4:frequency=440:sample_rate=48000',
    '-af','volume=enable=between(t\\,0\\,1):volume=0','-c:a','aac');
  if(vfr)args.push('-vf','setpts=if(lt(N\\,60)\\,N\\,60+(N-60)*2)','-fps_mode','vfr');
  await rt.run('ffmpeg',[...args,'-c:v','libx264','-threads','2','-pix_fmt','yuv420p',path],{cwd});
  return path;
}
const request=(path,action,x={})=>({op:'media-timeline',action,path,job:randomUUID(),...x});
test('mobile/control → waveform with silence and peaks, exact FFmpeg frame, [17,59) export',{timeout:80000},async t=>{
  const k=await kernel(t),path=await sample(k.workspace);
  const sid=await k.create();
  const wave=await k.ctl(sid,request(path,'wave'));
  assert.equal(wave.frames,120);assert.equal(wave.fps,30);
  assert.ok(wave.peak.length>=128&&wave.rms.length===wave.peak.length);
  assert.equal(Math.max(...wave.peak.slice(0,45)),0);
  assert.ok(wave.rms.at(-5)>40&&wave.peak.at(-5)>wave.rms.at(-5));
  const sha256=wave.sha256;
  const frame=await k.ctl(sid,request(path,'frame',{sha256,frame:17}));
  assert.equal(frame.frame,17);assert.equal(frame.ptsUs,566667);
  const jpg=Buffer.from(frame.jpeg,'base64');assert.equal(jpg.readUInt16BE(0),0xffd8);
  const cut=await k.ctl(sid,request(path,'cut',{sha256,start_frame:17,end_frame:59}));
  assert.equal(cut.frames,42);assert.ok(cut.checks.codec&&cut.checks.bt709&&cut.checks.sync);
  assert.equal(await rt.hash(join(k.workspace,path)),sha256);assert.equal(await rt.hash(join(k.workspace,cut.path)),cut.sha256);
  const selected=await k.ctl(sid,request(cut.path,'wave'));
  const preview=await k.ctl(sid,request(cut.path,'frame',{sha256:selected.sha256,frame:0}));
  const pixels=async data=>sharp(data).resize(100,80).greyscale().raw().toBuffer();
  const a=await pixels(jpg),b=await pixels(Buffer.from(preview.jpeg,'base64'));
  const drift=a.reduce((s,x,i)=>s+Math.abs(x-b[i]),0)/a.length;
  assert.ok(drift<7,drift);
  console.log(JSON.stringify({bins:wave.peak.length,frames:cut.frames,sourceStart:frame.frame,exportFirstMAD:drift,tests:cut.checks}));
  assert.ok(!k.callbacks.includes('/approve'));
});
test('unprivileged sessions cannot cut, no audio is invented and revised inputs are rejected',async t=>{
  const root=await mkdtemp(join(tmpdir(),'media-time-')),timeline=new MediaTimeline(rt,root);
  t.after(async()=>{timeline.close();await rm(root,{recursive:true,force:true});});
  const path=await sample(root,false),run=(action,opts={},can=false)=>timeline.handle('a',root,request(path,action,opts),can);
  const wave=await run('wave');
  assert.equal(wave.hasAudio,false);assert.deepEqual(wave.rms,[]);
  const cut={sha256:wave.sha256,start_frame:33,end_frame:48};
  await assert.rejects(run('cut',cut),/可写/);
  await assert.rejects(run('cut',{...cut,end_frame:121},true),/区间/);
  await assert.rejects(timeline.handle('b',root,request(path,'frame',{frame:0,sha256:wave.sha256}),true),/刷新/);
  await writeFile(join(root,path),'new');
  await assert.rejects(run('cut',cut,true),/刷新/);
  await assert.rejects(timeline.handle('a',root,request('../outside.mp4','wave'),true));
  await assert.rejects(stat(join(root,'clips')));
});
test('variable frame rate uses decoded presentation timestamps and keeps the exact selection',async t=>{
  const root=await mkdtemp(join(tmpdir(),'media-vfr-')),timeline=new MediaTimeline(rt,root);
  t.after(async()=>{timeline.close();await rm(root,{recursive:true,force:true});});
  const path=await sample(root,false,true),run=(a,x={})=>timeline.handle('vfr',root,request(path,a,x),true);
  const wave=await run('wave');
  assert.equal(wave.frames,120);assert.ok(wave.indexed);
  assert.equal(wave.ptsUs[30],1000000);assert.equal(wave.ptsUs[90],4000000);
  const cut=await run('cut',{sha256:wave.sha256,start_frame:30,end_frame:90});
  console.log(JSON.stringify({vfr:wave.indexed,frames:cut.frames,fps:cut.fps,duration:cut.seconds}));
  assert.equal(cut.frames,60);assert.ok(Math.abs(cut.seconds-3)<.06);
});
