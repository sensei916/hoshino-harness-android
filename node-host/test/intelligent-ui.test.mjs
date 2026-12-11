import test from 'node:test';
import assert from 'node:assert/strict';
import {readFile} from 'node:fs/promises';
import {validateSurface,safeMiniSource,offlineDirectives} from '../dist/plugins/hoshino-intelligent-ui/validator.js';
import {evaluateFormula} from '../dist/plugins/hoshino-intelligent-ui/evaluator.js';
import {surfaceOffer} from '../dist/plugins/hoshino-intelligent-ui/prompt-hint.js';
import {apply} from '../dist/plugins/hoshino-intelligent-ui/index.js';

const widget = (type, item={}, extra={})=>({id:'w',type,title:'预算',items:[{id:'a',label:'项目',...item}],...extra});
const card = w=>({title:'现场',fallback:'以下是结果。',widgets:[w]});
const cases=[
 ['comparison_matrix',{cells:['6']},{columns:['预算']}],['interactive_calculator',{min:0,max:8,value:2},{outputs:[{label:'结果',formula:'a*4+1'}]}],
 ['hotspot_diagram',{x:25,y:40},{paths:['M0 0 L50 50']}],['action_checklist',{}],['timeline_planner',{start:1,duration:2,lane:'甲'}],
 ['data_chart',{value:3},{chart:'radar'}],['structured_form',{control:'multi',options:['一','二']}],['tabbed_explorer',{detail:'信息'}],
 ['diff_review_card',{before:'旧',after:'新'}],['kpi_strip',{value:3,unit:'项'}],['callout_grid',{value:'提示'}],
];
for(const [k,item,extra] of cases)test('native/'+k,()=>assert.equal(validateSurface(card(widget(k,item,extra)),'native').ok,true));
test('bounds, malformed input, incompatible component fields: produce Markdown fallback',()=>{
 const broken=card(widget('comparison_matrix',{cells:['a','b']},{columns:['x']}));assert.deepEqual(validateSurface(broken,'native'),{ok:false,markdown:'现场\n\n以下是结果。'});
 for(const input of [null, '{', {title:'a',widgets:[]},card(widget('unknown')),card(widget('interactive_calculator',{min:2,max:1},{outputs:[]})),
       {...card(widget('action_checklist')),undeclared:true},{title:'z',widgets:Array.from({length:24},()=>widget('action_checklist'))}])
   assert.equal(validateSurface(input,'native').ok,false);
 assert.equal(validateSurface('```json\n'+JSON.stringify(card(widget('action_checklist')))+'\n```','native').ok,true);
});
test('renderer grants no command or arbitrary file URI from authored controls',()=>{
 const good={id:'ask',label:'连接状态',kind:'request_tool_execution',payload:{tool:'phone_status'}};
 const make=a=>({...card(widget('action_checklist')),actions:[a]});
 assert.equal(validateSurface(make(good),'native').ok,true);
 assert.equal(validateSurface(make({...good,payload:{tool:'audio_master_switch_profile',profile:'quiet'}}),'native').ok,true);
 assert.equal(validateSurface(make({...good,payload:{tool:'audio_master_switch_profile',profile:'notdeclared'}}),'native').ok,false);
 for(const payload of [{tool:'unlisted'},{tool:'phone_status',extra:'x'},{}])assert.equal(validateSurface(make({...good,payload}),'native').ok,false);
});
test('local arithmetic, lazy conditionals, syntax and resource limits',()=>{
 for(const [expr,x] of [['2^3^2',512],['-2^2',-4],['2^-2',.25],['if(a>2,sin(pi/2),1/0)',1],['max(abs(-4),floor(2.9))',4]])
  assert.equal(evaluateFormula(expr,{a:4}),x,expr);
 for(const x of ['1/0','1+','x.y','2(3)','5^99999','nope(2)', '('.repeat(27)+'1'+')'.repeat(27)])assert.throws(()=>evaluateFormula(x));
});
test('HTML resource requests fail before transport; actual WebView uses nonce CSP and disjoint code/data',async()=>{
 assert.equal(safeMiniSource('<canvas id="c"></canvas><script>let x=1;</script>'),true);
 assert.equal(safeMiniSource('<img src="https://example.org/a.png">'),false);
 assert.equal(validateSurface({title:'mini',fallback:'文字',html:'<script src="/x.js"></script>'},'sandbox_html').ok,false);
 const code=await readFile(new URL('../../app/src/main/java/app/hoshino/harness/ui/iui/SandboxedMiniAppView.kt',import.meta.url),'utf8');
 for(const d of offlineDirectives)assert.ok(code.includes(d),d);assert.ok(code.includes("script-src 'nonce-"));assert.ok(code.includes('blockNetworkLoads=true'));
 const runtime=await readFile(new URL('../../app/src/main/res/raw/hoshino_iui_mini.js',import.meta.url),'utf8');
 assert.ok(runtime.includes('window.acorn.parse'));assert.ok(!runtime.match(/\beval\s*\(|new\s+Function\s*\(/));assert.ok(!code.includes('addJavascriptInterface('));
});
test('Cordis tools persist through authenticated receipt, never forge successful render/pin',async()=>{
 const tools=new Map(),calls=[],events=new Map(),services=new Map();let receipt={rendered:true,callId:'real-call'};
 apply({on:(k,cb)=>events.set(k,cb),provide:(k,v)=>services.set(k,v),effect:()=>{},tools:{register(t){tools.set(t.name,t)}},androidBridge:{async call(k,p){calls.push([k,p]);return receipt;}}});
 assert.equal(services.get('hoshinoSurfaceOffer'),surfaceOffer);
 const exec={agent:{id:'real-session'},callId:'real-call',signal:new AbortController().signal};
 const observe=(name,seq,turn=1,callId='real-call')=>events.get('session/event')({id:'real-session'},{type:'tool/call',seq,data:{turn,callId,name}});
 observe('render_interactive_ui',12);const tool=tools.get('render_interactive_ui');assert.ok(tool);
 const args={ui_spec:card(widget('action_checklist')),engine:'native',sessionId:'other',callId:'other'};
 assert.match(await tool.execute(args,exec),/卡片引用：real-call/);
 const portable={...args,ui_spec:{json:JSON.stringify(args.ui_spec)}};
 assert.match(await tool.execute(portable,exec),/卡片引用：real-call/);assert.deepEqual(calls[0][1],calls[1][1]);
 assert.equal(calls[0][1].sessionId,'real-session');assert.equal(calls[0][1].callId,'real-call');
 for(const ack of [{},{rendered:false,callId:'real-call'},{rendered:true,callId:'other'}]){receipt=ack;assert.match(await tool.execute(args,exec),/已显示文字/);}
 assert.equal(calls[0][1].seq,12);assert.equal(calls[0][1].turn,1);
 events.get('session/event')({id:'real-session'},{type:'tool/result',data:{turn:1,message:{toolCallId:'real-call'}}});
 assert.match(await tool.execute(args,exec),/已显示文字/);
 observe('pin_interactive_ui',15);const pin=tools.get('pin_interactive_ui');receipt={offered:true};assert.match(await pin.execute({source_call_id:'render'},exec),/仅用户点选/);assert.equal(calls.at(-1)[1].op,'offerPin');
 receipt={};await assert.rejects(pin.execute({source_call_id:'render'},exec));assert.match(await tool.execute(args,{callId:'x'}),/已显示文字/);events.get('session/event')({id:'real-session'},{type:'turn/end',data:{turn:1}});
 await assert.rejects(pin.execute({source_call_id:'render'},exec));
});

test('no baseline prompt, no stale tool exposure and no capability widening for plain or unavailable contexts',()=>{
 const catalog=[{name:'render_interactive_ui'},{name:'pin_interactive_ui'}],old=['read','render_interactive_ui'];
 for(const q of ['你好','讲一下这个词','只用文字对比一下','创建独立 HTML 计算器'])assert.deepEqual([...surfaceOffer(q,catalog,new Set(),old).selected],[]);
 assert.deepEqual(surfaceOffer('普通问答',catalog,new Set(),old).previous,['read']);
 assert.deepEqual([...surfaceOffer('用计算器对比',[],new Set(),old).selected],[]);
 assert.deepEqual([...surfaceOffer('对比三个供应商',catalog,new Set(),old).selected],['render_interactive_ui']);
 assert.deepEqual([...surfaceOffer('钉到工作台',catalog,new Set(),old).selected],['pin_interactive_ui']);
});
