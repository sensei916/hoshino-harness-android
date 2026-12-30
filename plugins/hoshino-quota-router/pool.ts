import type {Provider} from '../../node-host/src/platform.js';
export type AccountState='HEALTHY'|'NEAR_LIMIT'|'COOLDOWN'|'EXHAUSTED'|'AUTH_BROKEN';
export type Account={id:string;state:AccountState;until:number;faults:number;calls:number;switches:number};
export class AccountPool {
  private rows=new Map<string,Account>();
  constructor(readonly clock=Date.now){}
  entry(id:string) {
    let row=this.rows.get(id);
    if(!row)this.rows.set(id,row={id,state:'HEALTHY',until:0,faults:0,calls:0,switches:0});
    if(row.until && this.clock()>=row.until)Object.assign(row,{state:'HEALTHY',until:0,faults:0});
    return row;
  }
  report(id:string,status:number,headers?:Headers) {
    const row=this.entry(id);
    row.calls++;
    if(status>=200&&status<300){
      const remain=headers?.get('x-ratelimit-remaining-requests');
      Object.assign(row,{faults:0,until:0,state:remain!=null&&Number(remain)<=3?'NEAR_LIMIT':'HEALTHY'});
      return false;
    }
    ++row.faults;
    const h=headers?.get('retry-after')??'';
    let delay=h&&Number.isFinite(+h)?+h*1000:Date.parse(h)-this.clock();
    if(!Number.isFinite(delay))delay=status===402?18_000_000:status===429?60_000:10_000;
    if(status===401||status===403){row.state='AUTH_BROKEN';delay=300000;}
    else if(status===402){row.state='EXHAUSTED';}
    else if(status===429||status>=500){row.state='COOLDOWN';}
    else return false;
    row.until=this.clock()+Math.max(0,Math.min(86400000,delay));
    return status===402||status===429||status>=500;
  }
  candidates(rows:Provider[],requested:string,model:string) {
    const first=rows.find(p=>p.id===requested);
    if(!first||!first.models.includes(model))return [];
    // Do not send any data to a different origin without explicit configuration.
    const cohort=rows.filter(p=>p.type===first.type && p.models.includes(model)&&
      new URL(p.baseURL).origin===new URL(first.baseURL).origin);
    const score=(p:Provider)=>Number(p.id!==requested)+Number(this.entry(p.id).state==='NEAR_LIMIT')*2;
    return cohort.filter(p=>!this.entry(p.id).until).sort((a,b)=>score(a)-score(b));
  }
  view(){return [...this.rows.keys()].map(id=>({...this.entry(id)}));}
}
