#!/usr/bin/env python3
"""Build the two standalone PRoot executables for Android ARM64 (4 KiB and 16 KiB).

Preserve the user-provided talloc and shmem binaries byte-for-byte. Android
packages install libtalloc.so, not libtalloc.so.2. Present its on-device SONAME
to the linker on a private *build-only* copy, never edit the resulting binaries.
"""
from pathlib import Path
import argparse,hashlib,io,json,os,shutil,subprocess,tarfile,tempfile,urllib.request
from prepare import ROOT,deb_payload,REPO

LOCK=json.loads((ROOT/'rootfs/proot-source-lock.json').read_text())
SHMEM=json.loads((ROOT/'rootfs/termux-lock.json').read_text())['arm64-v8a']['libandroid-shmem']
DEPS={
 'proot-source.tar.gz':(LOCK['url'],LOCK['sha256']),
 'talloc-2.5.0.tar.gz':('https://www.samba.org/ftp/talloc/talloc-2.5.0.tar.gz','912afa237510ae542a7733998eb18a12bcda35ab6729c8e2ddb43e8d0ebab007'),
 Path(SHMEM['Filename']).name:(REPO+SHMEM['Filename'],SHMEM['SHA256'])
}
JNI=ROOT/'app/src/main/jniLibs/arm64-v8a'
TARGET=ROOT/'.research/build/independent-proot'
def sha(raw):return hashlib.sha256(raw).hexdigest()

def get(directory):
    directory.mkdir(parents=True,exist_ok=True)
    results=[]
    for name,(url,digest) in DEPS.items():
        p=directory/name
        raw=p.read_bytes() if p.is_file() else urllib.request.urlopen(url,timeout=120).read()
        if sha(raw)!=digest:raise ValueError('Checksum mismatch for '+name)
        if not p.is_file():p.write_bytes(raw)
        results.append(raw)
    return results
def write_inputs(sources,work):
    proot,talloc,shm=sources
    with tarfile.open(fileobj=io.BytesIO(proot)) as archive:
        archive.extractall(work,filter='data')
    inc=work/'include'
    (inc/'sys').mkdir(parents=True)
    with tarfile.open(fileobj=io.BytesIO(talloc)) as archive:
        (inc/'talloc.h').write_bytes(archive.extractfile('talloc-2.5.0/talloc.h').read())
    with tarfile.open(fileobj=io.BytesIO(deb_payload(shm))) as archive:
        header=next(f for f in archive if f.isfile() and f.name.endswith('/usr/include/sys/shm.h'))
        (inc/'sys/shm.h').write_bytes(archive.extractfile(header).read())
    lib=work/'lib'
    lib.mkdir()
    for name,digest in [('libtalloc.so','742b438c4d09e276985a61d44164c9de207b6d8cc268f3018cb3001961bcb309'),
        ('libandroid-shmem.so','84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731')]:
        raw=(JNI/name).read_bytes()
        if sha(raw)!=digest:raise ValueError('Restore the verified Build 296 dependencies first')
        if name=='libtalloc.so':
            old=b'libtalloc.so.2\0'
            if raw.count(old)!=1:raise ValueError('Unexpected SONAME')
            raw=raw.replace(old,b'libtalloc.so\0\0\0')
        (lib/name).write_bytes(raw)
    return work/('proot-'+LOCK['revision'])/'src'
def build(sources,work,ndk):
    src=write_inputs(sources,work)
    tools=ndk/'toolchains/llvm/prebuilt/linux-x86_64/bin'
    compiler=work/'cc.py'
    compiler.write_text("""#!/usr/bin/env python3
import sys,subprocess,os
args=sys.argv[1:]
arch='aarch64-linux-android29-clang'
if '-m32' in args:
    args.remove('-m32')
    arch='armv7a-linux-androideabi29-clang'
if any(a.endswith('ashmem_memfd.c') for a in args):args=['-include','string.h']+args
if '-o' in args and '-c' not in args:
    args+=['-Wl,-z,max-page-size=16384','-Wl,-z,common-page-size=16384']
sys.exit(subprocess.call([os.path.join(os.environ['NDK_BIN'],arch),*args]))
""")
    compiler.chmod(0o755)
    flags='-I'+str(work/'include')+' -DARG_MAX=131072 -DVERSION=\\"'+LOCK['revision']+'\\"'
    env=dict(os.environ,CC=str(compiler),GIT='true',NDK_BIN=str(tools),STRIP=str(tools/'llvm-strip'),
        CPPFLAGS=flags,CFLAGS=f'-O2 -fno-omit-frame-pointer -ffile-prefix-map={work}=.',
        LDFLAGS=f'-L{work}/lib -ldl',PROOT_UNBUNDLE_LOADER='/unused',PROOT_WITH_LIBANDROID_SHMEM='true',
        SOURCE_DATE_EPOCH='0',LC_ALL='C')
    subprocess.run(['make','-C',str(src),'-j2','GIT=true'],env=env,check=True)
    TARGET.mkdir(exist_ok=True,parents=True)
    files={}
    for name,original in [('libproot.so','proot'),('libproot-loader.so','loader/loader')]:
        path=src/original
        subprocess.run([str(tools/'llvm-strip'),'--strip-debug',path],check=True)
        binary=path.read_bytes()
        if bytes(work) in binary:raise ValueError('Local build path in output')
        text=subprocess.check_output(['readelf','-hldW',str(path)],text=True)
        align=[int(row.split()[-1],16) for row in text.splitlines() if row.strip().startswith('LOAD ')]
        if 'AArch64' not in text or not align or min(align)<16384:raise ValueError('Incorrect segments '+repr(align))
        if original=='proot' and ('[libtalloc.so]' not in text or '[libandroid-shmem.so]' not in text):
            raise ValueError('Incorrect shared objects')
        (TARGET/name).write_bytes(binary)
        files[name]=dict(sha256=sha(binary),bytes=len(binary),segments=align)
    return files

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('--inputs',type=Path,default=ROOT/'.research/build/proot-deps')
    p.add_argument('--install',action='store_true',help='Stage the verified executables in the Android project')
    a=p.parse_args()
    ndk=Path(os.environ['ANDROID_HOME'])/'ndk'/LOCK['ndk']
    if not ndk.is_dir():raise ValueError('Install NDK '+LOCK['ndk'])
    with tempfile.TemporaryDirectory() as t:files=build(get(a.inputs),Path(t),ndk)
    if a.install:
        for name in files:
            staged=JNI/(name+'.new')
            shutil.copyfile(TARGET/name,staged)
            os.replace(staged,JNI/name)
    print(json.dumps(dict(proot=LOCK['revision'],ndk=LOCK['ndk'],installed=a.install,artifacts=files)))
