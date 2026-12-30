import test from 'node:test';
import assert from 'node:assert/strict';
import {BrowserPool} from '../dist/plugins/hoshino-browser-cdp/pool.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {validateSceneOptions} from '../dist/plugins/hoshino-browser-cdp/craft-probe.js';
const svg=(offset,broken=false)=>'<style>body{margin:0}</style><svg viewBox="0 0 390 250" width="390" height="250">'+
  '<g id="base" transform="translate(10 0)"><path stroke="navy" stroke-width="4" fill="none" d="M20 200H340"/></g>'+
  '<circle r="40" data-part="mid" data-connect="base" cx="135" cy="'+offset+'" fill="teal"/>'+
  '<circle r="10" id="move" fill="navy" cy="82" cx="36"><animate attributeName="cx" values="36;280;36" dur="2s" repeatCount="indefinite"/></circle>'+
  (broken?'<path d="M0 NaN L3 10" /><circle r="47" cx="0" cy="70"/><text x="89" y="79">LEFT</text><text x="89" y="79">LEFT</text>':'')+
  '</svg>';
test('fixed geometry probe checks stroke contact after transform, SMIL timeline, overlap, clipping and malformed path',async t=>{
  const pool=new BrowserPool(new StudioRuntime());t.after(()=>pool.dispose());
  const req={sessionId:'scene-test',tab:'scene',width:390,height:844,picture:true};
  const first=await pool.dispatch({...req,action:'open',html:svg(158),craft:{at:0}});
  const later=await pool.dispatch({...req,action:'step',craft:{at:400}});
  assert.deepEqual(first.scene.errors,[]);assert.equal(first.scene.contacts[0].touch,true);
  assert.equal(first.scene.clock.svg,1);assert.equal(later.scene.clock.time,400);
  assert.notEqual(first.image,later.image);
  assert.ok(later.scene.boxes.find(r=>r.key==='move').box[0]>105);
  const bad=await pool.dispatch({...req,action:'open',html:svg(110,true),craft:{links:[['missing','base']]}});
  const codes=bad.scene.errors.map(x=>x.code);
  for(const c of ['clip','missing-anchor','detached','nonfinite','overlap'])assert.ok(codes.includes(c),JSON.stringify(bad.scene));
  console.log(JSON.stringify({engine:first.engine,clock:later.scene.clock,at0:first.scene.boxes,at400:later.scene.boxes,
    trueContact:first.scene.contacts[0],codes}));
});
test('no script entry or arbitrary seek time on the geometry channel',()=>{
  for(const bad of [{at:0/0},{at:-1},{at:'100'},{links:[['a','a']]},{links:[['a','()']]},{links:[['a']]}])assert.throws(()=>validateSceneOptions(bad));
});


test('Canvas contacts require neighboring raster colors, independent of declared labels',async t=>{
  const pool=new BrowserPool(new StudioRuntime());t.after(()=>pool.dispose());
  const req={sessionId:'canvas-test',tab:'canvas',width:390,height:844,picture:true,action:'open',
    craft:{at:0,links:[['bar','cap']]}};
  const html=x=>'<style>body{margin:0}</style><canvas width="300" height="160" data-palette=\'{"cap":"#fe5144","bar":"#0099ee"}\'></canvas>'+
    '<script>const c=document.querySelector("canvas").getContext("2d");c.fillStyle="#0099ee";c.fillRect(10,80,100,25);'+
    'c.fillStyle="#fe5144";c.fillRect('+x+',65,44,54)</script>';
  const good=await pool.dispatch({...req,html:html(110)}),bad=await pool.dispatch({...req,html:html(115)});
  assert.ok(good.scene.contacts[0].touch,JSON.stringify(good.scene));
  assert.equal(bad.scene.contacts[0].touch,false);assert.equal(bad.scene.contacts[0].gap,5);
  assert.ok(bad.scene.errors.some(x=>x.code==='detached'));
});
