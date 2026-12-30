#!/usr/bin/env python3
"""Build 297. Build the report directly from binary, JUnit, Node, CDP and FFmpeg receipts."""
from datetime import datetime,timezone
import argparse,json,re,subprocess
from pathlib import Path
from evidence import ROOT,CHECKS,RECORD,digest,node_counts,save

OUT=ROOT/'dist/delivery'
VERSION='0.4.0-m4.0'
BUILD=297


def require(check,reason):
    if not check:raise ValueError(reason)


def read(path):return json.loads(path.read_text())
def log(name):return (RECORD/(name+'.log')).read_text()
def describe(f):return dict(file=f.name,bytes=f.stat().st_size,sha256=digest(f))


def line(job,key):
    return next(json.loads(v) for v in log(job).splitlines() if v.startswith('{') and key in v)


def ok(job,marker):
    require(marker in log(job),job+' missing evidence')
    return dict(status='PASS',log=job+'.log')


def jvm_report(tag,project):
    p=RECORD/(tag+'-'+project+'.json')
    d=read(p)
    require(d['summary']['status']=='PASS' and d['summary']['passed']==d['summary']['tests'],p.name)
    return dict(**d['summary'],file=p.name,markers=d['annotations'])


def android():
    app=jvm_report('final-jvm3','app')
    core=jvm_report('final-jvm3','core')
    notes=app['markers']+core['markers']
    require(any(n.startswith('actual ARM64 extraction SHA-256') for n in notes),'Archive extraction')
    require(any(n.startswith('M4 UI → ') for n in notes),'Missing real Compose path')
    wall=next(json.loads(n.split(' ',1)[1]) for n in notes if n.startswith('M4_STEP_JVM '))
    require(wall['pass'] and len(wall['samplesMs'])==100,'Missing JVM benchmark')
    return dict(app=app,core=core,passed=app['passed']+core['passed'],failed=0,wallClock=wall,
                busyTrial=read(RECORD/'busy-steps-app.json')['annotations'],isolatedTrial=jvm_report('phone','app'),touch=jvm_report('chat','app'),screens=jvm_report('final-ui3','app'),
                instrumentationCompile=ok('final-jvm3','BUILD SUCCESSFUL'))


def node():
    result={}
    for name,job in [('suite','full-node-8'),('requested13','test80'),('armCodex','arm-entry-refined')]:
        d=node_counts(log(job))
        require(d['pass'] and d['fail']==d['cancelled']==d['todo']==0,job)
        require(d['skipped']==0 or name=='suite' and d['skipped']==2,job+' skipped')
        result[name]=dict(**d,file=job+'.log')
    return dict(**result,typecheck=ok('typecheck8',' --noEmit'),build=ok('build80','actual boot plugins'),
                note='13 组指定用例也包含在全量套件中。ARM64 进程测试单独运行。')


def codex():
    host=log('full-node-8')
    require('self_doctor ready inactivePlugins 0' in host,'Inactive DSH plugins')
    arm=log('arm-entry-refined')
    routes={}
    for channel in ['pass-through','translated']:
        m=re.search(r'local fixture '+channel+r' requests (\d+) MCP calls (\d+) deltas (\d+)',arm)
        require(m and int(m[2])>0,channel)
        routes[channel]=dict(requests=int(m[1]),mcpCalls=int(m[2]),deltas=int(m[3]))
    require('apply_patch helper created verified fixture ARM64 via QEMU' in arm,'CLI alias')
    state=json.loads(re.search(r'^Entry \d+ \d+ \d+ true (.*)$',host,re.M)[1])
    require(state['embedded'] and state['ready'] and state['version']=='0.180.0','Embedded bridge')
    return dict(version=state['version'],architecture='Linux arm64 via QEMU user-mode',routes=routes,
                localFixture='PASS',mobileTransport=dict(source='full-node-8.log',active=state['choice'],policy=state['policy'],
                    host='Linux x86-64',transport='mobile/connect → WebSocket → session/create → prompt → MCP',
                    review='exitedReviewMode' in host,device='mock',inactivePlugins=0),
                arm64MobileTransport='PASS' if 'exitedReviewMode' in arm else 'UNVERIFIED',
                physicalDevice='UNVERIFIED',liveModels='UNVERIFIED',nativePhoneNoPrompt='UNVERIFIED',
                limitations=['本机模拟模型与手机端点。MCP 和网关使用 Linux 主机 Node，QEMU 运行 ARM64 官方 CLI。',
                    '只读夹具的空目录中若宿主限制 AGENTS.md 查找，则仅禁用测试轮次的工作区文档扫描。',
                    '宿主不支持嵌套完整访问。无审批配置和逻辑经过单测，未在真机验证。'])


