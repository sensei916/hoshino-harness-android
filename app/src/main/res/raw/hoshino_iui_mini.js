/* Hoshino Surface. The WebView runs only this fixed renderer. Authored JavaScript
 * is parsed as data by the bundled Acorn and interpreted against explicit facades.
 * Neither DOM objects nor ambient browser builtins are ever passed to that language. */
(function start() {
  'use strict';
  const config=JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(document.body.dataset.input),c=>c.charCodeAt(0))));
  document.body.removeAttribute('data-input');
  const mount=document.getElementById('view'), bridge=window.hoshinoSurfaceHost;
  const blocked=new Set(['__proto__','constructor','prototype','arguments','callee','caller','window','top','parent','super','globalThis','self','frames']);
  const record=()=>Object.create(null), fail=()=>{throw new Error('unsupported');};
  let fuel=0, active=true, userGesture=false, events=0, animationCount=0, frameTicks=0, lastHeight=0, createdNodes=0;
  const cfns=new WeakSet(), faces=new WeakSet(), orig=new WeakMap(), frames=new Set(), callbacks=new WeakMap();
  const fn=f=>{cfns.add(f);return f;}, face=()=>{const f=record();faces.add(f);return f;};
  const safeKey=k=>typeof k==='string'&&k.length<=96&&!blocked.has(k);
  const bounded=x=>{if(typeof x==='number'&&(!Number.isFinite(x)||Math.abs(x)>1e15))fail();if(typeof x==='string'&&x.length>16384)fail();return x;};
  const plainText=x=>typeof x==='string'?x:(typeof x==='number'||typeof x==='boolean'?String(x):'');
  const copyIn=(x,d=0)=>{if(d>7)fail();if(x==null||typeof x!=='object')return bounded(x);
    if(Array.isArray(x)){if(x.length>128)fail();return x.map(v=>copyIn(v,d+1));}
    const out=record();const keys=Object.keys(x);if(keys.length>40)fail();
    for(const k of keys){if(!safeKey(k))fail();out[k]=copyIn(x[k],d+1);}return out;};
  const notify=(msg)=>{const raw=JSON.stringify(msg);if(raw.length<=8192&&bridge)bridge.postMessage(raw);};
  const fault=()=>{if(!active)return;active=false;for(const r of frames)cancelAnimationFrame(r);frames.clear();notify({type:'fallback'});};
  const invokeGuard=(f,args)=>{if(!active)return;fuel=12000;try{return call(f,args);}catch(_){fault();}};
  const n=x=>{if(typeof x!=='number'||!Number.isFinite(x)||Math.abs(x)>1000000)fail();return x;};
  const cssColor=x=>typeof x==='string'&&/^(?:#[0-9a-f]{3,8}|(?:rgb|hsl)a?\([0-9., %+-]+\)|[a-zA-Z]{1,22})$/i.test(x);
  const supportedCss=new Set(('color background-color border border-color border-style border-width border-radius padding padding-top padding-bottom padding-left padding-right margin margin-top margin-bottom margin-left margin-right display gap row-gap column-gap align-items justify-content flex flex-direction flex-wrap grid-template-columns width height max-width max-height min-width min-height font-family font-size font-weight text-align line-height opacity fill stroke stroke-width stroke-linecap stroke-linejoin transform transform-origin overflow box-sizing').split(' '));
  const styleTo=(el,k,v)=>{k=String(k).replace(/[A-Z]/g,m=>'-'+m.toLowerCase());v=plainText(v);
    if(supportedCss.has(k)&&v.length<=180&&!/url\s*\(|@|[<>\\]|var\s*\(|expression\s*\(/i.test(v))el.style.setProperty(k,v);};
  const safeStyles=(el,s)=>{if(s.length>1600)return;for(const entry of s.split(';')){const sep=entry.indexOf(':');if(sep>0)styleTo(el,entry.slice(0,sep).trim(),entry.slice(sep+1).trim());}};
  const htmlTags=new Set('article section main div span p label output small b strong i em h1 h2 h3 h4 ul ol li br hr pre code details summary button input select option canvas table thead tbody tr th td figure figcaption'.split(' '));
  const svgTags=new Set('svg g path rect circle ellipse line polyline polygon text tspan defs linearGradient radialGradient stop'.split(' '));
  const svgAttr=new Set('x y x1 y1 x2 y2 cx cy rx ry r width height viewBox d points fill stroke stroke-width stroke-linecap stroke-linejoin fill-opacity stroke-opacity opacity transform offset stop-color stop-opacity gradientUnits gradientTransform id class text-anchor font-size'.split(' '));
  const attr=(el,k,v)=>{if(typeof k!=='string')return;v=plainText(v);if(v.length>3200)return;
    if(k==='style'){safeStyles(el,v);return;}
    if(k==='id'&&/^[A-Za-z][A-Za-z0-9_.-]{0,95}$/.test(v)){el.id=v;return;}
    if(k==='class'&&/^[\w -]{0,160}$/.test(v)){el.setAttribute(k,v);return;}
    if(el.namespaceURI==='http://www.w3.org/2000/svg'){
      if(!svgAttr.has(k)||/[<>\\]|(?:https?|data|javascript|file):/i.test(v))return;
      if(/url\s*\(/i.test(v)&&!/^url\(#[a-zA-Z][a-zA-Z0-9_-]{0,95}\)$/.test(v))return;
      el.setAttribute(k,v);return;
    }
    if(k==='type'&&el.tagName==='INPUT'&&!['range','number','text','checkbox','radio','button'].includes(v))return;
    if(k==='width'||k==='height'){if(el.tagName==='CANVAS'&&(/^\d{1,4}$/.test(v)))el.setAttribute(k,String(Math.min(Number(v),1200)));return;}
    if(['type','min','max','step','value','checked','open','placeholder','title','aria-label'].includes(k))el.setAttribute(k,v.slice(0,360));
  };
  const call=(f,args)=>{if(typeof f!=='function'||!cfns.has(f))fail();return bounded(f(...args));};
  const checkedObj=o=>{if(o===null||typeof o!=='object'||(Object.getPrototypeOf(o)!==null&&!Array.isArray(o)))fail();return o;};
  const arrayMethods={push:(o,...args)=>{if(o.length+args.length>128)fail();return o.push(...args);},pop:o=>o.pop(),shift:o=>o.shift(),join:(o,s=',')=>o.map(plainText).join(plainText(s)),forEach:(o,f)=>{o.slice().forEach((x,i)=>call(f,[x,i]));},map:(o,f)=>o.map((x,i)=>call(f,[x,i])),slice:(o,a,b)=>o.slice(a,b)};
  const get=(o,k)=>{k=String(k);if(!safeKey(k))fail();
    if(typeof o==='string'){if(k==='length')return o.length;if(/^\d{1,4}$/.test(k))return o[Number(k)];fail();}
    checkedObj(o);
    if(Array.isArray(o)){if(k==='length')return o.length;if(/^\d{1,3}$/.test(k)&&+k<128)return o[+k];
      if(Object.hasOwn(arrayMethods,k))return fn((...args)=>arrayMethods[k](o,...args));fail();}
    return Object.hasOwn(o,k)?o[k]:undefined;
  };
  const set=(o,k,value)=>{k=String(k);if(!safeKey(k))fail();checkedObj(o);bounded(value);
    if(Array.isArray(o)){if(!/^\d{1,3}$/.test(k)||+k>=128)fail();o[+k]=value;return value;}
    if(faces.has(o)){const target=orig.get(o);if(!target)fail();
      if(target.kind==='el'&&['textContent','innerText','value','checked','width','height','disabled'].includes(k)){
        const el=target.el;if(k==='width'||k==='height')attr(el,k,plainText(value));else if(k==='checked'||k==='disabled')el[k]=!!value;else el[k]=plainText(value).slice(0,4096);return value;
      }
      if(target.kind==='ctx'&&['strokeStyle','fillStyle','lineWidth','lineCap','lineJoin','globalAlpha','font','textAlign'].includes(k)){
        if(k==='strokeStyle'||k==='fillStyle'){if(cssColor(value))target.ctx[k]=value;}
        else if(k==='lineWidth'||k==='globalAlpha')target.ctx[k]=n(value);
        else if(typeof value==='string'&&/^[\w .,-]{1,65}$/.test(value))target.ctx[k]=value;
        return value;
      }
      if(target.kind==='style'){styleTo(target.el,k,value);return value;}fail();
    }
    if(Object.keys(o).length>=48&&!Object.hasOwn(o,k))fail();o[k]=value;return value;
  };
  const vget=(o,k)=>{const target=typeof o==='object'&&o?orig.get(o):null;
    if(target&&safeKey(String(k))){if(target.kind==='el'&&['textContent','innerText','value','checked','width','height','clientWidth','clientHeight','disabled'].includes(k)){const v=target.el[k];return ['string','number','boolean'].includes(typeof v)?bounded(v):undefined;}}
    return get(o,k);
  };
  const contexts=new WeakMap(), wraps=new WeakMap();
  function ctxFace(c){if(contexts.has(c))return contexts.get(c);const o=face();orig.set(o,{kind:'ctx',ctx:c});contexts.set(c,o);
    for(const k of 'beginPath closePath fill stroke save restore'.split(' '))o[k]=fn(()=>c[k]());
    for(const k of 'moveTo lineTo rect arc arcTo ellipse quadraticCurveTo bezierCurveTo clearRect fillRect strokeRect translate scale rotate setTransform'.split(' ')){
      o[k]=fn((...args)=>{if(args.length>9)fail();return c[k](...args.map(v=>typeof v==='boolean'?v:n(v)));});
    }
    for(const k of ['fillText','strokeText'])o[k]=fn((s,x,y)=>c[k](plainText(s).slice(0,256),n(x),n(y)));
    return o;
  }
  const allowedEvents=new Set(['click','input','change','pointerdown','pointerup','pointermove']);
  function watch(el,type,cb){if(!allowedEvents.has(type)||++events>100)fail();el.addEventListener(type,e=>{
    const local=face();local.type=type;local.target=elFace(el);local.offsetX=e.offsetX||0;local.offsetY=e.offsetY||0;
    const was=userGesture;userGesture=e.isTrusted&&['click','input','change','pointerup'].includes(type);
    try{invokeGuard(cb,[local]);}finally{userGesture=was;}
  });}
  function elFace(el){if(!el)return null;if(wraps.has(el))return wraps.get(el);const o=face();orig.set(o,{kind:'el',el});wraps.set(el,o);
    const style=face();orig.set(style,{kind:'style',el});o.style=style;
    o.addEventListener=fn((event,f)=>watch(el,event,f));
    o.getContext=fn(k=>{if(k!=='2d'||el.tagName!=='CANVAS')fail();return ctxFace(el.getContext('2d'));});
    o.setAttribute=fn((k,v)=>attr(el,k,v));o.getAttribute=fn(k=>{if(!['id','value','min','max','step'].includes(k))fail();return el.getAttribute(k);});
    o.appendChild=fn(child=>{const sub=orig.get(child);if(!sub||sub.kind!=='el'||sub.el===mount)fail();el.appendChild(sub.el);return child;});
    return o;
  }
  const apis=record(),math=face();for(const k of 'abs acos asin atan atan2 ceil cos floor hypot log max min pow round sign sin sqrt tan trunc'.split(' '))math[k]=fn((...v)=>Math[k](...v.map(n)));
  math.PI=Math.PI;math.E=Math.E;apis.Math=math;apis.Number=fn(v=>{if(typeof v!=='string'&&typeof v!=='number'&&typeof v!=='boolean')fail();return bounded(Number(v));});
  apis.String=fn(plainText);apis.parseFloat=fn(x=>bounded(parseFloat(plainText(x))));apis.parseInt=fn(x=>bounded(parseInt(plainText(x),10)));
  const docs=face();
  docs.getElementById=fn(k=>elFace(Array.from(mount.querySelectorAll('[id]')).find(e=>e.id===k)));
  docs.querySelector=fn(k=>{if(typeof k!=='string'||!/^([#.])?[a-zA-Z][\w-]{0,64}$/.test(k))fail();return elFace(mount.querySelector(k));});
  docs.createElement=fn(k=>{if(!htmlTags.has(k)||++createdNodes>360)fail();return elFace(document.createElement(k));});
  docs.createElementNS=fn((ns,k)=>{if(ns!=='http://www.w3.org/2000/svg'||!svgTags.has(k)||++createdNodes>360)fail();return elFace(document.createElementNS(ns,k));});
  docs.body=elFace(mount);apis.document=docs;
  const api=face();api.state=copyIn(config.state||{});api.emit=fn((key,v={})=>{
    if(typeof key!=='string'||key.length>48)fail();const copy=copyIn(v);
    if(key==='local_compute'){notify({type:'state',state:copy});api.state=copy;}
    else if(userGesture)notify({type:'action',key,payload:copy});
  });apis.HoshinoUI=api;
  const raf=fn(f=>{if(!active||frames.size>=3||++animationCount>200000)fail();let id=requestAnimationFrame(t=>{frames.delete(id);invokeGuard(f,[t]);});frames.add(id);return id;});
  apis.requestAnimationFrame=raf;const win=face();win.HoshinoUI=api;win.requestAnimationFrame=raf;apis.window=win;
  const byScope=(env,k)=>{for(let e=env;e;e=e.up)if(Object.hasOwn(e.v,k))return e.v;return null;};
  const global={up:null,v:apis};const scope=up=>({up,v:record()});
  const assign=(node,env,val)=>{if(node.type==='Identifier'){if(!safeKey(node.name))fail();const to=byScope(env,node.name);if(!to||to===apis)fail();return to[node.name]=bounded(val);}
    if(node.type==='MemberExpression')return set(run(node.object,env),node.computed?run(node.property,env):node.property.name,val);fail();};
  const bin=(op,a,b)=>{switch(op){
    case '+':return bounded(typeof a==='string'||typeof b==='string'?plainText(a)+plainText(b):n(a)+n(b));
    case '-':return n(a)-n(b);case '*':return n(a)*n(b);case '/':return bounded(n(a)/n(b));case '%':return bounded(n(a)%n(b));case '**':return bounded(Math.pow(n(a),n(b)));
    case '<':return n(a)<n(b);case '>':return n(a)>n(b);case '<=':return n(a)<=n(b);case '>=':return n(a)>=n(b);case '===':case '==':return a===b;case '!==':case '!=':return a!==b;default:fail();
  }};
  const returned=Symbol('return'), broken=Symbol('break');
  const lift=(node,outer)=>fn((...args)=>{const env=scope(outer);if(node.params.length>12)fail();node.params.forEach((p,i)=>{if(p.type!=='Identifier'||!safeKey(p.name))fail();env.v[p.name]=args[i];});
    try{return run(node.body,env);}catch(e){if(e&&e.tag===returned)return e.value;throw e;}
  });
  const sequence=(xs,env)=>{for(const x of xs)if(x.type==='FunctionDeclaration'){if(!safeKey(x.id.name))fail();env.v[x.id.name]=lift(x,env);}let v;for(const x of xs)v=run(x,env);return v;};
  function run(node,env){if(!node)return undefined;if(--fuel<0)fail();switch(node.type){
    case 'Program':return sequence(node.body,env);case 'BlockStatement':sequence(node.body,scope(env));return;
    case 'FunctionDeclaration':return;case 'EmptyStatement':return;
    case 'VariableDeclaration':for(const d of node.declarations){if(d.id.type!=='Identifier'||!safeKey(d.id.name))fail();env.v[d.id.name]=run(d.init,env);}return;
    case 'ExpressionStatement':return run(node.expression,env);
    case 'Literal':if(node.regex||node.bigint||!['boolean','number','string','object'].includes(typeof node.value))fail();return bounded(node.value);
    case 'Identifier':{if(node.name==='undefined')return undefined;const s=byScope(env,node.name);if(!s)fail();return s[node.name];}
    case 'ArrayExpression':if(node.elements.length>128)fail();return node.elements.map(e=>run(e,env));
    case 'ObjectExpression':{if(node.properties.length>48)fail();const o=record();for(const p of node.properties){if(p.type!=='Property'||p.kind!=='init'||p.computed||p.method)fail();const k=p.key.name??p.key.value;if(!safeKey(k))fail();o[k]=run(p.value,env);}return o;}
    case 'FunctionExpression':case 'ArrowFunctionExpression':return lift(node,env);
    case 'MemberExpression':return vget(run(node.object,env),node.computed?run(node.property,env):node.property.name);
    case 'CallExpression':return call(run(node.callee,env),node.arguments.map(x=>run(x,env)));
    case 'BinaryExpression':return bounded(bin(node.operator,run(node.left,env),run(node.right,env)));
    case 'LogicalExpression':{const a=run(node.left,env);return node.operator==='&&'?(a&&run(node.right,env)):node.operator==='||'?(a||run(node.right,env)):(a??run(node.right,env));}
    case 'ConditionalExpression':case 'IfStatement':return run(run(node.test,env)?node.consequent:node.alternate,env);
    case 'UnaryExpression':{const a=run(node.argument,env);if(node.operator==='!')return !a;if(node.operator==='-')return -n(a);if(node.operator==='+')return n(a);fail();}
    case 'AssignmentExpression':{const b=run(node.right,env);return assign(node.left,env,node.operator==='='?b:bin(node.operator.slice(0,-1),run(node.left,env),b));}
    case 'UpdateExpression':{const old=n(run(node.argument,env)),v=old+(node.operator==='++'?1:-1);assign(node.argument,env,v);return node.prefix?v:old;}
    case 'ForStatement':{const e=scope(env);run(node.init,e);while(!node.test||run(node.test,e)){if(--fuel<0)fail();try{run(node.body,e);}catch(x){if(x===broken)break;throw x;}run(node.update,e);}return;}
    case 'WhileStatement':while(run(node.test,env)){if(--fuel<0)fail();try{run(node.body,env);}catch(x){if(x===broken)break;throw x;}}return;
    case 'ReturnStatement':throw {tag:returned,value:run(node.argument,env)};
    case 'BreakStatement':throw broken;
    default:fail();
  }}
  try{
    const tree=new DOMParser().parseFromString(config.html,'text/html'),programs=[],listeners=[];
    function clone(src,parent,level){
      if(level>30||++createdNodes>360)fail();if(src.nodeType===Node.TEXT_NODE){parent.appendChild(document.createTextNode(src.textContent.slice(0,12000)));return;}
      if(src.nodeType!==Node.ELEMENT_NODE)return;
      const k=src.localName;
      if(k==='script'){if(src.hasAttribute('src'))fail();if(src.textContent.trim())programs.push(src.textContent);return;}
      if(k==='style'||k==='meta'||k==='title'||k==='link')return;
      if(!htmlTags.has(k)&&!svgTags.has(k))return;
      const e=svgTags.has(k)?document.createElementNS('http://www.w3.org/2000/svg',k):document.createElement(k);
      for(const a of Array.from(src.attributes)){if(/^on/.test(a.name)&&allowedEvents.has(a.name.slice(2)))listeners.push([e,a.name.slice(2),a.value]);else attr(e,a.name,a.value);}
      parent.appendChild(e);for(const c of src.childNodes)clone(c,e,level+1);
    }
    for(const e of tree.head.querySelectorAll('script')){if(e.hasAttribute('src'))fail();programs.push(e.textContent);}
    for(const e of tree.body.childNodes)clone(e,mount,0);
    const env=scope(global),parse=s=>window.acorn.parse(s,{ecmaVersion:2020});
    // Copy safe local style rules only; never attach authored CSS text directly.
    for(const sheet of tree.querySelectorAll('style')){
      const txt=sheet.textContent;if(txt.length>6000)fail();
      for(const entry of txt.matchAll(/([^{}]{1,150})\{([^{}]{0,1200})\}/g)){
        for(const sel of entry[1].trim().split(/\s*,\s*/)){if(!/^[#.\w -]{1,55}$/.test(sel))continue;
          try{for(const target of Array.from(mount.querySelectorAll(sel)).slice(0,360))safeStyles(target,entry[2]);}catch(_){}}
      }
    }
    for(const code of programs){fuel=18000;run(parse(code),env);}
    for(const [el,event,code]of listeners){const ast=parse(code);watch(el,event,fn(e=>{const locals=scope(env);locals.v.event=e;return run(ast,locals);}));}
    const resize=()=>{const height=Math.min(Math.max(mount.offsetHeight+16,108),600);if(height!==lastHeight){lastHeight=height;notify({type:'height',height});}};
    new ResizeObserver(resize).observe(mount);resize();
  }catch(_){fault();}
})();
