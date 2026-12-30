#!/usr/bin/env python3
"""Build two explicitly named Apache-2.0 variants with system Android services only.

Recompile the affected source files. Keep upstream resources, the namespaces of
the public classes and all unrelated implementation classes. Never mutate the
Gradle cache, rewrite DEX strings or patch compiled bytecode.
"""
import difflib,hashlib,io,json,os,re,subprocess,tempfile,urllib.request
from pathlib import Path
from zipfile import ZipFile,ZipInfo,ZIP_DEFLATED

ROOT=Path(__file__).resolve().parents[1]
CACHE=Path(os.getenv('HOSHINO_MAVEN',ROOT/'.research/maven')).resolve()
SRC=Path(os.getenv('HOSHINO_FORK_SOURCES',CACHE)).resolve()
GRADLE=Path(os.environ['HOSHINO_GRADLE']).resolve()
SDK=Path(os.environ['ANDROID_HOME'])/'platforms/android-37.0/android.jar'
GROUP='dev.hoshino.platform'
OUT=ROOT/'vendor/platform'
REPOS={'google':'https://dl.google.com/dl/android/maven2/','central':'https://repo.maven.apache.org/maven2/'}
A='google/androidx/activity/activity/1.10.1/activity-1.10.1'
O='central/com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0'
C='google/androidx/core/core/1.16.0/core-1.16.0.aar'
N='google/androidx/annotation/annotation-jvm/1.9.1/annotation-jvm-1.9.1.jar'
I='central/com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0.jar'
LOCK={
 A+'-sources.jar':'3764981c7fdc58dd1a4e1321eebafb31b052768ee85096592eb29620a67b89d3',
 A+'.aar':'b62b528c917de9be497eb6f88830197c20e9d21267c3916c613492e5ee837d4d',
 A+'.module':'893b73a4b16d19c0338675ad0b9fa5122d9c69c44f611871bd8c407d3be23a68',
 A+'.pom':'0ae4de888974f5cef982660900ec32a33f10968750db7afa9438daec183f14e7',
 O+'-sources.jar':'d91a769a4140e542cddbac4e67fcf279299614e8bfd53bd23b85e60c2861341c',
 O+'.jar':'b1050081b14bb7a3a7e55a4d3ef01b5dcfabc453b4573a4fc019767191d5f4e0',
 O+'.module':'607e220ff8215b929d829bbf54f332894f1459b4d795979aeafcbcc1cea54cf3',
 O+'.pom':'7c737040a9419522e7c50cc027416a70fe7c7629e52b219935ade6b4119c7d38',
 C:'6bf03d39dbe3744acce227d3b697374c3625aae1025fbec8ad9fd7bd58bce431',
 N:'1e343917ebf27ba96fe4dc52b1cad7fd32b738fbc6355bb6cd5b3b305d7212d0',
 I:'67543f0736fc422ae927ed0e504b98bc5e269fda0d3500579337cb713da28412'
}
def sha(raw):return hashlib.sha256(raw).hexdigest()

def fetch(k):
    p=SRC/Path(k).name if k.endswith('-sources.jar') else CACHE/k
    if not p.exists():
        repo,name=k.split('/',1)
        payload=urllib.request.urlopen(REPOS[repo]+name,timeout=120).read()
        if sha(payload)!=LOCK[k]:raise ValueError('Unexpected download: '+k)
        p.parent.mkdir(parents=True,exist_ok=True)
        p.write_bytes(payload)
    if sha(p.read_bytes())!=LOCK[k]:raise ValueError('Unexpected Maven file: '+k)
    return p

def writezip(entries):
    f=io.BytesIO()
    with ZipFile(f,'w') as z:
        for name,data in sorted(entries.items()):
            info=ZipInfo(name,(1980,1,1,0,0,0))
            info.external_attr=0o100644<<16
            z.writestr(info,data,compress_type=ZIP_DEFLATED,compresslevel=9)
    return f.getvalue()
def items(f):
    with ZipFile(f) as z:return {name:z.read(name) for name in z.namelist() if not name.endswith('/')}

def source_change(name,src):
    if name.endswith('/ActivityResultContracts.kt'):
        a=src.index('            internal const val GMS_ACTION_PICK_IMAGES =')
        b=src.index('            /**',a)
        removed=src[a:b]
        if removed.count('internal const val')!=2 or len(removed.splitlines())!=5:raise ValueError(name)
        return src[:a]+'            // Hoshino: only standard Android and system fallback pickers.\n\n'+src[b:]
    if name.endswith('/AndroidSocketAdapter.kt'):
        a=src.index('    val playProviderFactory:');b=src.index('    /**',a)
        if len(src[a:b].splitlines())!=3:raise ValueError(name)
        return src[:a]+'    // Hoshino: no optional Play provider.\n\n'+src[b:]
    old='      DeferredSocketAdapter(AndroidSocketAdapter.playProviderFactory),'
    if src.count(old)!=1:raise ValueError(name)
    return src.replace(old,'      // Hoshino: use the platform and the remaining open source adapters.')
