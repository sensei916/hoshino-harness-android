// Offline, reproducible TypeScript language service owned by the host. Never load a project's executable SDK/plugins.
import {mkdir,readdir,copyFile,readFile,writeFile} from 'node:fs/promises';
import {join} from 'node:path';
export async function stageQualitySdk(root,dist){
 const src=join(root,'node-host/node_modules/typescript'), to=join(dist,'plugins/hoshino-code-intel/ts-runtime');
 const version=JSON.parse(await readFile(join(src,'package.json'),'utf8')).version;
 const locked=JSON.parse(await readFile(join(root,'node-host/package-lock.json'),'utf8')).packages['node_modules/typescript'].version;
 if(version!==locked)throw Error('TypeScript SDK disagrees with package-lock: '+version+' != '+locked);
 await mkdir(to,{recursive:true});
 await copyFile(join(src,'lib/typescript.js'),join(to,'typescript.cjs'));
 const libs=(await readdir(join(src,'lib'))).filter(n=>/^lib[.].*[.]d[.]ts$/.test(n)||n==='lib.d.ts');
 if(!libs.includes('lib.es2022.d.ts')||!libs.includes('lib.dom.d.ts'))throw Error('Incomplete SDK declaration set');
 for(const n of libs)await copyFile(join(src,'lib',n),join(to,n));
 await copyFile(join(src,'LICENSE.txt'),join(to,'LICENSE.txt'));
 await copyFile(join(src,'ThirdPartyNoticeText.txt'),join(to,'ThirdPartyNoticeText.txt'));
 await writeFile(join(to,'sdk.json'),JSON.stringify({version,libs:libs.sort()})+'\n');
}
