import {setTimeout as delay} from 'node:timers/promises';
import {Pipe} from './pipe.js';
import {FrameClock} from './frame-clock.js';
import {seekProbe,craftProbe} from './craft-probe.js';
import {domProbe,targetExpression,type Action,type Snapshot,type Request,type Size,type Issue} from './axtree.js';

export class DesktopTab {
  private target='';
  private clock?:FrameClock;
  private session='';
  private browserContextId='';
  private issues:Issue[]=[];
  private version='';
  private size?:Size;
  private origin='';
  private record=(issue:Issue)=>{if(this.issues.length<80)this.issues.push(issue);};
  constructor(private pipe:Pipe){}
  private send(method:string,params:any={}){
    return this.pipe.command(method,params,this.session);
  }
  private onEvent=(method:string,p:any)=>{
    if(method==='Runtime.exceptionThrown')this.record({category:'pageError',detail:'uncaught'});
    if(method==='Runtime.consoleAPICalled'&&['error','assert'].includes(p.type))this.record({category:'console',detail:p.type});
    if(method==='Network.responseReceived'&&p.response.status>=400)this.record({category:'network',code:p.response.status});
    if(method==='Network.loadingFailed'&&!p.canceled)this.record({category:'network',detail:'loadFailed'});
    if(method==='Fetch.requestPaused'){
      let ok=false;
      try{
        const u=new URL(p.request.url);
        ok=['data:','blob:','about:'].includes(u.protocol)||(u.origin===this.origin&&u.protocol==='http:');
      }catch{}
      const params=ok?{requestId:p.requestId}:{requestId:p.requestId,errorReason:'BlockedByClient'};
      void this.send(ok?'Fetch.continueRequest':'Fetch.failRequest',params).catch(()=>{});
    }
  };
  private async evaluate(expression:string){
    const r=await this.send('Runtime.evaluate',{expression,returnByValue:true,awaitPromise:true,timeout:3000});
    if(r.exceptionDetails)throw Error('页面操作失败，请检查元素或脚本错误');
    return r.result.value;
  }
  private async viewport(s:Size){
    if(this.size?.width===s.width&&this.size?.height===s.height)return;
    await this.send('Emulation.setDeviceMetricsOverride',{width:s.width,height:s.height,deviceScaleFactor:1,mobile:false,
      screenWidth:s.width,screenHeight:s.height});
    this.size={width:s.width,height:s.height};
  }
  async open(r:Request){
    this.version=await this.pipe.ready();
    this.origin=r.url?new URL(r.url).origin:'';
    const {browserContextId}=await this.pipe.command('Target.createBrowserContext',{disposeOnDetach:true});
    this.browserContextId=browserContextId;
    const attach=async(controlled:boolean)=>{
      const {targetId}=await this.pipe.command('Target.createTarget',{url:'about:blank',browserContextId,
        ...(controlled?{enableBeginFrameControl:true}:{})});
      this.target=targetId;
      const {sessionId}=await this.pipe.command('Target.attachToTarget',{targetId,flatten:true});
      this.session=sessionId;
      if(controlled){
        this.clock=new FrameClock((m,p)=>this.send(m,p));
        await this.clock.probe();
      }
    };
    if(this.pipe.managedFrames){
      try{await attach(true);}
      catch{
        // Never replay user input or navigation. Only an unused about:blank target can be retried.
        this.clock?.close();this.clock=undefined;
        if(this.target)await this.pipe.command('Target.closeTarget',{targetId:this.target});
        await attach(false);
      }
    }else await attach(false);
    const sessionId=this.session;
    this.pipe.events.set(sessionId,this.onEvent);
    await Promise.all(['Page.enable','Network.enable','Runtime.enable','Accessibility.enable'].map(v=>this.send(v)));
    await Promise.all([this.viewport(r),this.send('Emulation.setTouchEmulationEnabled',{enabled:true,maxTouchPoints:5}),
      this.send('Fetch.enable',{patterns:[{urlPattern:'*'}]})]);
    if(r.url){
      const finished=new Promise<void>((resolve,reject)=>{
        const timer=setTimeout(()=>reject(Error('预览载入超时')),15000);
        this.pipe.events.set(sessionId,(m,p)=>{
          this.onEvent(m,p);
          if(m==='Page.loadEventFired'){
            clearTimeout(timer);this.pipe.events.set(sessionId,this.onEvent);resolve();
          }
        });
      });
      await Promise.all([finished,this.send('Page.navigate',{url:r.url}).then(v=>{if(v.errorText)throw Error('本地页面载入失败');})]);
    }else{
      const frameId=(await this.send('Page.getFrameTree')).frameTree.frame.id;
      await this.send('Page.setDocumentContent',{frameId,html:r.html});
    }
    await this.evaluate('document.fonts.ready.then(()=>true)');
  }
  private async run(a:Action,signal?:AbortSignal){
    if(a.kind==='wait')return delay(Math.max(0,a.ms??100),undefined,{signal});
    if(a.kind==='scroll'){
      await this.evaluate(`window.scrollBy({top:${a.y??300},left:${a.x??0},behavior:"instant"})`);return;
    }
    if(a.kind==='press'){
      for(const type of ['keyDown','keyUp'])await this.send('Input.dispatchKeyEvent',{type,key:a.value,code:a.value,
        windowsVirtualKeyCode:({Enter:13,Tab:9,Escape:27,Backspace:8} as any)[a.value!]});
      return;
    }
    const pos=a.selector||a.kind==='fill'||a.kind==='focus'?await this.evaluate(targetExpression(a)):{x:a.x,y:a.y};
    if(!pos||!Number.isFinite(pos.x)||!Number.isFinite(pos.y))throw Error('目标缺失或被遮挡');
    if(a.kind==='focus')return;
    if(a.kind==='fill'){await this.send('Input.insertText',{text:a.value??''});return;}
    const touch=(type:string,point?:{x:number;y:number})=>this.send('Input.dispatchTouchEvent',{type,touchPoints:point?[point]:[]});
    if(a.kind==='tap'){
      // Commands on the same pipe are ordered. Avoid a second JS turnaround.
      await Promise.all([touch('touchStart',pos),touch('touchEnd')]);
      return;
    }
    await touch('touchStart',pos);
    try{
      if(a.kind==='swipe'){
        for(let i=1;i<=8;i++){
          await delay((a.ms??140)/8,undefined,{signal});
          await touch('touchMove',{x:pos.x+((a.x2??pos.x)-pos.x)*i/8,y:pos.y+((a.y2??0)-pos.y)*i/8});
        }
      }
    }finally{await touch('touchEnd');}
  }
  async step(r:Request):Promise<Snapshot>{
    const clock=this.clock;
    clock?.pause();
    try{return await this.renderStep(r,clock);}
    finally{clock?.resume();}
  }
  private async renderStep(r:Request,clock?:FrameClock):Promise<Snapshot>{
    const drive=<T>(p:Promise<T>)=>clock?clock.drive(p):p;
    await drive(this.viewport(r));
    for(const action of r.actions??[]){r.signal?.throwIfAborted();await drive(this.run(action,r.signal));}
    // Schedule the layout read on the post-input frame. Chromium can rasterize that
    // frame while AX is being read, without an extra application round trip.
    const position=r.craft?await drive(this.evaluate(seekProbe+'('+(r.craft.at??0)+')')):undefined;
    const probe=r.craft?'({...'+domProbe+',scene:'+craftProbe+'('+JSON.stringify(r.craft.links??[])+')})':domProbe;
    const afterInput=r.settle===false?probe:
      `new Promise((res,rej)=>requestAnimationFrame(()=>{try{res(${probe})}catch(e){rej(e)}}))`;
    const after=drive(this.evaluate(afterInput));
    const state=after.then(async dom=>({
      dom,tree:await drive(this.send('Accessibility.getFullAXTree',{depth:15}))
    }));
    const [{dom,tree},capture]=await Promise.all([
      state,
      !r.picture?null:clock?after.then(()=>clock.capture(r)):(r.craft?after:Promise.resolve()).then(()=>this.send('Page.captureScreenshot',{format:'jpeg',quality:72,optimizeForSpeed:true,fromSurface:true,captureBeyondViewport:false,
        ...(Math.max(r.width,r.height)>1280?{clip:{x:0,y:0,width:r.width,height:r.height,scale:1280/Math.max(r.width,r.height)}}:{})})),
    ]);
    if(r.craft)dom.scene.clock=position;
    const labels=new Map<string,any[]>();
    for(const el of dom.nodes)if(el.label)labels.set(el.label,[...(labels.get(el.label)??[]),el]);
    const nodes:any[]=[];
    for(const row of tree.nodes){
      const role=row.role?.value;
      if(row.ignored||!role||['none','generic','InlineTextBox','RootWebArea','LineBreak'].includes(role))continue;
      const label=String(row.name?.value??'').slice(0,200);
      if(!label&&role==='StaticText')continue;
      const el=labels.get(label)?.shift();
      const states=(row.properties??[]).filter((p:any)=>['disabled','selected','checked','pressed','expanded','focused'].includes(p.name)
        &&[true,'true'].includes(p.value?.value)).map((p:any)=>p.name);
      nodes.push({ref:'ax'+row.nodeId,role,label,box:el?.box,states});
      if(nodes.length>=300)break;
    }
    return {...dom,nodes,engine:this.version,capture:clock?'beginFrame':'automatic',issues:[...this.issues],image:capture?.data};
  }
  async close(){
    this.clock?.close();this.clock=undefined;
    if(this.session)this.pipe.events.delete(this.session);
    if(this.browserContextId)await this.pipe.command('Target.disposeBrowserContext',{browserContextId:this.browserContextId}).catch(()=>{});
    this.target='';this.session='';this.browserContextId='';
  }
}
