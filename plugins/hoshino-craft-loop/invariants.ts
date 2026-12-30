import {createRequire} from 'node:module';
import type {Metrics,Delta,Issue,Recipe,View} from './types.js';
import type {Snapshot} from '../hoshino-browser-cdp/axtree.js';
const sharp=createRequire(import.meta.url)('sharp');
const round=(v:number,n=4)=>Number(v.toFixed(n));
export type Raster={rgb:Buffer;width:number;height:number;metrics:Metrics};

/** Quantized border mode estimates backdrop. Report measured occupancy and brightness separately. */
export async function inspectRaster(bytes:Buffer):Promise<Raster>{
  const {data:buf,info:{width,height}}=await sharp(bytes,{limitInputPixels:33_554_432,failOn:'error'})
    .resize(1280,1280,{fit:'inside',withoutEnlargement:true}).flatten({background:'#fff'}).toColourspace('srgb').removeAlpha()
    .raw().toBuffer({resolveWithObject:true}) as {data:Buffer;info:{width:number;height:number}};
  const n=width*height;if(!n||buf.length!==n*3)throw Error('无法检查 RGB 画面');
  const border=new Map<number,number[]>();
  for(let y=0;y<height;y++)for(let x=0;x<width;x++){
    if(y>=3&&y<height-3&&x>=3&&x<width-3){x=width-4;continue;}
    const i=(y*width+x)*3,r=buf[i],g=buf[i+1],b=buf[i+2],key=(r>>4)*256+(g>>4)*16+(b>>4);
    const a=border.get(key)??[0,0,0,0];a[0]++;a[1]+=r;a[2]+=g;a[3]+=b;border.set(key,a);
  }
  const [k,r,g,b]=[...border.values()].sort((a,b)=>b[0]-a[0])[0],levels=new Uint32Array(256);
  let paint=0,sum=0,detail=0;
  for(let i=0;i<buf.length;i+=3){
    const l=(54*buf[i]+183*buf[i+1]+19*buf[i+2])>>8;levels[l]++;sum+=l;
    if(Math.max(Math.abs(buf[i]-r/k),Math.abs(buf[i+1]-g/k),Math.abs(buf[i+2]-b/k))>26)paint++;
    if(i% (width*3)>0&&Math.abs(buf[i+1]-buf[i-2])+Math.abs(buf[i]-buf[i-3])+Math.abs(buf[i+2]-buf[i-1])>75)detail++;
  }
  const q=(p:number)=>{let count=0;for(let i=0;i<256;i++){count+=levels[i];if(count>=p*n)return i;}return 255;};
  const linear=(v:number)=>v<=10?v/3294.6:((v/255+.055)/1.055)**2.4;
  return {rgb:buf,width,height,metrics:{fill:round(paint/n,6),contrast:round((linear(q(.995))+.05)/(linear(q(.005))+.05),2),
    mean:round(sum/n,2),detail:round(detail/n,6)}};
}
export function compareRaster(a:Raster,b:Raster):Delta{
  if(a.width!==b.width||a.height!==b.height)throw Error('画面尺寸发生变化');
  let count=0,bright=0,dark=0;
  for(let i=0;i<a.rgb.length;i+=3){
    const r=a.rgb[i]-b.rgb[i],g=a.rgb[i+1]-b.rgb[i+1],bl=a.rgb[i+2]-b.rgb[i+2];
    if(Math.max(Math.abs(r),Math.abs(g),Math.abs(bl))>24)count++;
    const d=.2126*r+.7152*g+.0722*bl;
    if(d>78)bright++;else if(d< -78)dark++;
  }
  const n=a.width*a.height,shift=Math.abs(a.metrics.mean-b.metrics.mean);
  return {pixels:count,ratio:round(count/n,6),lumaShift:round(shift,2),flash:Math.max(bright,dark)>.42*n&&shift>55};
}
export function imageChecks(m:Metrics,vector=false):Issue[]{
  const issues:Issue[]=[];
  if(m.fill<(vector?.014:.002)||m.detail<.00008)issues.push({code:'insufficient-fill',severity:'P0',detail:m.fill});
  if(m.contrast<1.45)issues.push({code:'weak-figure-ground',severity:'P1',detail:m.contrast});
  return issues;
}
export function inspectFrame(s:Snapshot,m:Raster,target:Recipe,v:View,at:number,delta?:Delta):Issue[]{
  const issues=imageChecks(m.metrics,target.kind==='vector'),scene=s.scene;
  const error=(code:string,detail?:number|string)=>issues.push({code,severity:'P0',detail});
  if(!scene||!scene.clock||scene.clock.time!==at)error('missing-probe');
  if(m.width!==v.width||m.height!==v.height||s.viewport.width!==v.width||s.viewport.height!==v.height)error('viewport');
  if(s.overflow>0)error('overflow',s.overflow);
  if(s.covered.length)error('occluded-control',s.covered.length);
  if(s.issues.length)for(const x of new Set(s.issues.map(y=>y.category)))error(x);
  if(scene){
    for(const e of scene.errors)issues.push({...e,severity:e.code==='contrast'?'P1':'P0'});
    if(target.kind==='vector'&&!scene.shapes&&!scene.canvas)error('no-geometry');
    if((target.linked||target.links?.length)&&!scene.contacts.length)error('missing-contact-map');
    if(target.links?.some(([a,b])=>!scene.contacts.some(c=>c.touch&&(c.a===a&&c.b===b||c.a===b&&c.b===a))))
      error('unverified-contact');
  }
  if(delta?.flash)error('flash',delta.lumaShift);
  if(delta&&delta.pixels<Math.max(8,m.width*m.height*.00001))error('no-animation',delta.pixels);
  return issues.map(i=>({...i,view:v.width,at}));
}
export function score(issues:Issue[],views?:View[]){
  const penalty=issues.reduce((sum,i)=>sum+(i.severity==='P0'?20:8),0);
  if(!views?.length)return Math.max(0,100-penalty);
  const frames=views.flatMap(v=>v.frames);
  if(!frames.length)return 0;
  const quality=frames.reduce((sum,f)=>sum+Math.min(1,f.metrics.contrast/5)*5+
    Math.min(1,f.metrics.fill/.12)*7+Math.min(1,f.metrics.detail/.012)*4,0)/frames.length;
  return round(Math.max(0,84+quality-penalty),2);
}
