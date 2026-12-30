"""Rebuild the ARM64 workstation from the pinned 296 image, signed packages and locked npm data."""
import hashlib, io, json, lzma, os, posixpath, shutil, stat, subprocess, sys, tarfile, tempfile, zipfile
from pathlib import Path, PurePosixPath
from alpine_lock import ROOT, LOCK, all_packages, verify_package, download, digest
CACHE=ROOT/'.research'
BASE='0817788caf2446d771fe2f0538229549fb7f735b4ab15d0dc07cc9abf34efb42'
APK='424fe236e4c338fc7a0d85dd1ec61ebf56ead113e8b4904d0415f65f05848532'
CODEX='d18547f82cd1c96d6610efd397cf313a64da3803bc2ee037fe20002ff65d624e'
TRIMESH='157a7a72b69928e3664e308635e9ab70cd494fa49d6dbaab8882b6d1e65a7ae4'
ABI='arm64-v8a'
APP=ROOT/'app/src/main'
PREFIX='opt/hoshino/node-host'
def unpack_296(apk):
    if digest(apk)!=APK:raise ValueError('Expected original Hoshino 296 APK')
    with zipfile.ZipFile(apk) as pack:
        raw=CACHE/'arm/base.tar';raw.parent.mkdir(parents=True,exist_ok=True)
        with pack.open('assets/kernel/arm64-v8a.txz') as f,lzma.open(f) as src,raw.open('wb') as out:
            shutil.copyfileobj(src,out,1024*1024)
        for n in ['libandroid-shmem.so','libproot-loader.so','libproot.so','libtalloc.so']:
            p=APP/'jniLibs'/ABI/n;p.parent.mkdir(exist_ok=True,parents=True)
            p.write_bytes(pack.read('lib/arm64-v8a/'+n))
    p=APP/'assets/licenses'/ABI/'proot-COPYING'
    p.parent.mkdir(exist_ok=True,parents=True)
    shutil.copyfile(ROOT/'rootfs/proot-COPYING',p)

def safe_path(path):
    p=PurePosixPath(path)
    if p.is_absolute() or '..' in p.parts or not p.parts:raise ValueError('Invalid path: '+path)
    return str(p)

def untar(archive,dest,links,base=False,prefix=None):
    for e in archive:
        if e.name in ('.','./',''):continue
        name=safe_path(e.name)
        if prefix:
            if not name.startswith(prefix):continue
            name='opt/codex/'+name[len(prefix):]
            if 'codex-path/' in name:continue
        if name.startswith(('.PKGINFO','.SIGN.', '.pre-', '.post-', '.trigger','.INSTALL','dev/','sys/','proc/')):continue
        if base and name.startswith(PREFIX) and not name.endswith('node-pty/build/Release/pty.node'):continue
        p=dest/name
        if e.isdir():
            p.mkdir(exist_ok=True,parents=True)
            continue
        if e.issym():
            if p.is_file():p.unlink()
            links[name]=e.linkname
            continue
        if not (e.isfile() or e.islnk()):continue
        links.pop(name,None)
        p.parent.mkdir(exist_ok=True,parents=True)
        if p.exists():p.chmod(0o644)
        with archive.extractfile(e) as f,p.open('wb') as out:shutil.copyfileobj(f,out,1024*1024)
        p.chmod((e.mode&0o755)|0o600)
def symlinks(dest,links):
    for name,target in sorted(links.items()):
        p=dest/name
        if p.exists():continue
        resolved=posixpath.normpath(posixpath.join('/',posixpath.dirname(name),target))
        relative=posixpath.relpath(resolved,'/'+posixpath.dirname(name))
        p.parent.mkdir(exist_ok=True,parents=True)
        if not p.parent.resolve().is_relative_to(dest):raise ValueError(name)
        p.symlink_to(relative)

