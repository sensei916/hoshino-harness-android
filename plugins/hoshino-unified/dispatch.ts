import {AsyncLocalStorage} from 'node:async_hooks';

// Keep the Android dispatch id out of model arguments and the persisted ledger.
type Flight = {sid:string; id?:string; signal:AbortSignal};
export const phoneDispatch = new AsyncLocalStorage<Flight>();
type Confirm = (sid:string,id:string|undefined,signal:AbortSignal)=>Promise<boolean>;

export class DispatchFence {
  private blocked?:Flight;
  constructor(private confirm?:Confirm, private graceMs=1000){}

  async ready(){
    const old=this.blocked;
    if(!old)return;
    if(this.confirm && await this.confirm(old.sid,old.id,AbortSignal.timeout(1500)).catch(()=>false)){
      if(this.blocked===old)this.blocked=undefined;
    }
    if(this.blocked)throw Error('旧手机派发尚未确认停止，请稍后重新观察');
  }

  async run<T>(sid:string,screen:boolean,signal:AbortSignal,next:()=>Promise<T>):Promise<T>{
    signal.throwIfAborted();
    const flight:Flight={sid,signal};
    let timer:NodeJS.Timeout|undefined;
    let expire!:()=>void;
    const abandoned=new Promise<never>((_,reject)=>{
      expire=()=>{timer=setTimeout(()=>{
        if(screen)this.blocked=flight;
        reject(Error('已停止，派发回执未返回，请回读核实'));
      },this.graceMs);};
    });
    signal.addEventListener('abort',expire,{once:true});
    try{
      const job=screen?phoneDispatch.run(flight,next):next();
      const settled=()=>{if(this.blocked===flight)this.blocked=undefined;};
      void job.then(settled,settled);
      return await Promise.race([job,abandoned]);
    }finally{
      clearTimeout(timer);
      signal.removeEventListener('abort',expire);
    }
  }
}
