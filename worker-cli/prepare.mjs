import {copyFile,mkdir} from 'node:fs/promises';
const root=new URL('.',import.meta.url);
const copy=async(from,to)=>copyFile(new URL(from,root),new URL(to,root));
for(const p of ['hoshino-mesh','hoshino-studio-3d'])await mkdir(new URL('lib/'+p,root),{recursive:true});
for(const file of ['worker','transport','jobs','cas-sync','writer','project-index','mdns'])await copy('../node-host/dist/plugins/hoshino-mesh/'+file+'.js','lib/hoshino-mesh/'+file+'.js');
await copy('../plugins/hoshino-studio-3d/blender.py','lib/hoshino-studio-3d/blender.py');
await copy('../LICENSE','LICENSE');
