// A reproducible touch target for the browser shot. Runs the same CDP code as browser_verify.
import {createRequire} from 'node:module';
import {readFile,writeFile,mkdir} from 'node:fs/promises';
import {resolve,join} from 'node:path';
import {createHash} from 'node:crypto';
import {BrowserPool} from '../../node-host/dist/plugins/hoshino-browser-cdp/pool.js';
import {StudioRuntime} from '../../node-host/dist/plugins/hoshino-unified/studio.js';
import {verify} from '../../node-host/dist/plugins/hoshino-browser-cdp/verify.js';
const sharp=createRequire(new URL('../../node-host/package.json',import.meta.url))('sharp');
const dir=resolve(process.argv[2]??'dist/checks');
const scene=join(dir,'3d/blender');
const rt=new StudioRuntime();
const pool=new BrowserPool(rt);
const web=join(dir,'flight');
await mkdir(web,{recursive:true});
const picture=async file=>'data:image/webp;base64,'+(await sharp(join(scene,file)).resize(540).webp({quality:92}).toBuffer()).toString('base64');
const files=['0001.png','0197.png'];
let source=await readFile(new URL('orbit.html',import.meta.url),'utf8');
for(const name of files)source=source.replace('@@'+name+'@@',await picture(name));
await writeFile(join(web,'orbit.html'),source);
try{
 const result=await verify(pool,rt,dir,'studio-qa',{
    html:source,actions:[{kind:'tap',selector:'#angle'}],expect:'视角 02',out:'flight'});
 result.sourceSha256=createHash('sha256').update(source).digest('hex');
 await writeFile(join(web,'viewport-report.json'),JSON.stringify(result,null,2));
 console.log(JSON.stringify(result.reports.map(({width,height,touch,pass,interaction,animation,covered,overflow,issues})=>
    ({width,height,touch,pass,interaction,animation,covered,overflow,issues:issues.length}))));
 if(!result.pass)process.exitCode=1;
}finally{await pool.dispose();}