def install_packages(dest):
    lock=json.loads(LOCK.read_text())
    rows=[r for r in lock if not r['buildOnly']]
    paths=all_packages(rows)
    links={}
    base=CACHE/'arm/base.tar'
    if digest(base)!=BASE:raise ValueError('Original rootfs fingerprint mismatch')
    with tarfile.open(base) as archive:untar(archive,dest,links,base=True)
    for path,row in zip(paths,rows):
        payload=verify_package(path,row)
        with tarfile.open(fileobj=io.BytesIO(payload),mode='r:gz') as archive:untar(archive,dest,links)
    f=download('https://registry.npmjs.org/@openai/codex/-/codex-0.180.0-linux-arm64.tgz',
               CACHE/'runtime/codex-arm64.tgz','c023b0091a4ecbd300f3dccdda38c65b325149569afd3b23878a151ee6372c12')
    with tarfile.open(f) as archive:untar(archive,dest,links,prefix='package/vendor/aarch64-unknown-linux-musl/')
    if digest(dest/'opt/codex/bin/codex')!=CODEX:raise ValueError('Codex payload mismatch')
    links['opt/codex/codex-path/rg']='/usr/bin/rg'
    links['usr/bin/codex']='/opt/codex/bin/codex'
    links['usr/bin/sculta']='/'+PREFIX+'/node_modules/sculta-3d/bin/sculta.mjs'
    links['usr/bin/rtk-pipe']='/'+PREFIX+'/dist/plugins/hoshino-token-diet/cli.js'
    f=download('https://files.pythonhosted.org/packages/4f/08/d04a8366644150f260ff231ee56d944cfdb14fd142590f122e857d5e915d/trimesh-5.2.6-py3-none-any.whl',
               CACHE/'build/trimesh.whl',TRIMESH)
    with zipfile.ZipFile(f) as wheel:
        for item in wheel.infolist():
            if item.is_dir():continue
            target=dest/'usr/lib/python3.12/site-packages'/safe_path(item.filename)
            target.parent.mkdir(exist_ok=True,parents=True)
            target.write_bytes(wheel.read(item))
    from seeds import font_path, stage_ocr
    stage_ocr()
    font=font_path()
    if not font.is_file() or digest(font)!='b76b0433203017ca80401b2ee0dd69350349871c4b19d504c34dbdd80541690a':
        raise ValueError('Provide the locked fonts-noto-cjk regular file via NOTO_CJK_TTC')
    (dest/'usr/share/fonts/opentype/noto').mkdir(parents=True,exist_ok=True)
    shutil.copyfile(font,dest/'usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc')
    for n in ['ffmpeg','ffprobe']:
        media=CACHE/'build/media/bin'/n
        if not media.is_file():raise RuntimeError('Run rootfs/build-ffmpeg.sh first')
        shutil.copy2(media,dest/'usr/bin'/n)
    symlinks(dest,links)
    (dest/'opt/hoshino/workstation-packages.json').write_text(json.dumps(rows))

def npm_tree(dest):
    deploy=CACHE/'deploy'
    deploy.mkdir(exist_ok=True)
    source=ROOT/'node-host'
    target=dest/PREFIX
    for f in ('package.json','package-lock.json'):
        shutil.copy2(source/f,target/f)
    if not (deploy/'node_modules').is_dir() or not (deploy/'package-lock.json').is_file() or digest(deploy/'package-lock.json')!=digest(source/'package-lock.json'):
        for f in ('package.json','package-lock.json'):shutil.copy2(source/f,deploy/f)
        subprocess.run(['npm','ci','--cpu=arm64','--os=linux','--libc=musl','--omit=dev','--ignore-scripts',
                        '--include=optional','--no-audit','--no-fund'],cwd=deploy,check=True)
    lock=json.loads((source/'package-lock.json').read_bytes())['packages']
    chosen={}
    def visit(name,start=deploy,optional=False):
        current=start
        while True:
            path=current/'node_modules'/name
            if (path/'package.json').is_file():break
            if current==deploy:
                if optional:return
                raise RuntimeError('Missing dependency '+name+' from '+str(start))
            current=current.parent
        rel=path.relative_to(deploy).as_posix()
        if rel in chosen:return
        data=json.loads((path/'package.json').read_bytes())
        if data['version']!=lock[rel]['version']:raise RuntimeError('Version mismatch: '+name)
        chosen[rel]=data['version']
        if name=='@deepseek-ai/dsh':return # CLI metadata only. Boot rows are listed explicitly.
        for child in set(data.get('dependencies',{}))|set(data.get('peerDependencies',{})):
            visit(child,path,data.get('peerDependenciesMeta',{}).get(child,{}).get('optional',False))
        for child in data.get('optionalDependencies',{}):
            visit(child,path,True)
    for seed in json.loads((ROOT/'rootfs/runtime-seeds.json').read_text())+[
        '@deepseek-ai/dsh','node-pty','@deepseek-ai/node-addon-system-linux-arm64',
        '@img/sharp-linuxmusl-arm64','@img/sharp-libvips-linuxmusl-arm64','node-addon-require-builtin-linux-arm64-musl']:
        visit(seed)
    for rel in sorted(chosen):
        def exclude(folder,names):
            drop={'node_modules','.git','prebuilds','test','tests','__tests__','examples','glibc','linux_arm64'}
            return [n for n in names if n in drop or n.endswith(('.map','.d.ts','.d.cts','.d.mts','.dll','.dylib'))]
        shutil.copytree(deploy/rel,target/rel,ignore=exclude,dirs_exist_ok=True)
    native=Path('node_modules/sodium-native/prebuilds/linux-arm64-musl')
    shutil.copytree(deploy/native,target/native,dirs_exist_ok=True)
    # require-addon uses /etc/alpine-release for its suffix. A prefix-based
    # QEMU run or a constrained procfs may not expose that file. Both names
    # must resolve to the same verified musl object, never the glibc build.
    addon=target/native/'sodium-native.node'
    if digest(addon)!=digest(deploy/native/'sodium-native.node'):raise ValueError('sodium-native copy mismatch')
    (addon.parent.parent/'linux-arm64').symlink_to('linux-arm64-musl',target_is_directory=True)
    (target/'node_modules/sculta-3d/bin/sculta.mjs').chmod(0o755)
    shutil.copytree(source/'dist',target/'dist',dirs_exist_ok=True,ignore=shutil.ignore_patterns('node_modules','.git','*.log'))
    cli=target/'dist/plugins/hoshino-token-diet/cli.js'
    if cli.exists():cli.chmod(0o755)
    from upstream import audit
    report=audit(dest,chosen)
    (dest/'opt/hoshino/upstream.json').write_text(json.dumps(report,indent=2)+'\n')
    meta={'packages':dict(sorted(chosen.items())),'dshVersion':chosen['node_modules/@deepseek-ai/dsh'],
          'codexVersion':'0.180.0','codexSha256':CODEX,'upstreamSourcesModified':False,'imageProcessing':True}
    (dest/'opt/hoshino/runtime-selection.json').write_text(json.dumps(meta,indent=2))
    print('Runtime closure:',len(chosen),flush=True)

