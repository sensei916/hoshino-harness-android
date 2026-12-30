"""Re-verify the unmodified inputs without writing any archive member to disk."""
from pathlib import Path, PurePosixPath
from zipfile import ZipFile
import argparse, hashlib, json, stat, subprocess, io, re
from evidence import save, CHECKS, ROOT, digest

APK='harness-skydive/kernel-impl/Hoshino-Harness-296-arm64-v8a.apk'
ORIGINAL='6189d0fefa988eb5153bbd5557e68c4d06754ff2d482bbf2209f285fae3c4502'
BASELINE='d4c73e4060e50cc6966d37309076415138db65c3'


def require(ok, reason):
    if not ok:raise ValueError(reason)


def validate(z):
    seen=set()
    for e in z.infolist():
        f=PurePosixPath(e.filename)
        require(not f.is_absolute() and '..' not in f.parts and '\\' not in e.filename and
                not stat.S_ISLNK(e.external_attr >> 16) and not e.flag_bits & 1 and
                str(f) not in seen and not re.match(r'^[A-Za-z]:',e.filename), 'Unsafe input')
        seen.add(str(f))
    require(sum(i.file_size for i in z.infolist())<2_500_000_000, 'Unexpected size')
    require(z.testzip() is None,'CRC error')
    return dict(entries=len(seen),crc='PASS',paths='PASS')


def inspect(path):
    with ZipFile(path) as z:
        rec=validate(z)
        with z.open(APK) as f:sha=hashlib.file_digest(f,'sha256').hexdigest()
    return dict(**rec,file=path.name,bytes=path.stat().st_size,sha256=digest(path),apkSha256=sha)


def main(w):
    full=w/'full'
    hasher=hashlib.sha256()
    pieces=[]
    for suffix in 'abcde':
        p=full/('harness-part-a'+suffix)
        pieces.append(dict(file=p.name,bytes=p.stat().st_size,sha256=digest(p)))
        with p.open('rb') as f:
            while chunk:=f.read(4*1024**2):hasher.update(chunk)
    large=inspect(full/'harness-full.zip')
    original=inspect(w/'harness296.zip')
    require(large['sha256']==hasher.hexdigest(),'Volumes differ')
    copy=w/'baseline'/APK
    require(digest(copy)==large['apkSha256']==original['apkSha256']==digest(full/'extracted'/APK), 'Build 296 differs')
    cert=subprocess.check_output(['apksigner','verify','--verbose','--print-certs',str(copy)],text=True)
    signing=re.search(r'certificate SHA-256 digest:\s*([a-fA-F0-9]+)',cert).group(1).lower()
    require(signing==ORIGINAL,'Original signing fingerprint')
    version=subprocess.check_output(['aapt','dump','badging',str(copy)],text=True).splitlines()[0]
    require("versionCode='296'" in version,'Unexpected baseline')
    with ZipFile(copy) as apk:
        source=apk.read('assets/harness-source.zip')
    with ZipFile(io.BytesIO(source)) as z:
        meta=validate(z)
        marker='.hoshino-source-manifest.json'
        files=json.loads(z.read(marker))
        require(len(files)==len(set(files)) and set(z.namelist())==set(files)|{marker},'Manifest mismatch')
        rows=subprocess.check_output(['git','ls-tree','-rz',BASELINE],cwd=ROOT).decode().strip('\0').split('\0')
        tree={r.split('\t')[1]:r.split('\t')[0].split()[-1] for r in rows}
        changed=[]
        endings=[]
        for name in files:
            raw=z.read(name)
            obj=hashlib.sha1(b'blob '+str(len(raw)).encode()+b'\0'+raw).hexdigest()
            if tree.get(name)==obj:continue
            if name=='gradlew.bat' and raw.replace(b'\r\n',b'\n')==subprocess.check_output(['git','show',BASELINE+':'+name],cwd=ROOT):
                endings.append(name)
            else:changed.append(name)
        meta.update(sha256=hashlib.sha256(source).hexdigest(),files=len(files),manifest='PASS',
                    gitBaseline=BASELINE,identicalGitBlobs=len(files)-len(changed)-len(endings),gitCrlfNormalization=endings,gitDifferences=changed)
        require(not changed,'Unexpected difference in baseline git tree')
    result=dict(volumes=pieces,merged=large,single=original,identicalApks=True,build=version,
                originalCertificate=signing,source=meta)
    save(CHECKS/'evidence/input.json',result)
    print(large,original)
    print('Input manifest',meta['files'],'local git identical files',meta['identicalGitBlobs'],'differences',len(changed))
    if changed:print(changed[:10])


if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--input-root',type=Path,required=True)
    main(ap.parse_args().input_root.resolve())
