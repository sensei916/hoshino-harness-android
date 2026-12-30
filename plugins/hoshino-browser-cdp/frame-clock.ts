import {setTimeout as delay} from 'node:timers/promises';
import {createRequire} from 'node:module';
import type {Size} from './axtree.js';
const require=createRequire(import.meta.url);
type Send=(method:string,params?:object)=>Promise<any>;

/** Only Chrome Headless Shell advertises BeginFrameControl. One compositor request may be pending
 * per target. Serialize both idle animation ticks and user captures, including close/resize races. */
export class FrameClock {
  private tail:Promise<void>=Promise.resolve();
  private timer?:NodeJS.Timeout;
  private generation=0;
  private stopped=false;
  constructor(private send:Send){}
  private next(picture?:'jpeg'|'png'){
    const pending=this.tail.then(async()=>{
      if(this.stopped)throw Error('标签已关闭');
      const screenshot=picture==='jpeg'?{format:'jpeg',quality:72,optimizeForSpeed:true}:
        picture==='png'?{format:'png',optimizeForSpeed:true}:undefined;
      return this.send('HeadlessExperimental.beginFrame',screenshot?{screenshot}:{});
    });
    this.tail=pending.then(()=>{},()=>{});
    return pending;
  }
  async probe(){
    const value=await this.next();
    if(typeof value?.hasDamage!=='boolean')throw Error('手动绘帧不可用');
    this.resume();
  }
  pause(){
    ++this.generation;
    clearTimeout(this.timer);this.timer=undefined;
  }
  resume(){
    this.pause();
    const current=this.generation;
    const tick=()=>{
      if(this.stopped||current!==this.generation)return;
      // Keep page-side timers, navigation and rAF alive when no command is being sent.
      this.timer=setTimeout(()=>{void this.next().then(tick,()=>{});},16).unref();
    };
    tick();
  }
  close(){this.stopped=true;this.pause();}

  /** A tap can wait for another compositor frame before the renderer ACKs it. A single fixed
   * beginFrame call is racy with rAF registration. Keep advancing while the real CDP call is pending. */
  async drive<T>(operation:Promise<T>){
    let settled=false;
    const mark=()=>{settled=true;};
    const signal=operation.then(mark,mark);
    for(let i=0;!settled;i++){
      await Promise.race([signal,delay(i?10:2)]);
      if(!settled)await this.next();
    }
    return operation;
  }

  /** The surface readback must follow the frame in which the DOM probe observed the change. */
  async capture(size:Size){
    const resize=Math.max(size.width,size.height)>1280;
    for(let i=0;i<3;i++){
      const frame=await this.next(resize?'png':'jpeg');
      if(!frame?.screenshotData)continue; // a new surface can be empty on the first frame
      if(!resize)return {data:frame.screenshotData as string};
      const jpg:Buffer=await require('sharp')(Buffer.from(frame.screenshotData,'base64'))
        .resize(1280,1280,{fit:'inside',withoutEnlargement:true}).jpeg({quality:72}).toBuffer();
      return {data:jpg.toString('base64')};
    }
    throw Error('合成后的视口仍无有效像素');
  }
}
