import {test} from 'node:test';
import assert from 'node:assert/strict';
import {createServer} from 'node:http';
import {spawn} from 'node:child_process';
import {mkdtemp,mkdir,rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {once} from 'node:events';
import {setTimeout as delay} from 'node:timers/promises';

const json=(res,value,status=200)=>res.writeHead(status,{'Content-Type':'application/json'}).end(JSON.stringify(value));
async function read(req){let data='';for await(const chunk of req)data+=chunk;return JSON.parse(data||'{}');}

test('on-device DSH workflows govern workbench writes, draft handoff and app launch', {timeout:60_000}, async t=>{
  const dir=await mkdtemp(join(tmpdir(),'hoshino-workbench-flow-'));
  const workspace=join(dir,'workspace');
  await mkdir(workspace);
  let notifyReady, mode='deny', battery=72, approvalClosed=false, writeWaiting=false, writeClosed=false;
  const ready=new Promise(resolve=>{notifyReady=resolve;});
  const approvals=[], events=[], requests=[], draftApprovals=[], intents=[];
  let draftMode='deny', phoneStatusApprovals=0, appMode='allow';
  const camera='com.fixture.camera', otherApp='com.fixture.calculator';
  const cameraRow={label:'Camera fixture',package:camera,system:false,state:[]};
  const inventories=[], launchApprovals=[], launches=[], observes=[];
  const server=createServer(async(req,res)=>{
    try {
      requests.push(req.url);
      if(req.headers.authorization!=='Bearer workbench-fixture')return json(res,{},401);
      const body=await read(req);
      if(req.url==='/ready')notifyReady(body);
      if(req.url==='/providers')return json(res,[]);
      if(req.url==='/device-info')return json(res,{model:'fixture',androidVersion:'16',battery});
      if(req.url==='/approve'&&body.tool==='tracker_record'){
        approvals.push(body.arguments);
        if(mode==='cancel-approval'){res.once('close',()=>{approvalClosed=true;});return;}
        return json(res,{approved:mode!=='deny',remember:true});
      }
      if(req.url==='/tweaks'&&body.op==='apps'){
        inventories.push(body);
        const inferred={selected:{kind:'android-app',package:camera,label:'unverified'}};
        if(appMode==='missing')return json(res,{ok:true,...inferred});
        if(appMode==='empty')return json(res,{total:0,shown:0,apps:[],...inferred});
        if(appMode==='malformed')return json(res,{total:1,shown:1,apps:[{...cameraRow,state:'invalid'}],...inferred});
        if(appMode==='truncated')return json(res,{total:2,shown:1,apps:[cameraRow],...inferred});
        if(['frozen','suspended','uninstalled(restorable)','unknown-disabled'].includes(appMode))
          return json(res,{total:1,shown:1,apps:[{...cameraRow,state:[appMode]}]});
        return json(res,{total:1,shown:1,apps:[cameraRow]});
      }
      if(req.url==='/approve'&&body.tool==='phone_launch_app'){
        launchApprovals.push(body.arguments);
        return json(res,{approved:appMode!=='deny',remember:true});
      }
      if(req.url==='/phone'&&body.action==='steps'){
        launches.push(body);
        if(appMode==='unconfirmed')return json(res,{ok:true});
        return json(res,{ok:true,completed:true,app:appMode==='wrong-app'?otherApp:camera,
          results:[{index:0,step:'open_app '+camera,ok:true}]});
      }
      if(req.url==='/phone'&&body.action==='observe'){
        observes.push(body);
        return json(res,{ok:true,app:camera,screen:'Fixture only'});
      }
      if(req.url==='/phone'&&body.action==='diagnose')return json(res,{ok:true,ready:true});
      if(req.url==='/approve'&&body.tool==='phone_status'){
        phoneStatusApprovals++;
        return json(res,{approved:true,remember:true});
      }
      if(req.url==='/approve'&&body.tool==='phone_intent'){
        draftApprovals.push(body.arguments);
        return json(res,{approved:draftMode!=='deny',remember:true});
      }
      if(req.url==='/intents'){
        intents.push(body);
        return json(res,{ok:true,op:draftMode==='wrong-receipt'?(body.op==='email'?'sms':'email'):body.op});
      }
      if(req.url==='/workbench'){
        events.push(body);
        if(body.action==='tracker_record'){
          if(mode==='cancel-write'){writeWaiting=true;res.once('close',()=>{writeClosed=true;});return;}
          if(mode==='unconfirmed')return json(res,{});
          return json(res,{saved:true,id:'entry-not-tracker-id'});
        }
        if(body.action==='tracker_read')return json(res,{days:[{total:72}],recent:[{value:72}]});
      }
      return json(res,{approved:true});
    } catch (error) { res.destroy(error); }
  });
  server.listen(0,'127.0.0.1');await once(server,'listening');
  const child=spawn(process.execPath,['dist/node-host/src/main.js'],{stdio:['pipe','pipe','pipe']});
  let logs='';
  child.stdout.on('data',b=>logs+=b);child.stderr.on('data',b=>logs+=b);
  child.stdin.end(JSON.stringify({callbackPort:server.address().port,callbackToken:'workbench-fixture',workspace,home:join(dir,'home')})+'\n');
  t.after(async()=>{
    if(child.exitCode===null&&child.signalCode===null){const ended=once(child,'exit');child.kill();await ended;}
    server.closeAllConnections();await new Promise(resolve=>server.close(resolve));
    await rm(dir,{recursive:true,force:true});
  });
  const info=await Promise.race([ready,once(child,'exit').then(()=>{throw Error(logs);}),
    delay(15_000,undefined,{ref:false}).then(()=>{throw Error('Readiness timeout: '+logs);})]);
  const base='http://127.0.0.1:'+info.port;
  const cookie=(await fetch(base+'/mobile/connect?token='+info.token,{redirect:'manual'})).headers.get('set-cookie').split(';')[0];
  const flow=async request=>{
    const res=await fetch(base+'/mobile/control',{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify({action:'workflows',request})});
    assert.equal(res.status,200,await res.clone().text());return res.json();
  };
  await fetch(base+'/mobile/control',{method:'POST',headers:{Cookie:cookie,'Content-Type':'application/json'},body:JSON.stringify({action:'m2',request:{operation:'approval-mode',scope:'default',mode:'manual'}})});
  assert.deepEqual(await flow({op:'save',workflow:{id:'charge_log',title:'Charge log',steps:[
    {id:'device',tool:'get_device_info',args:{}},
    {id:'record',tool:'tracker_record',args:{id:'${input.trackerId}',value:'${device.sample.percent}'}},
    {id:'check',tool:'tracker_read',args:{id:'${record.receipt.trackerId}'}},
  ]}}),{ok:true,id:'charge_log'});
  const until=async fn=>{
    for(let i=0;i<150;i++){const value=await fn();if(value)return value;await delay(40);}
    throw Error(JSON.stringify({requests,events,approvals,logs}).slice(-9000));
  };
  const start=async()=> (await flow({op:'run-direct',id:'charge_log',input:{trackerId:'battery-tracker'}})).run;
  const finish=run=>until(async()=> (await flow({op:'list'})).runs.find(row=>row.run===run&&row.state!=='running'));
  assert.equal((await finish(await start())).state,'stopped');
  assert.equal(approvals.length,1);
  assert.deepEqual(events,[],'no tracker call after denying write approval');

  mode='accept';
  const done=await finish(await start());
  assert.equal(done.state,'completed');
  assert.deepEqual(done.steps.map(step=>step.ok),[true,true,true]);
  assert.deepEqual(approvals.at(-1),{id:'battery-tracker',value:72});
  assert.deepEqual(events,[
    {action:'tracker_record',id:'battery-tracker',value:72},
    {action:'tracker_read',id:'battery-tracker'},
  ]);

  mode='unconfirmed';
  const unknown=await finish(await start());
  assert.equal(unknown.state,'stopped');
  assert.deepEqual(unknown.steps.map(step=>step.ok),[true,false]);
  assert.equal(approvals.length,3,'remember:true does not waive the one-shot write approval');
  assert.equal(events.length,3,'a missing receipt prevents the readback step');

  mode='cancel-approval';
  const run=await start();
  await until(()=>approvals.length===4);
  await flow({op:'cancel',run});
  assert.equal((await finish(run)).state,'cancelled');
  await until(()=>approvalClosed);
  assert.equal(events.length,3,'no tracker call after cancelling approval');

  mode='cancel-write';
  const pending=await start();
  await until(()=>writeWaiting);
  await flow({op:'cancel',run:pending});
  assert.equal((await finish(pending)).state,'cancelled');
  await until(()=>writeClosed);
  assert.equal(events.length,4,'cancelling the callback must not read back or replay the write');

  for(const value of [-1,0]){
    battery=value;
    assert.equal((await finish(await start())).state,'stopped');
    assert.equal(approvals.length,5,'invalid sample or zero tracker quantity never reaches write approval');
    assert.equal(events.length,4);
  }

  const draft={id:'calendar_draft',title:'Review calendar draft',steps:[
    {id:'status',tool:'phone_status',args:{}},
    {id:'draft',tool:'phone_intent',args:{op:'${input.action}',title:'${input.title}',start_ms:'${input.start}' }},
  ]};
  assert.deepEqual(await flow({op:'save',workflow:draft}),{ok:true,id:'calendar_draft'});
  const startDraft=async(action='calendar_event')=>(await flow({
    op:'run-direct',id:'calendar_draft',input:{action,title:'Local appointment',start:1838505600000},
  })).run;

  assert.equal((await finish(await startDraft())).state,'stopped');
  assert.equal(phoneStatusApprovals,1,'first step receives remembered phone approval');
  assert.equal(draftApprovals.length,1,'a previous phone tool approval must not cover the draft');
  assert.deepEqual(intents,[]);

  draftMode='accept';
  assert.equal((await finish(await startDraft('share'))).state,'stopped','resolved op is still validated before approval');
  assert.equal(draftApprovals.length,1);
  assert.equal((await finish(await startDraft())).state,'completed');
  assert.equal(draftApprovals.length,2);
  assert.equal(intents.length,1);
  const {sessionId,...draftCall}=intents[0];
  assert.ok(sessionId);
  assert.deepEqual(draftCall,{op:'calendar_event',title:'Local appointment',start_ms:1838505600000});

  draftMode='wrong-receipt';
  const mismatched=await finish(await startDraft());
  assert.equal(mismatched.state,'stopped');
  assert.deepEqual(mismatched.steps.map(step=>step.ok),[true,false]);
  assert.equal(draftApprovals.length,3);
  assert.equal(intents.length,2);

  for(const [op,input,args,expected] of [
    ['sms',{recipient:{number:'+12025550103'},payload:{body:'Fictional workflow draft'}},
      {number:'${input.recipient.number}',text:'${input.payload.body}'},
      {number:'+12025550103',text:'Fictional workflow draft'}],
    ['email',{recipient:{address:'nobody@example.invalid'},payload:{title:'Fictional subject',body:'Fictional workflow draft'}},
      {to:'${input.recipient.address}',subject:'${input.payload.title}',text:'${input.payload.body}'},
      {to:'nobody@example.invalid',subject:'Fictional subject',text:'Fictional workflow draft'}],
  ]) {
    const id=op+'_draft';
    assert.deepEqual(await flow({op:'save',workflow:{id,title:'Draft only: '+op,steps:[
      {id:'status',tool:'phone_status',args:{}},
      {id:'draft',tool:'phone_intent',args:{op:'${input.operation}',...args}},
    ]}}),{ok:true,id});
    const open=async()=>finish((await flow({op:'run-direct',id,input:{...input,operation:op}})).run);
    const baseline=intents.length, initialApprovals=draftApprovals.length;

    draftMode='deny';
    assert.equal((await open()).state,'stopped');
    assert.equal(intents.length,baseline,'denial prevents the Android draft-open callback');
    assert.deepEqual(draftApprovals.at(-1),{op,...expected},'approval sees resolved parameters');

    draftMode='wrong-receipt';
    const declinedReceipt=await open();
    assert.equal(declinedReceipt.state,'stopped');
    assert.deepEqual(declinedReceipt.steps.map(step=>step.ok),[true,false]);

    draftMode='accept';
    const acceptedReceipt=await open();
    assert.equal(acceptedReceipt.state,'completed');
    assert.deepEqual(acceptedReceipt.steps.map(step=>step.ok),[true,true]);
    assert.equal(draftApprovals.length,initialApprovals+3,'each draft requires its own decision');
    assert.deepEqual(intents.slice(baseline).map(({sessionId,...payload})=>{
      assert.ok(sessionId);
      return payload;
    }),[{op,...expected},{op,...expected}],'callback receives the native draft schema only');
  }

  const appFlow={id:'app_launch',title:'Open exact local app',steps:[
    {id:'catalog',tool:'phone_apps',args:{query:'${input.package}',limit:1}},
    {id:'launch',tool:'phone_launch_app',args:{app:'${catalog.selected.package}',expect:{app:'${catalog.selected.package}'}}},
    {id:'read',tool:'phone_observe',args:{full:true}},
  ]};
  assert.deepEqual(await flow({op:'save',workflow:appFlow}),{ok:true,id:appFlow.id});
  const launch=async(pkg=camera)=>finish((await flow({op:'run-direct',id:appFlow.id,input:{package:pkg}})).run);

  const badInventories=['missing','empty','malformed','truncated','frozen','suspended','uninstalled(restorable)','unknown-disabled'];
  for(const mode of badInventories){
    appMode=mode;
    assert.equal((await launch()).state,'stopped');
  }
  appMode='allow';
  assert.equal((await launch('camera')).state,'stopped','a label or partial query does not pick an unconfirmed package');
  assert.deepEqual(inventories.map(({query,limit})=>[query,limit]),[...badInventories.map(()=>[camera,1]),['camera',1]]);
  assert.deepEqual(launchApprovals,[],'missing, ambiguous, fuzzy, or invalid choices never reach launch approval');
  assert.deepEqual(launches,[]);

  appMode='deny';
  assert.equal((await launch()).state,'stopped');
  assert.deepEqual(launchApprovals,[{app:camera,expect:{app:camera}}]);
  assert.deepEqual(launches,[]);

  for(const mode of ['unconfirmed','wrong-app']){
    appMode=mode;
    assert.equal((await launch()).state,'stopped');
    assert.deepEqual(observes,[],'an unconfirmed or different foreground app never reaches observation');
  }
  appMode='allow';
  const opened=await launch();
  assert.equal(opened.state,'completed');
  assert.deepEqual(opened.steps.map(step=>step.ok),[true,true,true]);
  assert.equal(launchApprovals.length,4);
  assert.equal(launches.length,3);
  assert.deepEqual(launches.at(-1).steps,[{action:'open_app',app:camera,expect:{app:camera}}]);
  assert.equal(observes.length,1);
  assert.equal(launches.at(-1).sessionId,observes[0].sessionId);
});
