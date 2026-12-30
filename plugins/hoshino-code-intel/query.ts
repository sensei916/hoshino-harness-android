import {DatabaseSync} from 'node:sqlite';
import type {parseFile} from './indexer.js';
export type Operation='definition'|'search'|'callers'|'callees'|'file'|'stats';
export type GraphRequest={operation:Operation;query?:string;limit?:number;refresh?:boolean};
type FileMeta={fingerprint:string;bytes:number};
export class SymbolDb{
  private db:DatabaseSync;
  constructor(path:string){
    this.db=new DatabaseSync(path);
    this.db.exec(`PRAGMA foreign_keys=ON; PRAGMA journal_mode=WAL; PRAGMA busy_timeout=4500;
      CREATE TABLE IF NOT EXISTS files(path TEXT PRIMARY KEY, fingerprint TEXT, lang TEXT, bytes INTEGER, partial INTEGER);
      CREATE TABLE IF NOT EXISTS symbols(path TEXT REFERENCES files(path) ON DELETE CASCADE,name TEXT,kind TEXT,line INTEGER,end INTEGER,scope TEXT);
      CREATE INDEX IF NOT EXISTS sym_name ON symbols(name COLLATE NOCASE);
      CREATE INDEX IF NOT EXISTS sym_file ON symbols(path,line);
      CREATE TABLE IF NOT EXISTS edges(path TEXT REFERENCES files(path) ON DELETE CASCADE,caller TEXT,target TEXT,line INTEGER);
      CREATE INDEX IF NOT EXISTS edge_src ON edges(caller);
      CREATE INDEX IF NOT EXISTS edge_dst ON edges(target);
      CREATE INDEX IF NOT EXISTS edge_path ON edges(path);`);
  }
  files(){return this.db.prepare('SELECT path,fingerprint FROM files').all() as Array<{path:string;fingerprint:string}>;}
  remove(path:string){this.db.prepare('DELETE FROM files WHERE path=?').run(path);}
  put(path:string,meta:FileMeta,data:Awaited<ReturnType<typeof parseFile>>){
    this.db.exec('BEGIN IMMEDIATE');
    try{
      this.remove(path);
      this.db.prepare('INSERT INTO files VALUES (?,?,?,?,?)').run(path,meta.fingerprint,data.lang,meta.bytes,Number(data.hasErrors));
      const sym=this.db.prepare('INSERT INTO symbols VALUES (?,?,?,?,?,?)');
      for(const s of data.symbols)sym.run(path,s.name,s.kind,s.line,s.end,s.scope);
      const edge=this.db.prepare('INSERT INTO edges VALUES (?,?,?,?)');
      for(const e of data.edges)edge.run(path,e.caller,e.target,e.line);
      this.db.exec('COMMIT');
    }catch(e){this.db.exec('ROLLBACK');throw e;}
  }
  query(input:GraphRequest){
    const {operation}=input,q=String(input.query??'').trim();
    if(operation==='stats')return this.db.prepare(`SELECT COUNT(*) files,COALESCE(SUM(bytes),0) bytes,
      (SELECT COUNT(*) FROM symbols) symbols, (SELECT COUNT(*) FROM edges) edges,
      COALESCE(SUM(partial),0) syntaxWarnings FROM files`).get();
    if(!q||q.length>480)throw Error('请提供符号名或文件路径');
    const limit=Math.max(1,Math.min(150,Math.floor(Number(input.limit)||25)));
    const sql={
      definition:'SELECT * FROM symbols WHERE name=? COLLATE NOCASE ORDER BY path,line LIMIT ?',
      search:"SELECT * FROM symbols WHERE name LIKE ? ESCAPE '!' ORDER BY name COLLATE NOCASE,path,line LIMIT ?",
      file:'SELECT * FROM symbols WHERE path=? ORDER BY line LIMIT ?',
      callers:'SELECT * FROM edges WHERE target=? ORDER BY path,line LIMIT ?',
      callees:'SELECT * FROM edges WHERE caller=? ORDER BY path,line LIMIT ?'
    };
    if(!Object.hasOwn(sql,operation))throw Error('不支持的图谱查询');
    return this.db.prepare(sql[operation]).all(operation==='search'?q.replace(/[!%_]/g,x=>'!'+x)+'%':q,limit);
  }
  close(){this.db.close();}
}