def benchmarks(label):
    runs=read(CHECKS/'benchmarks'/label/'trials.json')
    require([s['benchmark'] for s in runs]==['uds-rtt','codegraph','cdp-step','m4-token-suite'],'Missing benchmarks')
    return dict(runs={s['benchmark']:s.get('result',dict(status=s['status'])) for s in runs},
                otherRuns={p.parent.name:[dict(benchmark=row['benchmark'],status=row['status'],
                    p50=row.get('result',{}).get('p50'),p95=row.get('result',{}).get('p95')) for row in read(p)]
                    for p in sorted((CHECKS/'benchmarks').glob('*/trials.json')) if p.parent.name!=label},
                allPassedInThisRun=all(s['status']=='PASS' for s in runs),label=label,
                historicalCDP=[line('bench-cdp-step-'+n,'cdp-step') for n in ['1','2','3']],
                limits=dict(udsP50=1.5,udsP95=4,codegraphP95=25,explorationInputReduction=.7,cdpStepP95=276,
                            fiveCasesInputReduction=.55,androidP50=180,androidP95=276),
                scope='Linux 主机。浏览器包括触控、动画帧、可访问树和截图。Token 对比只计算指定任务的输入文本。',
                phone='UNVERIFIED')


def gallery():
    files=[]
    for p in sorted((CHECKS/'ui').rglob('*.png')):
        require(not p.is_symlink(),'Symlink')
        with p.open('rb') as inp:header=inp.read(24)
        require(header[:8]==b'\x89PNG\r\n\x1a\n','PNG')
        meta=describe(p)
        meta.update(file=p.relative_to(CHECKS/'ui').as_posix(),width=int.from_bytes(header[16:20],'big'),
                    height=int.from_bytes(header[20:24],'big'))
        files.append(meta)
    modes={}
    for vp in ['390x844','844x390','1280x800']:
        for mode in ['light','dark']:
            key=vp+'-'+mode
            group=[f for f in files if f['file'].startswith('m4/m4-'+key+'-')]
            require(len(group)>=11,'Incomplete gallery '+key)
            modes[key]=len(group)
    package=RECORD/'screenshots.json'
    save(package,files)
    return dict(count=len(files),m4=modes,manifest=describe(package),chat=read(RECORD/'chat-images.json'),
                source='Roborazzi Native Graphics',physicalDevice=False,illustrativeData=True)


def packages():
    main=read(CHECKS/'apk-normal/result.json')
    alt=read(CHECKS/'apk-coexist/result.json')
    fast=read(CHECKS/'apk-fast/result.json')
    for data in (main,alt,fast):
        require(data['status']=='PASS' and data['sdk']['status']=='PASS',data['name'])
        require(data['versionName']==VERSION and data['versionCode']==BUILD,'Version mismatch')
        require(data['sha256']==digest((ROOT/'dist/unsigned' if data is fast else OUT)/data['name']),'APK digest differs')
        for asset in ('harness-source.zip','kernel/arm64-v8a.txz'):
            require(data['assetDigests'][asset]==digest(ROOT/'app/src/main/assets'/asset),'Stale archive '+asset)
    require(main['certificateSHA256']==alt['certificateSHA256'] and not main['matchesBuild296'],'Expected test key')
    require(main['package']!=alt['package'] and not alt['debuggable'],'Separate app id')
    require(main['package']==fast['package'] and fast['unsignedHandoff'] and not fast['debuggable'],'Unexpected Fast build')
    require(fast['assetDigests']==main['assetDigests']==alt['assetDigests'],'Variant asset mismatch')
    return main,alt,fast


