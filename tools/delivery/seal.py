#!/usr/bin/env python3
"""Produce a portable source tree, standalone evidence and a private handoff. Never package the build caches."""
import hashlib
import io
import json
import os
import re
import shutil
import stat
import subprocess
import tempfile
from pathlib import Path,PurePosixPath
from zipfile import ZipFile,ZipInfo,ZIP_DEFLATED,ZIP_STORED
from evidence import ROOT,CHECKS,RECORD,UNSAFE,PRIVATE,digest,scrub,check_sources

OUT=ROOT/'dist/delivery'
MEDIA='Hoshino-Harness-M4-Promo'
BASE='Hoshino-Harness-M4'
SOURCE=ROOT/'app/src/main/assets/harness-source.zip'
EPOCH=(2026,12,29,0,0,0)
BINARY={'.zip','.apk','.jpg','.png','.mp4','.m4a','.xz','.gz','.tgz','.glb','.onnx','.jar','.aar','.so','.wasm'}


def guard(v,msg):
    if not v:raise ValueError(msg)


def name_ok(name):
    p=PurePosixPath(name)
    guard(not p.is_absolute() and len(p.parts)>0 and '..' not in p.parts and
          '\\' not in name and p.as_posix()==name and ':' not in name and not UNSAFE.search(p.name) and
          not any(k in {'.git','.research','.gradle','node_modules','.android','.codex','.ssh','.idea'} for k in p.parts),
          'Excluded path: '+name)


def confirm_public_sources():
    audit=check_sources()
    guard(not audit['requiresReview'] and not audit['packagingOversize'],'Unreviewed source entry')
    guard(not subprocess.check_output(['git','status','--porcelain','--untracked-files=no'],cwd=ROOT),'Dirty files')
    with ZipFile(SOURCE) as z:
        guard(z.testzip() is None,'Source CRC')
        names=json.loads(z.read('.hoshino-source-manifest.json'))
        guard(len(names)==len(set(names))==len(z.infolist())-1,'Source inventory')
        for f in names:
            name_ok(f)
            guard((ROOT/f).read_bytes()==z.read(f),'Source differs from APK '+f)
        marker='.hoshino-source-manifest.json'
        tracked=set(subprocess.check_output(['git','ls-files','-z'],cwd=ROOT).decode().rstrip('\0').split('\0'))
        guard(set(names)|{marker}==tracked,'Incomplete export relative to tracked files')
        guard(z.read(marker)==(ROOT/marker).read_bytes(),'Export inventory differs')
        guard(all(n in names for n in ['gradlew','node-host/package-lock.json','tools/delivery/seal.py',
              'tools/promo-video/build-promo.mjs','plugins/hoshino-codex-native/app-server.ts']),'Source omission')
        return names


class Package:
    def __init__(self,path):
        self.path=path
        self.tmp=tempfile.TemporaryDirectory(dir=path.parent)
        self.output=Path(self.tmp.name)/'release.zip'
        self.z=ZipFile(self.output,'w',allowZip64=True,compression=ZIP_DEFLATED,compresslevel=5)
        self.sums={}

    def put(self,name,item,executable=False,screen=False):
        name_ok(name)
        guard(name not in self.sums,'Duplicate member '+name)
        suffix=PurePosixPath(name).suffix.lower()
        if isinstance(item,Path):
            guard(item.is_file() and not item.is_symlink(),'Not regular '+name)
            if screen and suffix not in BINARY:
                raw=item.read_text()
                guard('/workspace/scratch/' not in raw and '/home/agent/' not in raw and not PRIVATE.search(raw),
                      'Review required before packaging '+name)
            size=item.stat().st_size
            src=item.open('rb')
        else:
            raw=item if isinstance(item,bytes) else item.encode()
            size=len(raw);src=io.BytesIO(raw)
        info=ZipInfo(name,date_time=EPOCH)
        info.file_size=size
        info.compress_type=ZIP_STORED if suffix in BINARY else ZIP_DEFLATED
        info.external_attr=(stat.S_IFREG|(0o755 if executable else 0o644))<<16
        info.create_system=3
        h=hashlib.sha256()
        with src,self.z.open(info,'w') as dest:
            while chunk:=src.read(1024**2):
                h.update(chunk);dest.write(chunk)
        self.sums[name]=h.hexdigest()

    def seal(self):
        checksum=''.join(self.sums[name]+'  '+name+'\n' for name in sorted(self.sums))
        self.put('CHECKSUMS-INTERNAL.txt',checksum)
        self.z.close()
        with ZipFile(self.output) as z:
            guard(len(z.namelist())==len(self.sums),'Changed output list')
            for name,expected in self.sums.items():
                with z.open(name) as f:guard(hashlib.file_digest(f,'sha256').hexdigest()==expected,'Changed '+name)
        os.replace(self.output,self.path)
        self.tmp.cleanup()
        print(self.path.name,len(self.sums),'verified entries',self.path.stat().st_size,digest(self.path),flush=True)


