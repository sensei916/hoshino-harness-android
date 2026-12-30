import {readFileSync} from 'node:fs';

export interface NativeRelease {build:number;version:string;packageId:string;kernelSha256:string}
type Inputs={appVersion?:unknown;versionCode?:unknown;dshVersion?:unknown;codexVersion?:unknown;commit?:unknown}
const safe=(value:unknown,pattern:RegExp)=>typeof value==='string'&&pattern.test(value)?value:'unknown';
const version=/^\d{1,4}\.\d{1,4}\.\d{1,4}(?:-[a-z0-9.]{1,30})?$/;
const digest=/^[a-f0-9]{64}$/;
const code=(v:unknown)=>Number.isSafeInteger(v)&&Number(v)>0?Number(v):0;

// The app's mutable source checkout, past turns and user roles never supply build identifiers.
export function identify(input:Inputs,android?:NativeRelease){
  const appVersion=safe(input.appVersion,version);
  const build=code(input.versionCode);
  const dshVersion=safe(input.dshVersion,version);
  const codexVersion=safe(input.codexVersion,version);
  const commit=safe(input.commit,/^(?:[a-f0-9]{40,64}|source-export)$/);
  const branch=appVersion.match(/-m(\d+)(?:\.(\d+))?(?:\.|$)/);
  const release=branch?'M'+branch[1]+(branch[2]&&branch[2]!=='0'?'.'+branch[2]:''):'unknown';
  const native=android?{
    packageId:safe(android.packageId,/^[a-z][a-z0-9_.]{1,100}$/),
    version:safe(android.version,version),build:code(android.build),
    kernelSha256:safe(android.kernelSha256,digest)
  }:undefined;
  const consistent=!!build&&release!=='unknown'&&dshVersion!=='unknown'&&codexVersion!=='unknown';
  const source=!consistent?'incomplete':!native?'kernel-only':
    native.version===appVersion&&native.build===build&&native.packageId!=='unknown'&&native.kernelSha256!=='unknown'
    ?'matched':'mismatch';
  const label='Hoshino Harness '+release+' · '+appVersion+' · Build '+build;
  const headline=consistent?label+' · DSH '+dshVersion+' · Codex '+codexVersion:'Hoshino Harness · 版本待核实';
  const statement='[Hoshino runtime] '+headline+
    (source==='mismatch'?'。安装包与运行内核版本信息不一致，需核对。':'。')+
    '这是本轮实际加载的宿主，不是模型名。历史消息、导入摘要、旧版文档与工具名称不代表当前版本。按本轮执行器区分已内置与正在使用。';
  const info=Object.freeze({release,appVersion,build,dshVersion,codexVersion,commit,source,
    ...(native?{native:Object.freeze(native)}:{}),nodeVersion:process.versions.node});
  return Object.freeze({info,statement,label});
}
export function currentIdentity(native?:NativeRelease){
  // dist/node-host/src/runtime-identity.js resolves against the immutable packaged dist.
  const path=new URL('../../self-input.json',import.meta.url);
  try{return identify(JSON.parse(readFileSync(path,'utf8')) as Inputs,native);}
  catch{return identify({},native);}
}