def verify(dest):
    import platform
    runner=[] if platform.machine()=='aarch64' else ['qemu-aarch64','-L',str(dest)]
    env={'HOME':str(CACHE/'arm/home'),'PATH':os.getenv('PATH',''),'OPENBLAS_NUM_THREADS':'1',
         'PYTHONHOME':str(dest/'usr'),'PYTHONDONTWRITEBYTECODE':'1','DSH_TELEMETRY_DISABLED':'1',
         'CODEX_HOME':str(CACHE/'arm/home')}
    Path(env['HOME']).mkdir(exist_ok=True)
    def run(binary,*args):
        res=subprocess.run(runner+[str(dest/binary),*args],cwd=dest/PREFIX,env=env,
                           stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,timeout=300)
        if res.returncode:print(res.stderr[:2000],flush=True);res.check_returncode()
        print(binary,res.stdout.splitlines()[:2],flush=True)
        return res.stdout
    assert '0.180.0' in run('opt/codex/bin/codex','--version')
    assert 'ripgrep' in run('usr/bin/rg','--version')
    assert 'OpenSSL' in run('usr/bin/openssl','version')
    assert 'v24.24.0' in run('usr/bin/node','--version')
    for n in ['ffmpeg','ffprobe']:run('usr/bin/'+n,'-version')
    run('usr/bin/python3','-c','import numpy,scipy,trimesh,PIL;print(numpy.__version__,scipy.__version__,trimesh.__version__,PIL.__version__,trimesh.creation.box().is_watertight)')
    run('usr/bin/node','-e','require("node-pty");require("sharp")({create:{width:3,height:3,channels:3,background:"red"}}).png().toBuffer().then(x=>console.log("sharp+pty",x.length))')
    run('usr/bin/node','-e','const Noise=require("noise-handshake");const p=new Noise("IK",true);if(p.s.publicKey.length!==32)throw Error("native load");console.log("Noise IK linux-arm64-musl OK")')
    run('usr/bin/node','-e','const Ajv=require("ajv");if(!new Ajv().validate({type:"number"},22))throw Error("json schema");console.log("Ajv OK")')
    run('usr/bin/node','dist/node-host/src/verify-runtime.js')

def pack(dest):
    from pack import compress_pair
    target=APP/'assets/kernel'
    target.mkdir(exist_ok=True,parents=True)
    raw=CACHE/'arm/m4.tar'
    with tarfile.open(raw,'w',format=tarfile.PAX_FORMAT) as out:
        def clean(info):
            info.uid=info.gid=0;info.uname=info.gname='root';info.mtime=0
            if info.islnk():raise ValueError('Hard link '+info.name)
            return info
        for item in sorted(dest.iterdir()):out.add(item,arcname=item.name,filter=clean)
    compress_pair(raw,target/f'{ABI}.txz',CACHE/f'runtime/{ABI}.tgz')
    (target/'manifest.json').write_text(json.dumps({ABI:digest(raw)},indent=2)+'\n')
    print('ARM64 packed',raw.stat().st_size,(target/f'{ABI}.txz').stat().st_size,digest(raw))

def prepare(abi,codex,apk=None,stage_only=False):
    if abi!=ABI or codex!='0.180.0':raise ValueError('Full workstation needs arm64-v8a and Codex 0.180.0')
    if apk:unpack_296(Path(apk))
    from proot_assets import stage
    stage()
    root=CACHE/'arm'
    root.mkdir(exist_ok=True,parents=True)
    dest=Path(tempfile.mkdtemp(prefix='workstation-',dir=root))
    print('Staging',dest,flush=True)
    install_packages(dest)
    npm_tree(dest)
    verify(dest)
    if not stage_only:pack(dest)
    (root/'last-stage.txt').write_text(str(dest)+'\n')
if __name__=='__main__':prepare(ABI,'0.180.0',stage_only=True)
