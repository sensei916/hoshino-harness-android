export type SceneOptions={at?:number;links?:string[][]};
export type Bounds=[number,number,number,number];
export type Scene={
  shapes:number;boxes:{key:string;box:Bounds}[];labels:number;vector:number;canvas:number;
  contacts:{a:string;b:string;gap:number|null;touch:boolean}[];
  errors:{code:string;part:string;box?:Bounds;detail?:number}[];
  elapsed:number;clock:{css:number;svg:number;time:number};heading:number[];
};
export function validateSceneOptions(c:SceneOptions){
  if(!Number.isInteger(c.at??0)||(c.at??0)<0||(c.at??0)>10000)throw Error('无效的渲染时间');
  if(c.links!==undefined&&(!Array.isArray(c.links)||c.links.length>56||!c.links.every(p=>
    Array.isArray(p)&&p.length===2&&p[0]!==p[1]&&p.every(s=>typeof s==='string'&&/^[\p{L}\p{N}_.:-]{1,64}$/u.test(s)))))
    throw Error('接点需要成对的部件名，每组最多 56 对');
}
// Only fixed DOM probes cross the bridge. No page content is evaluated as a command.
export const seekProbe=String.raw`((time)=>{
  let css=0,svg=0;
  for(const a of document.getAnimations().slice(0,300)){
    if(a.playState==='idle')continue;
    try{a.pause();a.currentTime=time;css++}catch{}
  }
  for(const el of document.querySelectorAll('svg')){
    if(el.querySelector('animate,animateMotion,animateTransform,set')){
      try{el.pauseAnimations();el.setCurrentTime(time/1000);svg++}catch{}
    }
  }
  return {time,css,svg}
})`;
export const craftProbe=String.raw`((links)=>{
  const boxes=[],errors=[],groups=new Map(),pairs=new Map(),contacts=[],labels=[],heading=[];
  const w=innerWidth,h=innerHeight,round=v=>Math.round(v*10)/10;
  const rect=b=>[b.left,b.top,b.right,b.bottom].map(round),pad=(r,d)=>[r[0]-d,r[1]-d,r[2]+d,r[3]+d];
  const join=(a,b)=>a?[Math.min(a[0],b[0]),Math.min(a[1],b[1]),Math.max(a[2],b[2]),Math.max(a[3],b[3])]:b;
  const dist=(a,b)=>Math.hypot(Math.max(0,a[0]-b[2],b[0]-a[2]),Math.max(0,a[1]-b[3],b[1]-a[3]));
  const err=(code,part,box,detail)=>{if(errors.length<64)errors.push({code,part,box,detail})};
  const key=el=>(el.getAttribute('data-part')||el.id||'').slice(0,64);
  const visible=el=>{
    for(let n=el;n&&n.nodeType===1;n=n.parentElement){
      const s=getComputedStyle(n);
      if(s.display==='none'||s.visibility==='hidden'||Number(s.opacity)<0.015)return false;
    }
    return true;
  };
  const link=(a,b)=>{
    if(!a||!b||a===b){err('bad-link',a||b||'?');return}
    if(pairs.size>55&&!pairs.has([a,b].sort().join('\n'))){err('link-budget','scene');return}
    pairs.set([a,b].sort().join('\n'),[a,b]);
  };
  for(const p of links)link(p[0],p[1]);
  for(const e of document.querySelectorAll('[data-connect]')){
    if(!visible(e))continue;
    for(const b of e.getAttribute('data-connect').trim().split(/[,\s]+/).slice(0,57))link(key(e),b.slice(0,64));
  }
  let vector=0,canvas=0,shapes=0,budget=64000;
  const keep=(id,g)=>{
    const row=groups.get(id)||{bounds:null,items:[]};
    row.bounds=join(row.bounds,g.box);row.items.push(g);groups.set(id,row);
  };
  const geom='path,circle,ellipse,rect,polygon,polyline,line,use,image';
  for(const svg of document.querySelectorAll('svg')){
    if(svg.closest('defs,clipPath,mask,symbol,pattern')||!visible(svg))continue;
    const vp=rect(svg.getBoundingClientRect());if(vp[2]<=vp[0]||vp[3]<=vp[1])continue;
    vector++;
    for(const e of svg.querySelectorAll(geom)){
      if(e.ownerSVGElement!==svg||e.closest('defs,marker,clipPath,mask,symbol,pattern')||!visible(e))continue;
      const id=key(e)||key(e.closest('[data-part],g[id]')||svg)||e.tagName+(shapes+1);
      if(++shapes>800){err('shape-budget',id);break}
      if([...e.attributes].some(a=>/^(d|points|x|y|x1|y1|x2|y2|rx|ry|r|cx|cy|width|height|transform|stroke-width)\b/.test(a.name)&&/(NaN|Infinity|undefined)/i.test(a.value))){
        err('nonfinite',id);continue;
      }
      try{
        const bb=e.getBBox(),m=e.getScreenCTM(),s=getComputedStyle(e);
        if(!m||![bb.x,bb.y,bb.width,bb.height,m.a,m.b,m.c,m.d,m.e,m.f].every(Number.isFinite))throw Error();
        const fill=s.fill!=='none'&&Number(s.fillOpacity)>0&&e.localName!=='line',stroke=s.stroke!=='none'&&Number(s.strokeOpacity)>0;
        if(!fill&&!stroke)continue;
        const scale=Math.max(Math.hypot(m.a,m.b),Math.hypot(m.c,m.d));
        const half=stroke?parseFloat(s.strokeWidth)*(s.vectorEffect==='non-scaling-stroke'?1:scale)*.5:0;
        if(!Number.isFinite(half))throw Error();
        const box=pad(rect(e.getBoundingClientRect()),half).map(round);
        if(!bb.width&&!bb.height&&e.localName==='path'){err('empty-path',id,box);continue}
        if(box[0]<vp[0]-1.05||box[1]<vp[1]-1.05||box[2]>vp[2]+1.05||box[3]>vp[3]+1.05)err('clip',id,box);
        const g={box,e,m,fill,stroke,half,scale};
        for(let n=e;n&&n!==svg;n=n.parentElement){if(key(n))keep(key(n),g)}
      }catch{err('geometry',id)}
    }
  }
  for(const e of document.querySelectorAll('canvas')){
    if(!visible(e))continue;
    const r=rect(e.getBoundingClientRect());canvas++;
    if(canvas>16||!e.width||!e.height||e.width*e.height>4194304){err('canvas-budget',key(e),r);break}
    try{
      const small=document.createElement('canvas');small.width=128;small.height=128;
      const c=small.getContext('2d');c.drawImage(e,0,0,128,128);
      const pix=c.getImageData(0,0,128,128).data;
      let n=0;
      for(let i=0;i<pix.length;i+=4)if(pix[i+3]>16&&(Math.abs(pix[i]-pix[0])+Math.abs(pix[i+1]-pix[1])+Math.abs(pix[i+2]-pix[2])+Math.abs(pix[i+3]-pix[3])>30))n++;
      if(n<8)err('empty-canvas',key(e),r);
      const palette=e.getAttribute('data-palette');
      if(palette){
        if(palette.length>4096)throw Error();
        const keys=Object.entries(JSON.parse(palette));
        if(!keys.length||keys.length>48)throw Error();
        const ids=new Map(),stats=keys.map(([id,v],i)=>{
          if(!id||id.length>64||typeof v!=='string'||v.length!==7||!/^#[\da-f]{6}/i.test(v))throw Error();
          const rgb=Number.parseInt(v.slice(1),16);
          if(ids.has(rgb))throw Error();
          ids.set(rgb,i);return {id,box:null,neighbours:new Set(),n:0};
        });
        const dw=Math.min(e.width,1200),dh=Math.min(e.height,1200);
        const canvas=document.createElement('canvas');canvas.width=dw;canvas.height=dh;
        const ctx=canvas.getContext('2d');ctx.drawImage(e,0,0,dw,dh);
        const pixels=ctx.getImageData(0,0,dw,dh).data,mask=new Uint8Array(dw*dh);
        const dx=(r[2]-r[0])/dw,dy=(r[3]-r[1])/dh;
        for(let k=0;k<mask.length;k++){
          const i=4*k;
          if(pixels[i+3]<160)continue;
          const v=ids.get((pixels[i]<<16)+(pixels[i+1]<<8)+pixels[i+2]);
          if(v===undefined)continue;
          mask[k]=v+1;
          const x=k%dw,y=Math.floor(k/dw),a=stats[v];a.n++;
          a.box=join(a.box,[r[0]+dx*x,r[1]+dy*y,r[0]+dx*(x+1),r[1]+dy*(y+1)]);
          for(const j of [x>0?k-1:-1,k-dw,x>0?k-dw-1:-1,x+1<dw?k-dw+1:-1]){
            if(j<0||!mask[j]||mask[j]===v+1)continue;
            const b=stats[mask[j]-1];a.neighbours.add(b.id);b.neighbours.add(a.id);
          }
        }
        for(const item of stats){
          if(item.n<4)err('missing-pixels',item.id,r,item.n);
          else keep(item.id,{box:item.box.map(round),e,bitmap:item});
        }
      }
      if(key(e))boxes.push({key:key(e),box:r});
    }catch{err('unreadable-canvas',key(e),r)}
  }
  for(const [id,row] of groups)if(boxes.length<180)boxes.push({key:id,box:row.bounds});
  const samples=g=>{
    if(g.points)return g.points;
    const len=g.e.getTotalLength(),steps=Math.min(320,Math.max(24,Math.ceil(len*g.scale/2)));
    g.points=Array.from({length:steps+1},(_,i)=>g.e.getPointAtLength(i*len/steps).matrixTransform(g.m));
    return g.points;
  };
  const hit=(a,b)=>{
    if(a.bitmap||b.bitmap)return !!(a.e===b.e&&a.bitmap&&b.bitmap&&a.bitmap.neighbours.has(b.bitmap.id));
    if(!a.e.getTotalLength||!b.e.isPointInFill)return false;
    const inv=b.m.inverse(),d=Math.min(14,a.half+1.5);
    for(const p of samples(a)){
      if(p.x<b.box[0]-d||p.x>b.box[2]+d||p.y<b.box[1]-d||p.y>b.box[3]+d)continue;
      for(const [x,y] of [[0,0],[d,0],[-d,0],[0,d],[0,-d],[d*.707,d*.707],[d*.707,-d*.707],[-d*.707,d*.707],[-d*.707,-d*.707]]){
        if(--budget<0)return false;
        const local=new DOMPoint(p.x+x,p.y+y).matrixTransform(inv);
        if((b.fill&&b.e.isPointInFill(local))||(b.stroke&&b.e.isPointInStroke(local)))return true;
      }
    }
    return false;
  };
  for(const [a,b] of pairs.values()){
    const x=groups.get(a),y=groups.get(b);let touch=false,gap=null;
    if(x&&y){
      gap=round(dist(x.bounds,y.bounds));
      try{
        if(gap<=1.55)outer:for(const u of x.items)for(const v of y.items){
          if(u===v||dist(u.box,v.box)>1.55)continue;
          if(hit(u,v)||hit(v,u)){touch=true;break outer}
          if(budget<=0)break outer;
        }
      }catch{err('contact-failed',a+' / '+b)}
    }
    if(!touch)err(x&&y?'detached':'missing-anchor',a+' / '+b,x?.bounds||y?.bounds,gap);
    contacts.push({a,b,touch,gap});
  }
  if(budget<0)err('contact-budget','scene');
  const color=s=>s&&s.startsWith('rgb')?s.match(/[\d.]+/g).map(Number):null;
  const lum=c=>c.slice(0,3).reduce((sum,v,i)=>{
    const t=v/255;return sum+[.2126,.7152,.0722][i]*(t<=.04045?t/12.92:Math.pow((t+.055)/1.055,2.4));
  },0);
  const walk=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);
  let node,seen=0;
  while(node=walk.nextNode()){
    const el=node.parentElement;
    if(!el||!node.textContent.trim()||el.closest('script,style,template,title,defs,desc,option')||!visible(el))continue;
    if(++seen>2400){err('text-budget','document');break}
    const s=getComputedStyle(el),id=key(el)||el.tagName+'-'+seen;
    const range=new Range();range.selectNodeContents(node);
    const tag=el.tagName.toLowerCase();
    if(/^h[1-6]\b/.test(tag)&&heading.length<80)heading.push(Number(tag[1]));
    for(const r of range.getClientRects()){
      if(!r.width||!r.height||r.bottom<=0||r.top>=h)continue;
      const b=rect(r);
      if(labels.length>=400){err('label-budget','viewport');break}
      if(b[0]<-1.1||b[2]>w+1.1)err('text-clip',id,b);
      let bg=null;
      for(let n=el;n;n=n.parentElement){
        const cs=getComputedStyle(n),f=rect(n.getBoundingClientRect());
        if(!bg&&cs.backgroundImage!=='none')bg=[];
        if(!bg){const c=color(cs.backgroundColor);if(c&&(c[3]??1)>.96)bg=c}
        if((['hidden','clip'].includes(cs.overflowX)&&(b[0]<f[0]-1.5||b[2]>f[2]+1.5))||
           (['hidden','clip'].includes(cs.overflowY)&&(b[1]<f[1]-1.5||b[3]>f[3]+1.5))){
          err('truncated',id,b);break;
        }
      }
      const fg=color(el.ownerSVGElement?s.fill:s.color);
      if(!bg&&!el.ownerSVGElement)bg=[255,255,255];
      if(fg&&bg?.length){
        const lo=lum(fg)+.05,hi=lum(bg)+.05,ratio=Math.max(lo,hi)/Math.min(lo,hi);
        if(ratio<3)err('contrast',id,b,round(ratio));
      }
      for(const p of labels){
        if(p.node===node)continue;
        const dx=Math.min(b[2],p.b[2])-Math.max(b[0],p.b[0]),dy=Math.min(b[3],p.b[3])-Math.max(b[1],p.b[1]);
        if(dx>2&&dy>.38*Math.min(r.height,p.b[3]-p.b[1])){err('overlap',p.id+' / '+id,b);break}
      }
      labels.push({id,b,node});
    }
  }
  return {shapes,boxes,labels:labels.length,heading,vector,canvas,contacts,errors,elapsed:round(performance.now())}
})`;