def kernel(apk):
    upstream=read(CHECKS/'upstream.json')
    runtime=read(ROOT/'licenses/m4/runtime-index.json')
    metrics=re.search(r'(\d+) actual boot plugins, (\d+) tools, (\d+) routes',log('repack4'))
    equivalence=read(RECORD/'packed-compare.json')
    require(equivalence['status']=='PASS' and equivalence['kernelTarSha256']==apk['decodedKernelSha256'],'Tested distribution differs')
    require(metrics and 'PACKED_MODULES_OK '+metrics[1] in log('m4pack4'),'No boot check')
    require(upstream['verified'],'DSH archive comparison not passed')
    fp=apk['decodedKernelSha256']
    require(fp in log('repack4') and fp in log('verify-assets4'),'Unverified runtime')
    versions=runtime['versions']
    require(versions['codexSha256'] in log('arm-entry-refined'),'Mismatched CLI')
    require('Verified identical:' in log('seeds2'),'Missing restore check')
    lock=read(ROOT/'node-host/package-lock.json')['packages']
    deps={k:lock['node_modules/'+k]['version'] for k in ['@deepseek-ai/dsh','@deepseek-ai/cordis',
        '@earendil-works/pi-ai','sculta-3d','tree-sitter-wasms','web-tree-sitter','js-tiktoken','noise-handshake']}
    require(fp in log('m4pack4'),'Native smoke tested a different image')
    return dict(**versions,packedFiles=equivalence['actual'],packedProof='packed-compare.json',packageLock=deps,decodedSha256=fp,compressedSha256=apk['assetDigests']['kernel/arm64-v8a.txz'],
                counts=runtime['counts'],plugins=int(metrics[1]),tools=int(metrics[2]),routes=int(metrics[3]),
                dependencies='按实际 DSH 发布包的 Cordis 依赖范围锁定。上游文件未打补丁。',
                upstream={k:upstream[k] for k in ['algorithm','archives','deployedFiles','omittedFiles','verified']},
                arm64Smoke=[s for s in log('m4pack4').splitlines() if s.startswith(('opt/','usr/'))],
                media=ok('arm-media','ARM64 video h264 High yuv420p 24 bt709 aac 48000'),
                restore=ok('seeds2','Restored and verified 117 inputs'),
                bootScope='QEMU 用户态运行组件，JVM 执行提取逻辑，宿主运行打包 JS。手机 PRoot 运行时仍需验证。')


def validation():
    python=log('python-tests3')
    count=re.search(r'Ran (\d+) tests in ([0-9.]+)s',python)
    require(count and '\nOK\n' in python,'Python tests')
    sdk=read(CHECKS/'android-runtime-scan.json')
    require(sdk['status']=='PASS' and not sdk['references'],'Android reference at runtime')
    checks={k:ok(k,'License gate passed:') for k in ['license-android2','license-node','license-apk-refined']}
    return dict(python=dict(passed=int(count[1]),elapsedSeconds=float(count[2]),note='空报告拒绝消息是反向单测预期输出。'),
                licenseGate=checks,runtimeArtifacts=len(sdk['artifacts']),references=sdk['references'],
                auditScope='检查指定类定义与引用、Gradle 依赖、npm 清单和 APK。此检查不能证明绝对零遥测或其他供应商组件一定开源。',
                networkOnDevice='UNVERIFIED')


def media():
    rec=read(OUT/'promo-verification.json')
    require(rec['pass'] and len(rec['masters'])==2 and rec['audioIdentical'],'Media gate')
    master=read(CHECKS/'audio/master.json')
    for video in rec['masters']:
        f=OUT/video['name']
        require(video['summary']['sha256']==digest(f) and video['pass'],'Media digest '+f.name)
    return dict(**rec,mix=read(CHECKS/'audio/mix.json'),beforeMux=master,
                voiceover='普通话，离线 sherpa-onnx + MeloTTS',
                assets='自制程序配乐、音效、模型与本次构建的测试截图。未使用参考片音频。',
                grids=[describe(OUT/name) for name in ['promo-storyboard-9grid.jpg','promo-storyboard-16x9-9grid.jpg']])


