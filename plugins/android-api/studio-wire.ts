// Per-stream async context, not a global toggle. Iteration as well as construction can be lazy.
import {AsyncLocalStorage} from 'node:async_hooks';
const encrypted=new AsyncLocalStorage<boolean>();
export const allowStudioEncrypted=()=>encrypted.getStore()!==false;
export function studioWireStream<T>(allow:boolean,run:()=>AsyncIterable<T>):AsyncIterable<T>{return(async function*(){const iter=encrypted.run(allow,()=>run()[Symbol.asyncIterator]());try{for(;;){const r=await encrypted.run(allow,()=>iter.next());if(r.done)return;yield r.value;}}finally{if(iter.return)await encrypted.run(allow,()=>iter.return!());}})();}
