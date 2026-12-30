import test from 'node:test';
import assert from 'node:assert/strict';
import {validateSurface} from '../dist/plugins/hoshino-intelligent-ui/validator.js';
import {widgetTypes} from '../dist/plugins/hoshino-intelligent-ui/schema.js';
import {nativeV2} from '../dist/plugins/hoshino-intelligent-ui/native-v2.js';
import {readFile} from 'node:fs/promises';

test('Native V2 controls have Compose renderers, matching Android allowlist and two input dialects',async()=>{
  const android=new URL('../../app/src/main/java/app/hoshino/harness/',import.meta.url);
  const kotlin=await readFile(new URL('ui/iui/MicroAppV2.kt',android),'utf8');
  const allowed=await readFile(new URL('core/MicroAppSchema.kt',android),'utf8');
  assert.equal(new Set(widgetTypes).size,32);
  for(const type of nativeV2){
    const w={type,title:'控件',items:[{label:'选项',...(type==='sparkline'?{value:7}:{})}]};
    for(const data of [{genui:{title:'面板',components:[w]}},{dialect:'dsh-ui',title:'面板',children:[w]},{v:2,title:'面板',widgets:[w]}]){
      const r=validateSurface(data,'native');
      assert.ok(r.ok,type);assert.equal(r.spec.widgets[0].type,type);
      assert.ok(validateSurface(r.spec,'native').ok,type);
    }
    assert.ok(kotlin.includes('"'+type+'"')&&allowed.includes('"'+type+'"'),type);
  }
});
test('micro apps do not carry imperative handlers or arbitrary actions through alternate formats',()=>{
  const invalid=[{type:'input',onClick:'x'},{type:'script',text:'x'},{type:'toggle',value:'false'},
    {type:'rating',value:7},{type:'slider',max:1,min:2},{type:'radio',options:[{label:'a',value:true},{label:'b',value:true}]}];
  for(const w of invalid)assert.equal(validateSurface({genui:{title:'A',components:[w]}},'native').ok,false);
  assert.equal(validateSurface({'dsh-ui':{title:'B',components:[{kind:'checkboxes',options:['x','y']}] }},'native').ok,true);
  assert.equal(validateSurface({dialect:'genui',title:'B',components:[{kind:'text',text:'ok'}],actions:[{}]},'native').ok,false);
});
