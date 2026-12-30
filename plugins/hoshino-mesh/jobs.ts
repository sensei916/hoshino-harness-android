import {spawn} from 'node:child_process';
import {access,readFile,stat} from 'node:fs/promises';
import {isAbsolute,join} from 'node:path';
import {fileURLToPath} from 'node:url';
import type {Manifest} from './cas-sync.js';
import {Cas,indexFile} from './cas-sync.js';
export const topics=['verify','blender','transcode','chromium','gradle','cargo','cmake','index'] as const;
export type Topic=typeof topics[number];
export type Operator={blender?:string;chrome?:string;origin?:string;cargoProject?:string;gradleProject?:string;
  ffmpeg?:string;encoder?:string;cmakeProject?:string;indexProject?:string};
export type Output={name:string;file:Manifest};
export type Result={task:Topic;elapsedMs:number;outputs:Output[];inputSha256?:string;engine?:string};
export function execute(file:string,args:string[],cwd:string,signal:AbortSignal,maxMs=60000,strictLimit=0){
  signal.throwIfAborted();
  const env:NodeJS.ProcessEnv={};
  for(const k of ['PATH','HOME','TMPDIR','LANG','LC_ALL','ANDROID_HOME','JAVA_HOME','GRADLE_USER_HOME','LD_LIBRARY_PATH','SYSTEMROOT'])
    if(process.env[k])env[k]=process.env[k];
  return new Promise<string>((done,fail)=>{
    const p=spawn(file,args,{cwd,env,stdio:['ignore','pipe','ignore'],detached:true,windowsHide:true});
    let bytes=0,sealed=false,head='';
    p.stdout.on('data',(b:Buffer)=>{bytes+=b.length;if(bytes<=(strictLimit||16384))head+=b.toString();else if(strictLimit)cancel();});
    const cancel=()=>{
      if(!p.pid||sealed)return;
      try{process.kill(-p.pid,'SIGKILL');}catch{p.kill('SIGKILL');}
    };
    const timer=setTimeout(cancel,maxMs);signal.addEventListener('abort',cancel,{once:true});
    p.once('error',()=>fail(Error('UNAVAILABLE')));
    p.once('close',code=>{
      sealed=true;clearTimeout(timer);signal.removeEventListener('abort',cancel);
      if(code===0&&!signal.aborted&&(!strictLimit||bytes<=strictLimit))done(head);else fail(Error('JOB_FAILED'));
    });
  });
}
const encoders=['h264_nvenc','h264_videotoolbox','h264_qsv','h264_amf','libx264','libopenh264'];
export async function capabilities(config:Operator,cwd:string,signal:AbortSignal){
  const tasks:Topic[]=['verify'],versions:Record<string,string>={};
  const probes:Promise<void>[]=[];
  function probe(id:Topic,path:string,args:string[],pattern:RegExp){
    probes.push(execute(path,args,cwd,signal,12000).then(line=>{
      const version=pattern.exec(line)?.[1];
      if(version){tasks.push(id);versions[id]=version;}
    }).catch(()=>{}));
  }
  probe('blender',config.blender??'blender',['--version'],/Blender ([45]\.[.\d]+)/i);
  if(config.encoder&&encoders.includes(config.encoder)){
    const ff=config.ffmpeg??'ffmpeg';
    probes.push(execute(ff,['-hide_banner','-v','error','-f','lavfi','-i','color=black:s=3840x2160:r=1','-frames:v','1',
      '-c:v',config.encoder,'-f','null','-'],cwd,signal,15000).then(()=>{
      tasks.push('transcode');versions.transcode=config.encoder!;
    }).catch(()=>{}));
  }
  if(config.origin&&/^http:\/\/127\.0\.0\.1:\d{1,5}\/$/.test(config.origin))probe('chromium',config.chrome??'chromium',['--version'],/Chrom(?:e|ium)[^0-9]*([\d.]+)/i);
  if(config.cargoProject&&isAbsolute(config.cargoProject))probes.push(access(join(config.cargoProject,'Cargo.toml')).then(()=>{
    tasks.push('cargo');
  }).catch(()=>{}));
  if(config.gradleProject&&isAbsolute(config.gradleProject))probes.push(access(join(config.gradleProject,'gradlew')).then(()=>{
    tasks.push('gradle');
  }).catch(()=>{}));
  if(config.cmakeProject&&isAbsolute(config.cmakeProject))probes.push(access(join(config.cmakeProject,'CMakeCache.txt')).then(()=>{
    tasks.push('cmake');
  }).catch(()=>{}));
  if(config.indexProject&&isAbsolute(config.indexProject))probes.push(execute('git',['rev-parse','--verify','HEAD'],config.indexProject,signal)
    .then(()=>{tasks.push('index');}).catch(()=>{}));
  await Promise.all(probes);
  return {tasks:tasks.sort(),versions,hardware4k:tasks.includes('transcode')&&!config.encoder?.startsWith('lib')};
}
export async function validateInput(path:string,task:Topic){
  if(task==='blender'){
    if((await stat(path)).size>128*1024*1024)throw Error('SIZE');
    const b=await readFile(path);
    if(b.toString('ascii',0,4)!=='glTF'||b.readUInt32LE(4)!==2||b.readUInt32LE(8)!==b.length||
      b.toString('ascii',16,20)!=='JSON'||b.readUInt32LE(12)>8388608)throw Error('GLB');
    const body=JSON.parse(b.toString('utf8',20,20+b.readUInt32LE(12)));
    if(!body.meshes?.length||/"uri"\s*:/.test(JSON.stringify(body)))throw Error('EMBED_ONLY');
  }else if(task==='transcode'){
    const {open}=await import('node:fs/promises'),f=await open(path,'r');
    try{const b=Buffer.alloc(12);await f.read(b);if(b.toString('ascii',4,8)!=='ftyp')throw Error('MP4');}
    finally{await f.close();}
  }
}
export async function job(task:Topic,cas:Cas,dir:string,input:Manifest|undefined,frames:number,
    o:Operator,signal:AbortSignal):Promise<Result>{
  signal.throwIfAborted();
  const start=performance.now(),outputs:Output[]=[];
  const add=async(name:string)=>{outputs.push({name,file:await indexFile(join(dir,name),cas)});};
  let engine:string|undefined;
  const run=(id:string,args:string[],where=dir)=>execute(id,args,where,signal,3600000);
  if(['verify','blender','transcode'].includes(task)){
    if(!input)throw Error('MISSING_INPUT');
    const src=join(dir,task==='blender'?'mesh.glb':task==='transcode'?'source.mp4':'input');
    await cas.materialize(input,src);
    await validateInput(src,task);
    if(task==='blender'){
      if(!Number.isInteger(frames)||frames<1||frames>180)throw Error('FRAMES');
      const script=fileURLToPath(new URL('../hoshino-studio-3d/blender.py',import.meta.url));
      await run(o.blender??'blender',['--background','--factory-startup','--disable-autoexec','-t','4','--python-exit-code','1',
        '--python',script,'--',src,dir,String(frames)]);
      for(let i=1;i<=frames;i++)await add(String(i).padStart(4,'0')+'.png');
    }else if(task==='transcode'){
      if(!o.encoder||!encoders.includes(o.encoder))throw Error('NO_ENCODER');
      engine=o.encoder;
      await run(o.ffmpeg??'ffmpeg',['-nostdin','-v','error','-protocol_whitelist','file','-f','mov','-enable_drefs','0','-i',src,
        '-map','0:v:0','-map','0:a:0?','-map_metadata','-1','-vf','scale=3840:2160:force_original_aspect_ratio=decrease:force_divisible_by=2,pad=3840:2160:(ow-iw)/2:(oh-ih)/2,format=yuv420p',
        '-c:v',engine,'-b:v','24M','-c:a','aac','-ar','48000','-movflags','+faststart','render.mp4']);
      await add('render.mp4');
    }
  }else if(task==='chromium'&&o.origin&&/^http:\/\/127\.0\.0\.1:\d{1,5}\/$/.test(o.origin)){
    await run(o.chrome??'chromium',['--headless','--disable-background-networking','--no-first-run','--disable-sync',
      '--user-data-dir='+join(dir,'profile'),'--window-size=1280,800','--screenshot='+join(dir,'browser.png'),o.origin]);
    await add('browser.png');
  }else if(task==='gradle'&&o.gradleProject)await run(join(o.gradleProject,'gradlew'),['--offline','--no-daemon','test'],o.gradleProject);
  else if(task==='cargo'&&o.cargoProject)await run('cargo',['test','--offline','--locked'],o.cargoProject);
  else if(task==='cmake'&&o.cmakeProject)await run('cmake',['--build',o.cmakeProject,'--parallel','4'],o.cmakeProject);
  else if(task==='index'&&o.indexProject){
    const {index}=await import('./project-index.js');
    engine=await index(o.indexProject,dir,signal);
    await add('index.json');
  }
  else throw Error('UNAVAILABLE');
  return {task,elapsedMs:Math.round(performance.now()-start),outputs,engine,inputSha256:input?.sha256};
}
