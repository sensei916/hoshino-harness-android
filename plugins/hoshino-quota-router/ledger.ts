import {createHash} from 'node:crypto';
export const operationKey=(sid:string,callId:string,payload:unknown)=>
  createHash('sha256').update(JSON.stringify([sid,callId,payload])).digest('hex');
export class OperationLedger {
  private readonly inFlight=new Map<string,Promise<unknown>>();
  private readonly settled=new Map<string,unknown>();
  async once<T>(key:string,run:()=>Promise<T>):Promise<T>{
    if(this.settled.has(key))return this.settled.get(key) as T;
    const hit=this.inFlight.get(key);
    if(hit)return hit as Promise<T>;
    const task=Promise.resolve().then(run).then(value=>{
      this.settled.set(key,value);
      if(this.settled.size>256)this.settled.delete(this.settled.keys().next().value!);
      return value;
    }).finally(()=>this.inFlight.delete(key));
    this.inFlight.set(key,task);
    return task;
  }
}
