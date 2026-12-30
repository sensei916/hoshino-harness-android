import {existsSync} from 'node:fs';
import {stageQualitySdk} from './stage-quality-sdk.mjs';
import {copyFile,readFile,writeFile,mkdir,mkdtemp,rm} from 'node:fs/promises';
import {createServer} from 'node:http';
import {spawn,execFileSync} from 'node:child_process';
import {once} from 'node:events';
import {tmpdir} from 'node:os';
import {resolve,join} from 'node:path';
import {fileURLToPath} from 'node:url';
const root=fileURLToPath(new URL('../',import.meta.url));
const kotlin=join(root,'app/src/main/java/app/hoshino/harness');
const read=path=>readFile(path,'utf8');
const routes=[...(await read(join(kotlin,'ui/nav/Routes.kt'))).matchAll(/const val (\w+) = "([^"]+)"/g)].map(m=>({id:m[1],route:m[2]}));
const events=[...(await read(join(kotlin,'core/HarnessClient.kt'))).matchAll(/data class (\w+)\(/g)].map(m=>m[1]);
const tokens=[...(await read(join(kotlin,'ui/theme/Theme.kt'))).split('val LightHoshinoColors')[0].matchAll(/val (\w+): Color/g)].map(m=>m[1]);
const gradle=await read(join(root,'app/build.gradle.kts'));const pkg=JSON.parse(await read(join(root,'node-host/package.json')));
// An exported source package can be built outside Git or nested under a different repository.
const revision=existsSync(join(root,'.git'))
  ? execFileSync('git', ['rev-parse', 'HEAD'], {cwd:root, encoding:'utf8'}).trim()
  : 'source-export';
const build = Number(gradle.match(/versionCode = (\d+)/)?.[1]);
const codex = (await read(join(root,'rootfs/workstation.py'))).match(/'codexVersion':'([^']+)'/)?.[1];
if(!build || !codex)throw Error('Missing Android build number or bundled Codex version');
const input={versionCode:build,codexVersion:codex,appVersion:gradle.match(/versionName = "([^"]+)"/)[1],dshVersion:pkg.dependencies['@deepseek-ai/dsh'],dshCommit:'npm @deepseek-ai/dsh@0.4.0-rc.1 (see package-lock.json)',commit:revision,repository:'https://github.com/sensei916/hoshino-harness-android',routes,tokens,events};
const dist=process.env.HOSHINO_BUILD_DIST ? resolve(process.env.HOSHINO_BUILD_DIST) : join(root,'node-host/dist');await mkdir(dist,{recursive:true});await writeFile(join(dist,'self-input.json'),JSON.stringify(input,null,2)+'\n');
await mkdir(join(dist,'plugins/hh-bridge'),{recursive:true});await writeFile(join(dist,'plugins/hh-bridge/index.d.ts'),await read(join(root,'plugins/hh-bridge/index.d.ts')));
await stageQualitySdk(root,dist);
const graphRenderer='plugins/hoshino-craft-loop/assets/mermaid-13.0.0.js.gz';
await mkdir(resolve(dist,graphRenderer,'..'),{recursive:true});
await copyFile(join(root,graphRenderer),join(dist,graphRenderer));
await copyFile(join(root,'plugins/hoshino-studio-3d/blender.py'),join(dist,'plugins/hoshino-studio-3d/blender.py'));
await copyFile(join(root,'plugins/hoshino-studio-3d/mesh.py'),join(dist,'plugins/hoshino-studio-3d/mesh.py'));
await copyFile(join(root,'plugins/hoshino-studio-media/subtitle.py'),join(dist,'plugins/hoshino-studio-media/subtitle.py'));
await copyFile(join(root,'plugins/hoshino-delivery-gate/check-android.py'),join(dist,'plugins/hoshino-delivery-gate/check-android.py'));
await copyFile(join(root,'plugins/hoshino-code-intel/tree-sitter-glsl.wasm'), join(dist,'plugins/hoshino-code-intel/tree-sitter-glsl.wasm'));
await writeFile(join(dist,'codex-native-mcp.js'),"import './node-host/src/codex-native-mcp.js';\n");
const mcpVendor = 'plugins/hoshino-mcp/vendor';
await mkdir(join(dist, mcpVendor), { recursive: true });
await copyFile(join(root, mcpVendor, 'mcp-sdk.js'), join(dist, mcpVendor, 'mcp-sdk.js'));
const temp=await mkdtemp(join(tmpdir(),'hoshino-self-'));
const server=createServer(async(req,res)=>{for await(const chunk of req){};res.writeHead(200,{'Content-Type':'application/json'}).end(req.url==='/providers'?'[]':'{}');});
server.listen(0,'127.0.0.1');await once(server,'listening');
const child=spawn(process.execPath,[join(dist,'node-host/src/main.js'),'--self-document-only'],{cwd:join(root,'node-host'),stdio:['pipe','ignore','pipe']});let log='';child.stderr.on('data',b=>log+=b);
const timeout=setTimeout(()=>child.kill(),90000).unref();
child.stdin.end(JSON.stringify({callbackPort:server.address().port,callbackToken:'build-only-no-credentials',workspace:join(temp,'workspace'),home:join(temp,'home'),selfHome:join(dist,'generated-self-root'),safeMode:true})+'\n');
try {const [code]=await once(child,'exit');if(code!==0)throw new Error('Self manual generation failed: '+log.slice(0,18000));
  const manifest=JSON.parse(await read(join(dist,'generated-self-root/self/manifest.json')));if(!manifest.tools.length || !manifest.plugins.length)throw new Error('Empty manual registry');
  // m2.9: an optional built-in plugin whose apply() throws only prints "did not activate"; fail the build instead (android-phone shipped without any phone_* tool in m2.8/m2.8.1).
  const toolNames=new Set(manifest.tools.map(t=>t.name??t));const missing=['phone_launch_app','phone_status','phone_do_steps','phone_view','system_shell','get_device_info','self_doctor','m3_workflows','audio_master_status','audio_master_apply_eq','audio_master_set_volume_curve','audio_master_set_dynamics','audio_master_switch_profile','audio_master_rollback','delivery_gate_status','delivery_verify_project','apply_structured_patch','project_symbol_index','lsp_diagnostics','repo_map_snapshot','model3d_build','media_cut_compose','browser_verify','service_teardown','macro_replay','artifact_log_read','tool_result_read',
    'mission_plan','mission_start','mission_brief','mission_control','hive_status','hive_split','hive_think','hive_handset','hive_dispatch',
    'netlab_mock','netlab_listen','netlab_status','netlab_report','netlab_replay','netlab_close','db_schema','db_explain','db_migration',
    'hybrid_locate','app_atlas_query','macro_studio','macro_trigger','ast_edit','local_memory_save','local_memory_search','local_memory_forget','craft_plan','craft_audit','craft_status','craft_refine','craft_tournament'].filter(n=>!toolNames.has(n));if(missing.length)throw new Error('Built-in tools missing from the boot registry (a plugin did not activate): '+missing.join(', ')+'\n'+log.slice(0,18000));
  {
    // Generate identical manuals in the development output and the shipped runtime.
    // Never embed ephemeral workspace names or process metadata in the reference docs.
    const selfRoot=join(dist,'generated-self-root');
    const labels=[[join(temp,'workspace'),'/root/workspace'],[join(temp,'home'),'/home/hoshino'],[selfRoot,'/root/.hoshino']];
    for (const name of ['PLUGINS.md','manifest.json']) {
      const path=join(selfRoot,'self',name);
      let text=await read(path);
      for (const [from,to] of labels) text=text.replaceAll(JSON.stringify(from).slice(1,-1),to);
      await writeFile(path,text);
    }
    await rm(join(selfRoot,'runtime-process.json'),{force:true});
  }
  console.log(`Generated manuals: ${manifest.plugins.length} actual boot plugins, ${manifest.tools.length} tools, ${routes.length} routes.`);
} finally {clearTimeout(timeout);server.closeAllConnections();await new Promise(r=>server.close(r));await rm(temp,{recursive:true,force:true});}
