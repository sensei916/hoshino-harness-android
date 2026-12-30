import {createHash} from 'node:crypto';
import type {CodeIntel} from '../hoshino-code-intel/index.js';
type Syntax=CodeIntel['syntax'];

type Params={symbol:string;scope?:string;kind?:string;line?:number;part?:'body'|'node';replacement:string;expected_sha256:string};
type Match={start:number;end:number;type:string;name:string;scope:string;line:number;body?:{start:number;end:number;type:string}};
const HASH=(text:string)=>createHash('sha256').update(text).digest('hex');
const LIMIT=2*1024*1024;
const extra=new Set(['constructor_declaration','class_specifier','struct_specifier','interface_declaration','method_signature']);
// Some grammars absorb a trailing comment *after* the closing brace as an extra child.
// Never consume that comment when replacing the declaration, even if Tree-sitter attaches it to the body.
function range(n:any){
  let last=n;
  for(let depth=0;depth<512&&last.childCount;depth++){
    let i=last.childCount-1;
    while(i>=0&&(last.child(i).isExtra||/^(?:line_|block_)?comment$/.test(last.child(i).type)))i--;
    if(i<0)break;
    last=last.child(i);
  }
  return {start:n.startIndex as number,end:last.endIndex as number,type:n.type as string};
}
function bodyOf(n:any){
  const fn=n.childForFieldName('value')??n;
  return fn.childForFieldName('body')??fn.namedChildren.find((c:any)=>
    ['function_body','class_body','compound_statement','block','field_declaration_list','declaration_list'].includes(c.type));
}
/** web-tree-sitter 0.24 reports UTF-16 positions. Do not translate these offsets to byte indices. */
async function names({parser,symbolName,declaration}:Syntax,language:string,source:string,symbol:string,signal?:AbortSignal):Promise<Match[]>{
  const p=await parser(language);
  signal?.throwIfAborted();
  const tree=p.parse(source);
  if(!tree)throw Error('语法解析失败');
  try{
    if(tree.rootNode.hasError)throw Error('语法树包含语法错误，未写入。可先用精确文本补丁修复语法。');
    const stack:[any,string][]=[[tree.rootNode,'']],hits:Match[]=[];
    let count=0;
    while(stack.length){
      const [n,scope]=stack.pop()!;
      if(++count>200000)throw Error('语法树超过本机单次处理上限');
      let inner=scope;
      if(declaration.test(n.type)||extra.has(n.type)){
        const name=symbolName(n);
        if(name){
          const body=bodyOf(n);
          if(name===symbol){
            const hit:Match={...range(n),name,scope,line:n.startPosition.row+1,body:body?range(body):undefined};
            if(source.slice(hit.start,n.endIndex)!==n.text)throw Error('语法树偏移不一致');
            hits.push(hit);
          }
          if(n.type!=='variable_declarator'||body)inner=scope?scope+'.'+name:name;
        }
      }
      const children=n.namedChildren;
      for(let i=children.length-1;i>=0;i--)if(children[i].namedChildCount)stack.push([children[i],inner]);
    }
    return hits;
  }finally{tree.delete();}
}

function validate(source:string,a:Params){
  if(!source||source.includes('\0')||Buffer.byteLength(source)>LIMIT)throw Error('仅支持不超过 2 MiB 的 UTF-8 源文件');
  if(!/^[a-f0-9]{64}$/i.test(a.expected_sha256??'')||HASH(source)!==a.expected_sha256.toLowerCase())
    throw Error('文件已变化，请重新读取 file_fingerprint');
  if(typeof a.symbol!=='string'||!a.symbol||a.symbol.length>180||
      (a.scope!=null&&(typeof a.scope!=='string'||a.scope.length>512))||
      (a.kind!=null&&typeof a.kind!=='string')||
      (a.line!=null&&(!Number.isSafeInteger(a.line)||a.line<1))||
      (a.part!=null&&a.part!=='body'&&a.part!=='node'))throw Error('请指定一个准确的声明和可选作用域、类型、行号');
  if(typeof a.replacement!=='string'||!a.replacement.trim()||a.replacement.includes('\0')||
     a.replacement!==Buffer.from(a.replacement).toString()||Buffer.byteLength(a.replacement)>LIMIT)
    throw Error('请提供合法 UTF-8 的局部新节点');
}

export async function planAst(syntax:Syntax,file:string,source:string,a:Params,signal?:AbortSignal){
  validate(source,a);
  const language=syntax.fileLanguage(file);
  if(!language)throw Error('此扩展名当前没有语法解析器');
  const candidates=(await names(syntax,language,source,a.symbol,signal)).filter(h=>
    (a.scope==null||h.scope===a.scope)&&(a.line==null||h.line===a.line)&&(a.kind==null||h.type===a.kind));
  if(!candidates.length)throw Error('没有匹配的声明，请核对名称、作用域和行号');
  if(candidates.length!==1)throw Error('声明不唯一，请指定完整作用域或行号。候选行 '+candidates.slice(0,10).map(n=>n.line).join('、'));
  const hit=candidates[0],span=a.part==='body'?hit.body:hit;
  if(!span)throw Error('此符号没有单独的主体，请替换整个声明节点');
  const indent=source.slice(source.lastIndexOf('\n',span.start-1)+1,span.start).match(/^[\t ]*/)?.[0]??'';
  const newline=source.includes('\r\n')?'\r\n':'\n';
  // Replacement starts at the first token. Subsequent lines are relative to this node's original indentation.
  const block=a.replacement.trim().replace(/\r\n?/g,'\n').split('\n')
    .map((line,i)=>i&&line?indent+line:line).join(newline);
  const after=source.slice(0,span.start)+block+source.slice(span.end);
  if(after===source)throw Error('新旧节点相同');
  if(Buffer.byteLength(after)>LIMIT)throw Error('结果超过 2 MiB');
  const check=(await names(syntax,language,after,a.symbol,signal)).find(h=>h.start===hit.start&&h.scope===hit.scope&&h.type===hit.type);
  const part=a.part==='body'?check?.body:check;
  if(!check||!part||part.start!==span.start||part.end!==span.start+block.length||
      check.end!==hit.end+block.length-(span.end-span.start))
    throw Error('修改越出声明、产生额外节点或更改了符号名称和类型');
  return {after,summary:{symbol:hit.name,scope:hit.scope,kind:hit.type,line:hit.line,part:a.part??'node',
    removed:span.end-span.start,inserted:block.length,language,syntax:'ok'}};
}