def main(args):
    normal,coexist,fast=packages()
    source=read(RECORD/'source-scan.json')
    require(not source['requiresReview'] and not source['newOver350'],'Source scan')
    layout=read(RECORD/'maintained-layout.json')
    parity=read(RECORD/'abi-parity.json')
    visual=read(RECORD/'ui-parity.json')
    require(layout['maintainedAndPinnedPass'] and not source['editedOver350'],'Source line audit')
    require(source['sourceCount']==layout['scanned'] and len(source['over350'])==len(layout['originalOverLimit']),'Scan input mismatch')
    require(parity['status']=='COMPATIBLE' and not visual['missing'] and not visual['extra'],'Parity inputs')
    require(visual['compared']>0 and visual['compared']==visual['before'],'Visual coverage')
    git=lambda *a:subprocess.check_output(['git',*a],cwd=ROOT,text=True).strip()
    require(not git('status','--porcelain','--untracked-files=no'),'Tracked sources are dirty')
    data=dict(schema='hoshino.m4.verification.1',product='星野 Harness M4',versionName=VERSION,versionCode=BUILD,
              recordedUtc=datetime.now(timezone.utc).isoformat(),commit=git('rev-parse','HEAD'),base=source['baseline'],
              inputs=read(RECORD/'input.json'),kernel=kernel(normal),apk=normal,coexistApk=coexist,unsignedFast=fast,
              node=node(),codex=codex(),jvm=android(),safety=validation(),ui=gallery(),
              benchmarks=benchmarks(args.trial),evidencePath='dist/checks/evidence',
              installWarning='与 Build 296 的签名不同。不要卸载原版。优先使用独立包名的共存版。',
              refactoring=dict(baseline="5041c7486f168d6bb982638539cbaaf9b7bea8ae",
                  abiFile="abi-parity.json",jvmClasses=len(parity['classes']),
                  jvmPreserved=sum(x['retained'] for x in parity['classes'].values()),
                  screenshots=dict(file='ui-parity.json',count=visual['compared'],samePixels=visual['samePixels'],
                                   changed=len(visual['changed']))),
              sourceAudit=dict(maintained=layout['maintained'],checked=layout['scanned'],
                   maintainedOverLimit=layout['maintainedOverLimit'],originalOverLimit=len(layout['originalOverLimit']),
                   allSourcesWithinLimit=layout['allSourcesWithinLimit'],extendedReport='maintained-layout.json',
                   newOver350=source['newOver350'],totalOver350=len(source['over350']),
                   editedOver350=source['editedOver350'],reviewedFixtures=source['reviewedFixtures'],
                   unresolvedFindings=source['requiresReview'],details='source-scan.json'),
              device=dict(physical='UNVERIFIED',android120Hz='UNVERIFIED',volumeDownUnder50ms='UNVERIFIED',
                          lockScreenContinuity='UNVERIFIED',threeDisplays='UNVERIFIED',virtualOcr='UNVERIFIED'),
              requiredButUnverified=['真机首装、实时多屏、熄屏任务连续性、物理急停、内存与耗电',
                 '真实账号授权、真实计费、实际限额与所有供应商协议完整性',
                 '真实局域网多设备传输、Blender 5.x 与 4K 硬件编码、三视口实机 120 Hz',
                 '跨 App 单步 P50/P95 以及 Android 本地 UDS 与 WebView 性能门槛'])
    require(any('actual ARM64 extraction SHA-256 '+normal['decodedKernelSha256'] in line
                for line in data['jvm']['core']['markers']),'JVM extraction digest does not match the installation archive')
    data['promoFacts']=read(CHECKS/'layout/inputs.json')['promoFacts']
    data['productionInputs']=dict(backend=describe(RECORD/'test64.log'),token=describe(RECORD/'bench-m4-token-suite-1.log'),
                                 mesh=describe(CHECKS/'3d/gyroscope.glb'),worker=line('worker-cli','paired'))
    for key,job,field in [('token','bench-m4-token-suite-1','benchmark'),('mesh','mesh1','faces'),
                          ('serviceBench','test64','serviceBench')]:
        original=line(job,field)
        require(data['promoFacts'][key]==(original if key!='serviceBench' else original[key]),'Changed film input')
    data['video']=media() if args.final else dict(status='PENDING')
    data['limitations']=['本轮增加 Linux Headless Shell 同步取帧。其他主机回退自动合成，实际使用路径在 CDP 结果中标注。',
                         '自有源码均不超过 350 行。保留原校验值的上游原件仍有超长文件，严格全树检查未通过。详见 maintained-layout.json。',
                         '在高负载下录得桌面浏览器延迟超标。保留每次数据，不对设备延迟作承诺。',
                         '工具转换受到上游模型能力限制。完整无损转换和所有第三方插件兼容性未经证实。',
                         '手机浏览器基于应用内独立 WebView。桌面 Chromium 使用 CDP。',
                         '设备和外部服务缺少条件的项目保持 UNVERIFIED。']
    if args.device:
        emulator=read(args.device)
        if emulator.get('status')=='PASS':
            require(emulator['apkSha256']==coexist['sha256'] and emulator['package']==coexist['package'],'Wrong AVD artifact')
            require(emulator['install']=='Success' and emulator['activity']=='ok','Missing launcher receipt')
            coexist['installation']='PASS_EMULATOR_ONLY'
        data['device']['emulator']=emulator
    data['status']='PARTIAL' if args.final else 'PRE_MEDIA'
    target=OUT/'VERIFICATION.json'
    save(target,data)
    print('Measured results written',target.name,data['status'],digest(target))


if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--final',action='store_true')
    p.add_argument('--trial',default='release')
    p.add_argument('--device',type=Path)
    main(p.parse_args())