def evidence(pkg):
    names=['m4-chat-path.png','upstream.json','android-runtime-scan.json','input-sha256.txt',
           '3d/gyroscope.glb','3d/gyroscope-4view.jpg','audio/voiceover.json','audio/master.json',
           'audio/mix.json','audio/master.m4a','layout/inputs.json']
    for folder in ['evidence','ui','benchmarks','cdp','flight','arm64','apk-coexist','apk-normal','apk-fast','avd']:
        for f in sorted((CHECKS/folder).rglob('*')):
            if not f.is_file():continue
            if f.suffix.lower() in {'.jpg','.png','.json','.log','.mp4','.txt','.webp'}:
                names.append(f.relative_to(CHECKS).as_posix())
    for n in sorted(set(names)):pkg.put('dist/checks/'+n,CHECKS/n,screen=True)
    for f in ['VERIFICATION.json',MEDIA+'.srt','promo-verification.json','promo-storyboard-9grid.jpg',
              'promo-storyboard-16x9-9grid.jpg',MEDIA+'-16x9.ffprobe.json',MEDIA+'-9x16.ffprobe.json']:
        pkg.put('dist/delivery/'+f,OUT/f,screen=True)


def run():
    state=json.loads((OUT/'VERIFICATION.json').read_text())
    guard(state['status'] not in ['PRE_MEDIA','PENDING'] and state['video']['pass'],'Media gates not run')
    guard(state['commit']==subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip(),'Changed revision')
    names=confirm_public_sources()
    for role in ['apk','coexistApk']:
        apk=OUT/state[role]['name']
        guard(digest(apk)==state[role]['sha256'],'Install archive differs')
        with ZipFile(apk) as z,z.open('assets/harness-source.zip') as f:
            guard(hashlib.file_digest(f,'sha256').hexdigest()==digest(SOURCE),'Embedded sources differ')
    for m in state['video']['masters']:
        guard(digest(OUT/m['name'])==m['summary']['sha256'],'Video differs from QA')
    public=OUT/(BASE+'-source.zip')
    shutil.copyfile(SOURCE,public)
    print(public.name,len(names),'tracked source files',digest(public))
    report=Package(OUT/(BASE+'-evidence.zip'))
    evidence(report)
    report.put('README.md',ROOT/'docs/m4.md')
    report.seal()
    handoff=Package(OUT/(BASE+'-handoff.zip'))
    for n in names:
        path=ROOT/n
        handoff.put('harness/'+n,path,executable=bool(path.stat().st_mode&0o111))
    with ZipFile(SOURCE) as embedded:
        handoff.put('harness/.hoshino-source-manifest.json',embedded.read('.hoshino-source-manifest.json'))
    evidence(handoff)
    fast=ROOT/'dist/unsigned/Hoshino-Harness-0.4.0-m4.0-arm64-fast-unsigned.apk'
    guard(state['unsignedFast']['sha256']==digest(fast),'Fast archive changed')
    handoff.put('unsigned/'+fast.name,fast)
    handoff.put('HANDOFF.md',OUT/'HANDOFF.md',screen=True)
    handoff.put('VERIFICATION.json',OUT/'VERIFICATION.json',screen=True)
    handoff.put('STATUS.md',OUT/'STATUS.md',screen=True)
    handoff.put('REBUILD.md',ROOT/'docs/m4.md')
    handoff.put('worker/'+('hoshino-worker-0.4.0-m4.0.tgz'),OUT/'hoshino-worker-0.4.0-m4.0.tgz')
    changes=subprocess.check_output(['git','log','--format=%H %s',state['base']+'..'+state['commit']],cwd=ROOT,text=True)
    handoff.put('CHANGES.txt',scrub(changes))
    handoff.seal()


if __name__=='__main__':run()
