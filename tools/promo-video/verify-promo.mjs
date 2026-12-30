#!/usr/bin/env node
import {resolve,dirname,basename,join} from 'node:path';
import {stat,readFile,writeFile,open} from 'node:fs/promises';
import {execFileSync} from 'node:child_process';
import {createHash} from 'node:crypto';
import {StudioRuntime} from '../../node-host/dist/plugins/hoshino-unified/studio.js';
import {qaGrid} from '../../node-host/dist/plugins/hoshino-studio-media/qa-grid.js';
const files=process.argv.slice(2).map(f=>resolve(f));
if(files.length!==2||dirname(files[0])!==dirname(files[1]))throw Error('Pass portrait and landscape masters from one directory');
const root=dirname(files[0]);
const rt=new StudioRuntime();
const required=[[1080,1920],[1920,1080]];
const sha=b=>createHash('sha256').update(b).digest('hex');
function probe(file,params){
 const packed=execFileSync('ffprobe',['-v','error',...params,'-of','json',file],{maxBuffer:16*1024*1024});
 return JSON.parse(packed);
}
async function boxes(path){
 const f=await open(path);
 try{
  const n=(await f.stat()).size;
  let at=0,box=[];
  const header=Buffer.alloc(16);
  while(at<n&&box.length<100){
   const {bytesRead}=await f.read(header,0,16,at);
   if(bytesRead<8)throw Error('Short MP4 box');
   const tag=header.toString('ascii',4,8);
   let size=header.readUInt32BE(0);
   if(size===1)size=Number(header.readBigUInt64BE(8));
   if(size===0)size=n-at;
   if(size<8||size+at>n)throw Error('MP4 box outside file');
   box.push(tag);at+=size;
  }
  return box;
 }finally{await f.close();}
}
const result=[];
for(const [i,file] of files.entries()){
 const grid=i?'promo-storyboard-16x9-9grid.jpg':'promo-storyboard-9grid.jpg';
 const summary=await qaGrid(rt,root,basename(file),grid);
 const v=summary.media.video,a=summary.media.audio;
 const meta=probe(file,['-show_format','-show_streams']);
 meta.format.filename=basename(file);
 const pts=probe(file,['-select_streams','v:0','-show_entries','packet=pts_time,flags']).packets;
 const times=pts.map(p=>Number(p.pts_time)).sort((x,y)=>x-y);
 const decode=(s)=>meta.streams.find(t=>t.codec_type===s);
 const aac=decode('audio');
 const box=await boxes(file);
 const audioData=execFileSync('ffmpeg',['-v','error','-nostdin','-i',file,'-map','0:a:0','-c:a','copy','-f','adts','pipe:1'],
    {maxBuffer:5*1024*1024});
 const checks={mediaQaFrames:summary.ok,dimension:v.width===required[i][0]&&v.height===required[i][1],
    h264:v.codec_name==='h264'&&v.profile==='High'&&v.level===42&&v.pix_fmt==='yuv420p',
    timing60:times.length===5760&&times.every((value,k)=>Math.abs(value-k/60)<.00001)&&summary.media.duration===96,
    bt709:[v.color_space,v.color_transfer,v.color_primaries].every(x=>x==='bt709'),
    faststart:box.includes('moov')&&box.includes('mdat')&&box.indexOf('moov')<box.indexOf('mdat'),
    sound:a.codec_name==='aac'&&a.sample_rate==='48000'&&aac.channels===2&&Math.abs(Number(aac.bit_rate)-192000)<10000,
    levels:Math.abs(summary.audio?.lufs+14)<=.2&&summary.audio?.truePeak<=-1,
    sync:summary.media.avDelta<=1/60,grid:summary.jpegBytes<=120000&&summary.frames===9,
    blackFree:summary.black.length===0,freezeFree:summary.freeze.length===0,silenceFree:summary.silence.length===0};
 const rec={name:basename(file),bytes:(await stat(file)).size,frames:times.length,boxes:box,audioPayloadSha256:sha(audioData),
    checks,summary,ffprobe:meta,pass:Object.values(checks).every(Boolean)};
 await writeFile(join(root,basename(file,'.mp4')+'.ffprobe.json'),JSON.stringify(rec,null,2)+'\n');
 console.log(JSON.stringify({video:rec.name,frames:rec.frames,bytes:rec.bytes,sha256:summary.sha256,checks,
   audio:summary.audio,grid:summary.jpegBytes,duration:summary.media.duration,black:summary.black,
   freeze:summary.freeze,silence:summary.silence,delta:summary.media.avDelta}));
 result.push(rec);
}
const srt=await readFile(join(root,'Hoshino-Harness-M4-Promo.srt'),'utf8');
const subs=[...srt.matchAll(/^(\d+)\r?\n([\d:,]+) --> ([\d:,]+)\r?\n(.+)/gm)];
const cues=subs.length===22&&subs.every((m,i)=>m[2]===(i===0?'00:00:00,000':subs[i-1][3])&&+m[1]===i+1)
  &&subs.at(-1)[3]==='00:01:36,000';
const audioIdentical=result[0].audioPayloadSha256===result[1].audioPayloadSha256;
const pass=result.every(x=>x.pass)&&audioIdentical&&cues;
const media={pass,audioIdentical,cues,cueCount:subs.length,srtSha256:sha(srt),masters:result};
await writeFile(join(root,'promo-verification.json'),JSON.stringify(media,null,2)+'\n');
console.log(JSON.stringify({pass,audioIdentical,cues,cueCount:subs.length}));
if(!pass)process.exitCode=1;
