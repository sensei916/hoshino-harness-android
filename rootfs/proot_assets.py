"""Pinned 16 KiB PRoot variant. Build 296 remains an immutable restoration input."""
from pathlib import Path
import hashlib,os,tempfile,shutil

ROOT=Path(__file__).resolve().parents[1]
PINS={
 'libproot.so':'f43e6fa860b910f68dce2701cd54352c49f084a771397ca2fe209c16186a5541',
 'libproot-loader.so':'f24ca6b1833b561ab2055fd09ec121d099c1135405afc60394a27548806a0ddb',
}
BASE={
 'libproot.so':'05a07e5d237f46747e3b584346e6e10779753fd2bbf654893375b03da0828b91',
 'libproot-loader.so':'a5593849a2c44c806672e305b039f16c46225190f3bcf0e08bcf3c56986d0286',
}
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()

def stage(dest=ROOT):
    src=ROOT/'vendor/proot/arm64-v8a'
    folder=dest/'app/src/main/jniLibs/arm64-v8a'
    backup=dest/'.research/arm/jni296'
    for p in [folder,backup]:
        if p.resolve()!=p:raise ValueError('Unexpected symlink in PRoot output path')
        p.mkdir(parents=True,exist_ok=True)
    for name,want in PINS.items():
        if (src/name).is_symlink() or digest(src/name)!=want:raise ValueError('Unexpected PRoot '+name)
        target=folder/name
        if target.is_symlink():raise ValueError('Unexpected JNI link')
        if target.is_file() and digest(target)==BASE[name]:
            if (backup/name).is_symlink():raise ValueError('Unexpected backup link')
            shutil.copyfile(target,backup/name)
        elif target.is_file() and digest(target)!=want:
            raise ValueError('Local JNI file has unrecognized contents: '+name)
        if target.is_file() and digest(target)==want:continue
        with tempfile.TemporaryDirectory(dir=folder) as temp:
            p=Path(temp)/name
            shutil.copyfile(src/name,p)
            if digest(p)!=want:raise ValueError('Copy mismatch')
            os.replace(p,target)
    print('Staged ARM64 PRoot + loader, 16 KiB pages')
if __name__=='__main__':stage()
