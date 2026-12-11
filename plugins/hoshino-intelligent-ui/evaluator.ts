/** Restricted finite arithmetic. Identifiers resolve only in the caller's numeric table. */
export function evaluateFormula(source:string, vars:Readonly<Record<string, number>> = {}):number {
 if (typeof source !== 'string' || source.length>256) throw Error('formula');
 const re=/\s*(?:(\d+(?:\.\d+)?|\.\d+)|([A-Za-z][A-Za-z0-9_]{0,47})|(<=|>=|==|!=|[+\-*/^%(),<>]))/gy;
 const tokens:string[]=[]; let pos=0; const s=source.trim();
 while(pos<s.length){re.lastIndex=pos;const hit=re.exec(s);if(!hit||tokens.length>=100)throw Error('syntax');tokens.push(hit[1]??hit[2]??hit[3]);pos=re.lastIndex;}
 let i=0;
 const finite=(v:number)=>{if(!Number.isFinite(v)||Math.abs(v)>1e15)throw Error('range');return v;};
 const fn:Record<string,[number,(...a:number[])=>number]> = {abs:[1,Math.abs],sqrt:[1,Math.sqrt],round:[1,Math.round],ceil:[1,Math.ceil],floor:[1,Math.floor],sin:[1,Math.sin],cos:[1,Math.cos],tan:[1,Math.tan],min:[2,Math.min],max:[2,Math.max],pow:[2,Math.pow],clamp:[3,(v,a,b)=>Math.min(Math.max(a,v),b)],if:[3,(v,a,b)=>v!==0?a:b]};
 const rank:Record<string,number>={'<':1,'>':1,'<=':1,'>=':1,'==':1,'!=':1,'+':2,'-':2,'*':3,'/':3,'%':3,'^':5};
 const parse=(level:number,depth:number,active=true):number=>{
  if(depth>22)throw Error('depth');const t=tokens[i++];let n:number;
  if(t==='+'||t==='-') n=(t==='-'?-1:1)*parse(4,depth+1,active);
  else if(t==='('){n=parse(0,depth+1,active);if(tokens[i++]!==')')throw Error('paren');}
  else if(t && /^[.\d]/.test(t)) n=active?finite(Number(t)):0;
  else if(t && /^[A-Za-z]/.test(t)){
   if(tokens[i]==='('){i++;if(!Object.hasOwn(fn,t))throw Error('unknown function');const args:number[]=[];do{const run=active&&(t!=='if'||args.length===0||(args.length===1?!!args[0]:!args[0]));args.push(parse(0,depth+1,run));if(tokens[i]!==',')break;i++;}while(args.length<5);
    if(tokens[i++]!==')'||args.length!==fn[t][0])throw Error('arity');n=active?finite(fn[t][1](...args)):0;
   }else if(t==='pi')n=Math.PI;else if(!Object.hasOwn(vars,t))throw Error('unknown variable');else n=active?finite(vars[t]):0;
  }else throw Error('operand');
  for(;;){const op=tokens[i];const p=rank[op]??-1;if(typeof p!=='number'||p<level)break;i++;const b=parse(p+(op==='^'?0:1),depth+1,active);if(!active)continue;
   switch(op){case '+':n+=b;break;case '-':n-=b;break;case '*':n*=b;break;case '/':n/=b;break;case '%':n%=b;break;case '^':n**=b;break;case '<':n=+(n<b);break;case '>':n=+(n>b);break;case '<=':n=+(n<=b);break;case '>=':n=+(n>=b);break;case '==':n=+(n===b);break;case '!=':n=+(n!==b);break;default:throw Error('op');} n=finite(n);
  }return n;
 };const result=parse(0,0);if(i!==tokens.length)throw Error('trailing');return finite(result);
}
