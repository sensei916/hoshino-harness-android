// Portable subset: declarative data only. Unknown event handlers, links, code or network properties fail closed.
export const nativeV2=['text_block','headline','quote','inline_code','divider','pill_group','key_value','progress_bar',
  'sparkline','counter','switch','slider','rating','single_choice','multi_choice','text_input','accordion','selection_tabs',
  'copy_text','step_list','number_input'] as const;
export const controls=new Set<string>(nativeV2);
const aliases:Record<string,string>={
  text:'text_block',paragraph:'text_block',title:'headline',heading:'headline',code:'inline_code',badge:'pill_group',chips:'pill_group',
  progress:'progress_bar',toggle:'switch',radio:'single_choice',checkboxes:'multi_choice',input:'text_input',tabs:'selection_tabs',
  steps:'step_list',number:'number_input',checklist:'action_checklist'
};
function object(v:unknown):Record<string,any>{
  if(!v||typeof v!=='object'||Array.isArray(v))throw Error('需提供组件对象');
  return v;
}
function only(o:Record<string,any>,allowed:string){
  if(Object.keys(o).some(k=>!allowed.split(' ').includes(k)))throw Error('不支持该字段');
}
function item(value:unknown,i:number){
  const x=typeof value==='string'?{label:value}:object(value);
  only(x,'id label text detail description value min max step unit');
  const {description,text,...rest}=x;
  return {...rest,id:x.id??'i'+i,label:x.label??text,detail:x.detail??description};
}
function widget(value:unknown,i:number){
  const w=object(value);
  only(w,'id type kind title label text value items options children min max step unit detail');
  const kind=w.type??w.kind;
  if(typeof kind!=='string')throw Error('组件类型无效');
  const type=Object.hasOwn(aliases,kind)?aliases[kind]:kind;
  const title=w.title??w.label??w.text??type;
  const list=w.items??w.options??w.children??[{label:w.label??w.text??title,detail:w.detail,
    min:w.min,max:w.max,step:w.step,unit:w.unit,value:w.value}];
  if(!Array.isArray(list))throw Error('组件内容应为数组');
  return {type,title,id:w.id??'c'+i,items:list.map(item)};
}
export function normalizeDialect(input:unknown){
  const data=object(input);
  const flavor=data.dialect??data.format??(data['dsh-ui']?'dsh-ui':data.genui?'genui':data.v===2?'native-v2':null);
  if(!flavor)return data;
  if(!['dsh-ui','genui','native-v2'].includes(flavor))throw Error('未知界面方言');
  let body=data;
  if(Object.hasOwn(data,flavor)){only(data,flavor);body=object(data[flavor]);}
  only(body,'v version engine dialect format title fallback layout components widgets children');
  if(body.engine&&body.engine!=='native')throw Error('仅支持原生组件');
  if(body.v!=null&&![1,2].includes(body.v))throw Error('版本不支持');
  const rows=body.components??body.children??body.widgets;
  if(!Array.isArray(rows))throw Error('缺少微工具组件');
  return JSON.parse(JSON.stringify({v:1,engine:'native',title:body.title,layout:body.layout??'stack',
    fallback:body.fallback,widgets:rows.map(widget)}));
}
export function allowedFields(type:string,x:Record<string,unknown>){
  const n=(v:unknown,lo=-1e9,hi=1e9)=>{
    if(typeof v!=='number'||!Number.isFinite(v)||v<lo||v>hi)throw Error('无效数值');
    return v;
  };
  if(['progress_bar','slider','counter','number_input'].includes(type)){
    const a=n(x.min??0),b=n(x.max??100);
    if(b<=a)throw Error('上限须大于下限');
    n(x.value??a,a,b);if(x.step!==undefined)n(x.step,1e-6,b-a);
    if(x.unit!==undefined&&(typeof x.unit!=='string'||x.unit.length>25))throw Error('单位无效');
    return 'min max step value unit';
  }
  if(type==='sparkline'||type==='rating'){
    if(type==='sparkline')n(x.value);
    else if(!Number.isInteger(n(x.value??0,0,5)))throw Error('评分需为整数');
    return 'value';
  }
  if(['switch','single_choice','multi_choice','step_list'].includes(type)){
    if(x.value!==undefined&&typeof x.value!=='boolean')throw Error('需要布尔值');
    return 'value';
  }
  if(x.value!==undefined&&(typeof x.value!=='string'||x.value.length>1000))throw Error('文本过长');
  return 'value';
}