def signatures(path,classes):
    names=[f[:-6].replace('/','.') for f in classes]
    txt=subprocess.check_output(['javap','-classpath',str(path),'-protected','-s',*names],text=True)
    owner=None
    members=set()
    for line in txt.splitlines():
        if line.endswith('{'):owner=re.sub(r'<.*?>','',line)
        if line.startswith('  ') and line.endswith(';') and 'descriptor:' not in line:member=line
        if 'descriptor: ' in line:
            key=member.split('(')[0].split()[-1]
            if key.startswith(('access$','GMS_')) or key=='getPlayProviderFactory':continue
            members.add((owner,key,line.split('descriptor: ')[1]))
    return members
def compile_variant(tmp,base,package,version,suffix,files,module):
    parent=tmp/package
    parent.mkdir()
    src=items(fetch(base+'-sources.jar'))
    diff=[];paths=[];prefixes=[]
    for name in files:
        old=src[name].decode()
        new=source_change(name,old)
        diff.extend(difflib.unified_diff(old.splitlines(True),new.splitlines(True),'a/'+name,'b/'+name,n=0))
        path=parent/Path(name).name
        path.write_text(new);paths.append(path)
        prefixes.append(name[:-3])
    artifact=fetch(base+suffix)
    original=parent/'original.jar'
    if suffix=='.aar':
        outer=items(artifact)
        original.write_bytes(outer['classes.jar'])
        core=parent/'core.jar'
        core.write_bytes(items(fetch(C))['classes.jar'])
        deps=[core,fetch(N)]
    else:
        original.write_bytes(artifact.read_bytes());deps=[fetch(I)]
    lib=GRADLE/'lib'
    cp=[original,SDK,lib/'kotlin-stdlib-2.3.0.jar',*deps]
    for f in cp:
        if not f.is_file():raise FileNotFoundError(f)
    compiled=parent/'compiled.jar'
    subprocess.run(['java','-XX:ActiveProcessorCount=2','-Xmx680m','-cp',str(lib/'*'),
        'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-module-name',module,
        '-jvm-target','1.8','-Xfriend-paths='+str(original),'-classpath',os.pathsep.join(map(str,cp)),
        *map(str,paths),'-d',str(compiled)],check=True)
    raw=items(original)
    def relevant(k):return k.endswith('.class') and k[:-6].split('$')[0] in prefixes
    before=sorted(k for k in raw if relevant(k))
    after={k:v for k,v in items(compiled).items() if k.endswith('.class')}
    if not before or not all(relevant(k) for k in after):raise ValueError('Unexpected class set')
    if set(before)-after.keys():raise ValueError('Lost classes: '+str(set(before)-after.keys()))
    missing=signatures(original,before)-signatures(compiled,before)
    if missing:raise ValueError('Unintended ABI change: '+str(sorted(missing)[:5]))
    for k in before:del raw[k]
    raw.update(after)
    if any(b'com.google.android.gms' in b for b in raw.values()):raise ValueError('Optional integration still present')
    binary=writezip(raw)
    if suffix=='.aar':
        outer['classes.jar']=binary
        binary=writezip(outer)
    group=GROUP
    v=version+'-hoshino.1'
    gav=OUT/group.replace('.','/')/package/v
    gav.mkdir(exist_ok=True,parents=True)
    file=package+'-'+v
    (gav/(file+suffix)).write_bytes(binary)
    (OUT/(package+'.patch')).write_text(''.join(diff))
    metadata=json.loads(fetch(base+'.module').read_text())
    original_group=metadata['component']['group']
    metadata['component'].update(group=group,version=v)
    keep=[]
    for variant in metadata['variants']:
        if not any(r['name'].endswith(suffix) and r['name']==package+'-'+version+suffix for r in variant.get('files',[])):continue
        hashes={h:hashlib.new(h,binary).hexdigest() for h in ['md5','sha1','sha256','sha512']}
        variant['files']=[dict(name=file+suffix,url=file+suffix,size=len(binary),**hashes)]
        keep.append(variant)
    if len(keep)!=2:raise ValueError('Missing runtime or API variant')
    metadata['variants']=keep
    (gav/(file+'.module')).write_text(json.dumps(metadata,indent=2)+'\n')
    pom=fetch(base+'.pom').read_text().replace('>'+original_group+'<','>'+group+'<',1).replace('>'+version+'<','>'+v+'<',1)
    (gav/(file+'.pom')).write_text(pom)
    print(json.dumps(dict(gav=group+':'+package+':'+v,changedFiles=len(files),compiledClasses=len(after),
       unchangedClasses=sum(k.endswith('.class') for k in raw)-len(after),sha256=sha(binary),bytes=len(binary),
       originalSha256=LOCK[base+suffix],abi='No unrelated protected/public descriptor removed')))
if __name__=='__main__':
    with tempfile.TemporaryDirectory() as d:
        compile_variant(Path(d),A,'activity','1.10.1','.aar',
            ['androidx/activity/result/contract/ActivityResultContracts.kt'],'activity_release')
        compile_variant(Path(d),O,'okhttp','4.12.0','.jar',
            ['okhttp3/internal/platform/'+n+'.kt' for n in ['AndroidPlatform','Android10Platform','android/AndroidSocketAdapter']],'okhttp')
