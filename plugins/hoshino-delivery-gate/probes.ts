import {fileURLToPath} from 'node:url';
import {resolve} from 'node:path';
import {writeFile} from 'node:fs/promises';
import type {Context} from '../../node-host/src/platform.js';
import type {DeliveryService} from './index.js';
import type {DeliveryLedger} from './engine.js';
import type {} from '../hoshino-unified/studio.js';
import {matrix} from './engine.js';
import {scriptCheck} from './script.js';

export function registerProbes(ctx:Context,svc:DeliveryService,led:DeliveryLedger,turnOf:(a:any)=>number){
  const rt=ctx.studioRuntime,required={type:'string',required:true};
  rt.register(ctx,{name:'delivery_verify_script',description:'Run an authorized standalone JS, Python or shell script twice in a temporary copy. Compare stdout, stderr and file digests. Programs are real local processes, not an OS sandbox.',
    parameters:{entry:required,inputs:{type:'array',items:{type:'string'}}},run:async(a,e,root)=>{
      const t=svc.begin(e.agent,root);
      try{
        const r=await scriptCheck(rt,root,a.entry,e.signal,e.agent.id,a.inputs);
        svc.record(t,'static',true,'独立脚本已通过语法检查');
        svc.record(t,'deps',true,'程序在仅含所选输入的副本成功运行 · '+r.inputs);
        svc.record(t,'execution',true,'两次退出码均为 0 · '+r.first.stdout);
        svc.record(t,'idempotency',r.idempotent,'两次输出和文件哈希比对 · '+r.second.files);
        led.seal(t,matrix.script,await rt.file(root,a.entry),r.sha256);
        return r;
      }catch(err){svc.record(t,'execution',false,'脚本执行失败');throw err;}
    }});
  rt.register(ctx,{name:'delivery_verify_android',description:'On a development node, run Gradle tests and assembly, then compare the chosen signed APK with staged assets, unit-test XML, and declared permissions.',
    parameters:{apk:required,assets:required,reports:required,manifest:{type:'string'},flavor:{type:'string'}},
    run:async(a,e,root)=>{
      const t=svc.begin(e.agent,root),signal=e.signal;
      for(const k of matrix.android)svc.record(t,k,false,'等待本次构建证据');
      const flavor=a.flavor??'Arm64Debug';
      if(!/^[A-Z][a-zA-Z0-9]{1,63}$/.test(flavor))throw Error('变体名称无效');
      const opts={cwd:root,sid:e.agent.id,signal,timeoutMs:1800000,maxBytes:32*1024*1024};
      const wrapper=await rt.file(root,'gradlew');
      const compile=await rt.run('sh',[wrapper,'--no-daemon','--console=plain',':app:test'+flavor+'UnitTest',':app:assemble'+flavor],opts);
      const apk=await rt.file(root,a.apk),digest=await rt.hash(apk);
      const compiled=compile.stdout.includes('BUILD SUCCESSFUL');
      svc.record(t,'compile',compiled,`Gradle ${flavor} · ${Math.round(compile.elapsedMs)} ms`);
      await rt.run('zipalign',['-c','4',apk],opts);
      const signature=await rt.run('apksigner',['verify','--verbose','--print-certs',apk],opts);
      const fingerprint=signature.stdout.toString().match(/certificate SHA-256 digest: ([a-f0-9]{64})/i)?.[1];
      svc.record(t,'apk_align_sign',!!fingerprint,'zipalign / apksigner · '+fingerprint);
      const permissions=await rt.run('aapt',['dump','permissions',apk],opts);
      const report={apk,assets:await rt.file(root,a.assets,'dir'),reports:await rt.file(root,a.reports,'dir'),
        manifest:await rt.file(root,a.manifest??'app/src/main/AndroidManifest.xml'),permissions:permissions.stdout.toString()};
      const check=await rt.run('python3',[fileURLToPath(new URL('./check-android.py',import.meta.url))],{...opts,stdin:JSON.stringify(report)});
      const r=JSON.parse(check.stdout.toString());
      const stable=digest===await rt.hash(apk);
      svc.record(t,'unit_test',r.tests.pass_,JSON.stringify(r.tests));
      svc.record(t,'assets_diff_zero',stable&&r.assets.pass_,JSON.stringify(r.assets));
      svc.record(t,'manifest_perms',r.manifest.pass_,JSON.stringify(r.manifest));
      led.seal(t,matrix.android,apk,digest);
      const sums=a.apk+'.sha256';
      await writeFile(await rt.file(root,sums,'output'),digest+'  '+a.apk+'\n',{mode:0o600});
      return {...r,flavor,fingerprint,compiled,sha256:digest,stable,sums};
    }});
}
