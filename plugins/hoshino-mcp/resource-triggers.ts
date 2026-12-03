import {mkdirSync,readFileSync,renameSync,writeFileSync} from 'node:fs';
import {dirname} from 'node:path';
import type {Server} from './manager.js';

export type ResourceTrigger = {server:string;uri:string;workflow:string;revision:string;lastRun?:number};

export class ResourceTriggers {
  constructor(private readonly file: string) {}

  list(): ResourceTrigger[] {
    try { return JSON.parse(readFileSync(this.file,'utf8')) as ResourceTrigger[]; }
    catch (error) {
      if ((error as NodeJS.ErrnoException).code==='ENOENT') return [];
      throw error;
    }
  }

  set(next: ResourceTrigger | undefined, server: string, uri: string) {
    const rows = this.list().filter(row => row.server!==server || row.uri!==uri);
    if (next) {
      if (rows.length>=12 || rows.filter(row => row.server===server).length>=3) throw Error('已达到资源触发规则数量上限');
      rows.push(next);
    }
    this.save(rows);
  }

  async activate(server: Server) {
    if (server.status!=='connected') return;
    for (const row of this.list().filter(row=>row.server===server.name)) {
      if(server.resources.some(resource=>resource.uri===row.uri)) await server.watchResource(row.uri,'workflow');
    }
  }

  reserve(server: string, uri: string, now: number) {
    const rows=this.list();
    const selected=rows.find(row=>row.server===server&&row.uri===uri);
    if(!selected||now-(selected.lastRun??0)<60_000)return;
    selected.lastRun=now;
    this.save(rows);
    return selected;
  }

  private save(rows: ResourceTrigger[]) {
    mkdirSync(dirname(this.file),{recursive:true,mode:0o700});
    const temporary=this.file+'.new';
    writeFileSync(temporary,JSON.stringify(rows),{mode:0o600});
    renameSync(temporary,this.file);
  }
}
