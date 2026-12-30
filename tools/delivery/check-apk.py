#!/usr/bin/env python3
"""Check actual install archives. Never expose a signing key or touch an installed package."""
import argparse,hashlib,json,os,re,struct,subprocess,tempfile
from pathlib import Path,PurePosixPath
from evidence import scrub
from zipfile import ZipFile

ROOT=Path(__file__).resolve().parents[2]
ORIGINAL='6189d0fefa988eb5153bbd5557e68c4d06754ff2d482bbf2209f285fae3c4502'
def digest(file):
    with file.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def command(report,folder,label,args,required=True):
    args=[str(s) for s in args]
    p=subprocess.run(args,cwd=ROOT,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True)
    txt=scrub(p.stdout)
    (folder/(label+'.log')).write_text(txt)
    report['checks'][label]={'exit':p.returncode,'status':'PASS' if p.returncode==0 else 'FAIL','required':required}
    if required and p.returncode:report['failures'].append(label)
    print(label,p.returncode,txt.strip().splitlines()[:1] or ['(no differences)'],flush=True)
    return txt

def elf(data):
    if data[:6]!=b'\x7fELF\x02\x01':raise ValueError('Not a little-endian 64-bit ELF')
    machine=struct.unpack_from('<H',data,18)[0]
    ph=struct.unpack_from('<Q',data,32)[0]
    ent,count=struct.unpack_from('<HH',data,54)
    loads=[]
    for i in range(count):
        typ,flags,off,vaddr,pa,filesz,memsz,align=struct.unpack_from('<IIQQQQQQ',data,ph+i*ent)
        if typ==1:loads.append(dict(align=align,congruent16k=off%16384==vaddr%16384))
    if machine!=183 or not loads:raise ValueError('No ARM64 load segments')
    return dict(sha256=hashlib.sha256(data).hexdigest(),segments=loads,
                aligned16k=all(l['align']>=16384 and l['congruent16k'] for l in loads))

def verify(a,folder,r):
    apk=a.apk.resolve()
    r.update(name=apk.name,bytes=apk.stat().st_size,sha256=digest(apk),originalCertificate=ORIGINAL)
    source=ROOT/'app/src/main/assets'
    def call(label,*args,required=True):return command(r,folder,label,args,required)
    def check(name,value):
        r['checks'][name]={'status':'PASS' if value else 'FAIL','required':True}
        if not value:r['failures'].append(name)
    call('align4','zipalign','-c','4',apk)
    call('align16','zipalign','-c','-P','16','4',apk)
    sig=call('signature','apksigner','verify','--verbose','--print-certs',apk,required=not a.unsigned)
    cert=re.findall(r'certificate SHA-256 digest:\s*([0-9a-fA-F]+)',sig)
    r['certificateSHA256']=cert[0].lower() if cert else None
    r['matchesBuild296']=r['certificateSHA256']==ORIGINAL
    r['signatureSchemes']=re.findall(r'Verified using (\S+) scheme .*?: true',sig)
    r['unsignedHandoff']=a.unsigned
    if a.unsigned:
        r['checks']['signature']['status']='EXPECTED_UNSIGNED' if not cert and r['checks']['signature']['exit']==1 else 'UNEXPECTED'
        check('notInstallable',not a.debug and not cert and not r['signatureSchemes'] and
              r['checks']['signature']['exit']==1 and 'DOES NOT VERIFY' in sig)
    else:
        check('singleSigner',len(set(cert))==1 and len(cert[0])==64 and bool(r['signatureSchemes']))
    badging=call('manifest','aapt','dump','badging',apk)
    pkg=re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'",badging,re.M)
    if not pkg:raise ValueError('No aapt package metadata')
    package,code,name=pkg.groups()
    debuggable=bool(re.search(r'^application-debuggable',badging,re.M))
    r.update(package=package,versionCode=int(code),versionName=name,debuggable=debuggable)
    check('applicationId',package==a.package)
    check('version',int(code)==a.code and name==a.version)
    check('buildType',debuggable==a.debug)
    check('entryPoint',"launchable-activity: name='app.hoshino.harness.MainActivity'" in badging)
    call('crc','unzip','-tq',apk)
    with ZipFile(apk) as archive:
        names=archive.namelist()
        check('uniqueSafePaths',len(names)==len(set(names)) and all(
              not PurePosixPath(n).is_absolute() and '..' not in PurePosixPath(n).parts and '\\' not in n for n in names))
        libs=[n for n in names if n.startswith('lib/') and n.endswith('.so')]
        abis=sorted(set(n.split('/')[1] for n in libs))
        r['abis']=abis
        check('arm64Only',abis==['arm64-v8a'])
        detail={Path(n).name:elf(archive.read(n)) for n in libs}
        r['native']=detail
        r['nativePageSizeCaveat']=[k for k,v in detail.items() if not v['aligned16k']]
        check('prootAndOcr',all(k in detail for k in ['libproot.so','libproot-loader.so','libonnxruntime.so']))
        if a.unsigned:
            check('noSignatureFiles',not any(re.match(r'^META-INF/.*\.(RSA|SF|DSA|EC)$',n,re.I) for n in names))
        check('noKeyStores',not any(n.lower().endswith(('.jks','.keystore','.pfx','.p12','.key')) for n in names))
        copied=['kernel/manifest.json','kernel/arm64-v8a.txz','harness-source.zip','mcp-directory.json','codex-models.json']
        copied.extend('ocr/'+f.name for f in sorted((source/'ocr').glob('*.onnx')))
        r['assetDigests']={}
        for n in copied:
            with archive.open('assets/'+n) as f:actual=hashlib.file_digest(f,'sha256').hexdigest()
            r['assetDigests'][n]=actual
            check('mirror:'+n,digest(source/n)==actual)
        r['decodedKernelSha256']=json.loads(archive.read('assets/kernel/manifest.json'))['arm64-v8a']
        check('licenses',any(n.endswith('OpenAI-Codex-LICENSE.txt') for n in names)
              and any(n.endswith('THIRD_PARTY.md') for n in names))
        if not r['failures']:
            with tempfile.TemporaryDirectory() as d:
                call('extractKernel','unzip','-q',apk,'assets/kernel/*','-d',d)
                call('diffKernel','diff','-qr',Path(d)/'assets/kernel',source/'kernel')
    call('sdk','python3',ROOT/'tools/verify-no-proprietary-sdk.py',apk,'--json',folder/'sdk.json')
    r['sdk']=json.loads((folder/'sdk.json').read_text())
    r['installation']='NOT_INSTALLABLE_UNSIGNED' if a.unsigned else 'UNVERIFIED'
    r['physicalDevice']='UNVERIFIED'
    r['status']='PASS' if not r['failures'] else 'FAIL'
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('apk',type=Path)
    p.add_argument('--package',required=True)
    p.add_argument('--code',default=299,type=int)
    p.add_argument('--version',default='0.4.0-m4.5')
    p.add_argument('--debug',action='store_true')
    p.add_argument('--unsigned',action='store_true',help='Verify a separate unsigned build intended for offline signing only')
    p.add_argument('--out',type=Path,required=True)
    a=p.parse_args()
    out=a.out.resolve()
    out.mkdir(parents=True,exist_ok=True)
    r=dict(status='ERROR',checks={},failures=[])
    try:verify(a,out,r)
    finally:(out/'result.json').write_text(json.dumps(r,indent=2,ensure_ascii=False)+'\n')
    print({k:v for k,v in r.items() if k not in ['checks','native','assetDigests','sdk']})
    raise SystemExit(r['status']!='PASS')
