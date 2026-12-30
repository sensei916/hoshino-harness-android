import {createRequire} from 'node:module';
import {extname} from 'node:path';
import {fileURLToPath} from 'node:url';
import {createHash} from 'node:crypto';
import {readFile} from 'node:fs/promises';
const require=createRequire(import.meta.url);
const Parser=require('web-tree-sitter');
const languages:Record<string,string>={
  js:'javascript',jsx:'javascript',mjs:'javascript',cjs:'javascript',ts:'typescript',mts:'typescript',cts:'typescript',tsx:'tsx',
  kt:'kotlin',kts:'kotlin',py:'python',rs:'rust',go:'go',vert:'glsl',frag:'glsl',glsl:'glsl',comp:'glsl',
  c:'c',cpp:'cpp',cc:'cpp',h:'cpp',hpp:'cpp',java:'java'
};
export const fileLanguage=(path:string)=>languages[extname(path).slice(1).toLowerCase()];
const parsers=new Map<string,Promise<any>>();
let ready:Promise<void>|undefined;
export async function parser(language:string){
  if(!parsers.has(language)){
    parsers.set(language,(async()=>{
      await(ready??=Parser.init());
      const p=new Parser();
      const wasm=language==='glsl'?fileURLToPath(new URL('./tree-sitter-glsl.wasm',import.meta.url)):
        require.resolve('tree-sitter-wasms/out/tree-sitter-'+language+'.wasm');
      if(language==='glsl'&&createHash('sha256').update(await readFile(wasm)).digest('hex')!=='353631c6c8486fa6deb6bdd5f08fe065ab4662d9432d5ef01bf392830f88e24c')throw Error('GLSL 解析器校验失败');
      p.setLanguage(await Parser.Language.load(wasm));
      return p;
    })());
  }
  return parsers.get(language)!;
}
export type SymbolRow={name:string;kind:string;line:number;end:number;scope:string};
export type Edge={caller:string;target:string;line:number};
export const declaration=/^(?:(?:generator_)?function_(?:definition|declaration|item|signature)|class_(?:definition|declaration|specifier)|(?:interface|type_alias|object|enum|property|method|record)_declaration|method_definition|type_spec|(?:struct|enum|trait|type|const|mod|impl)_item|variable_declarator)$/;
const idType=/^(?:simple_|field_|type_|property_)?identifier$/;
export function symbolName(node:any){
  let n=node.childForFieldName('name')??node.childForFieldName('declarator');
  if(!n)n=node.namedChildren.find((ch:any)=>idType.test(ch.type)||ch.type==='variable_declaration');
  for(let i=0;n&&i<5&&!idType.test(n.type);i++)
    n=n.childForFieldName('declarator')??n.namedChildren.find((ch:any)=>idType.test(ch.type));
  return n?.text?.slice(0,180)??'';
}
export async function parseFile(path:string,text:string){
  const lang=fileLanguage(path);
  if(!lang)throw Error('语言不支持');
  const p=await parser(lang);
  const tree=p.parse(text);
  if(!tree)throw Error('分析失败');
  const symbols:SymbolRow[]=[],edges:Edge[]=[];
  try{
    const pending:[any,string][]=[[tree.rootNode,'']];
    let visited=0;
    while(pending.length){
      const [n,scope]=pending.pop()!;
      if(++visited>250000)throw Error('单文件语法树过大');
      let next=scope;
      if(declaration.test(n.type)||lang==='glsl'&&n.type==='declaration'&&!scope){
        const name=symbolName(n);
        if(name){
          symbols.push({name,kind:n.type,line:n.startPosition.row+1,end:n.endPosition.row+1,scope});
          if(n.type!=='variable_declarator'||n.childForFieldName('value')?.type==='arrow_function')next=name;
        }
      }
      if(n.type==='call'||n.type==='call_expression'||n.type==='method_invocation'){
        const target=n.childForFieldName('function')??n.childForFieldName('name')??n.firstNamedChild;
        const token=target?.text?.match(/([\p{L}_$][\p{L}\d_$]*)\s*(?:<[^>]*>)?$/u)?.[1];
        if(token&&token.length<180)edges.push({caller:scope,target:token,line:n.startPosition.row+1});
      }
      const children=n.namedChildren;
      for(let i=children.length-1;i>=0;i--)if(children[i].namedChildCount)pending.push([children[i],next]);
    }
    return {lang,symbols,edges,hasErrors:tree.rootNode.hasError};
  }finally{tree.delete();}
}
