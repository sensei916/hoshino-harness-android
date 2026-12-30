"""Pack or restore the reproducibility inputs without exporting Gradle homes, npm caches or signing keys."""
from pathlib import Path
import argparse, hashlib, json, lzma, os, shutil, tempfile, zipfile
from alpine_lock import ROOT, LOCK, digest, download

BINARY=ROOT/'dist/delivery/Hoshino-Harness-M4-Rebuild-ARM64.zip'
SOURCES=ROOT/'dist/delivery/Hoshino-Harness-M4-Media-Sources.zip'
FONT='b76b0433203017ca80401b2ee0dd69350349871c4b19d504c34dbdd80541690a'
TAR='0817788caf2446d771fe2f0538229549fb7f735b4ab15d0dc07cc9abf34efb42'
TXZ='.research/arm/arm64-v8a-296.txz'
OCR='https://huggingface.co/SWHL/RapidOCR/resolve/1cfba2e90fc938db55889873735088de210cc173/PP-OCRv4/'
MODELS={
    'ch_PP-OCRv4_det_infer.onnx':'d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9',
    'ch_PP-OCRv4_rec_infer.onnx':'48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b',
}
MEDIA={
    '.research/build/ffmpeg-7.1.3.tar.xz':'f0bf043299db9e3caacb435a712fc541fbb07df613c4b893e8b77e67baf3adbe',
    '.research/build/openh264-2.6.0.tar.gz':'558544ad358283a7ab2930d69a9ceddf913f4a51ee9bf1bfb9e377322af81a69',
    '.research/build/zlib-1.3.1.tar.gz':'9a93b2b7dfdac77ceba5a558a580e74667dd6fede4585b91eefb60f03b72df23',
}
def binary():
    rows={
        TXZ:'fca296667d2f1556db9cc08f878698bfc17dfb00801d49ed3b743d148e7c916c',
        '.research/runtime/codex-arm64.tgz':'c023b0091a4ecbd300f3dccdda38c65b325149569afd3b23878a151ee6372c12',
        '.research/build/media/bin/ffmpeg':'56e0fc30b7c0c0f0dd27e15bcfacf8fca78b4bc9631a3a9aaa3e6cc278f2c898',
        '.research/build/media/bin/ffprobe':'2c44b8ca9182835771c8239c65c12c90b0a9589c377c630f9d449148ccfea373',
        '.research/build/NotoSansCJK-Regular.ttc':FONT,
        '.research/build/trimesh.whl':'157a7a72b69928e3664e308635e9ab70cd494fa49d6dbaab8882b6d1e65a7ae4',
    }
    for name,sha in MODELS.items():rows['app/src/main/assets/ocr/'+name]=sha
    for name,sha in {
        'libandroid-shmem.so':'84475798e07c8174dbbfaec70a827fdb02f19ffa69a589380c13e7507fd0e731',
        'libproot-loader.so':'a5593849a2c44c806672e305b039f16c46225190f3bcf0e08bcf3c56986d0286',
        'libproot.so':'05a07e5d237f46747e3b584346e6e10779753fd2bbf654893375b03da0828b91',
        'libtalloc.so':'742b438c4d09e276985a61d44164c9de207b6d8cc268f3018cb3001961bcb309',
    }.items():rows['app/src/main/jniLibs/arm64-v8a/'+name]=sha
    for pkg in json.loads(LOCK.read_bytes()):
        if not pkg['buildOnly']:
            leaf=pkg['url'].split('/')[-1]
            assert Path(leaf).name==leaf and leaf.endswith('.apk')
            rows['.research/apk/aarch64/'+leaf]=pkg['sha256']
    return rows

def font_path():
    fallback=ROOT/'.research/build/NotoSansCJK-Regular.ttc'
    return Path(os.environ.get('NOTO_CJK_TTC',fallback if fallback.exists() else
                               '/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc'))

def stage_ocr():
    for name,sha in MODELS.items():
        download(OCR+name,ROOT/'app/src/main/assets/ocr'/name,sha)

def manifest(rows):
    return ''.join(h+'  '+k+'\n' for k,h in sorted(rows.items())).encode()

def pack(file,rows,base=None):
    file.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=file.parent) as d:
        temp=Path(d)/'output.zip'
        with zipfile.ZipFile(temp,'w',allowZip64=True) as out:
            for name,want in sorted(rows.items()):
                src=ROOT/name
                if name==TXZ and base:src=base
                if name.endswith('.ttc'):src=font_path()
                if src.name in ('libproot.so','libproot-loader.so') and digest(src)!=want:
                    src=ROOT/'.research/arm/jni296'/src.name
                if src.is_symlink() or digest(src)!=want:raise ValueError('Input fingerprint: '+name)
                info=zipfile.ZipInfo(name,(2026,1,1,0,0,0))
                info.external_attr=0o100644<<16
                if src.suffix in ('.so','.onnx','.ttc',''):info.compress_type=zipfile.ZIP_DEFLATED
                with src.open('rb') as data,out.open(info,'w') as target:shutil.copyfileobj(data,target,1024**2)
            out.writestr('SHA256SUMS.txt',manifest(rows))
        verify(temp,rows)
        os.replace(temp,file)
    print(json.dumps({'name':file.name,'files':len(rows),'bytes':file.stat().st_size,'sha256':digest(file)}),flush=True)

def verify(file,rows):
    with zipfile.ZipFile(file) as z:
        names=z.namelist()
        if len(set(names))!=len(names) or set(names)!=(set(rows)|{'SHA256SUMS.txt'}):
            raise ValueError('Archive content differs from allowlist')
        if z.getinfo('SHA256SUMS.txt').file_size>256*1024 or z.read('SHA256SUMS.txt')!=manifest(rows):
            raise ValueError('Unexpected checksums')
        if sum(i.file_size for i in z.infolist())>600*1024**2:raise ValueError('Unexpected input size')
        for name,want in rows.items():
            with z.open(name) as data:
                if hashlib.file_digest(data,'sha256').hexdigest()!=want:raise ValueError(name)

def place(src,out,want,mode):
    if out.is_symlink():raise ValueError('Unexpected link: '+out.name)
    if out.exists():
        if digest(out)!=want:raise ValueError('Existing file differs: '+out.name)
        return
    out.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent) as d:
        temp=Path(d)/'item'
        with temp.open('wb') as f:shutil.copyfileobj(src,f,1024**2)
        if digest(temp)!=want:raise ValueError('Bad hash during restore')
        temp.chmod(mode)
        os.replace(temp,out)

def restore(file,rows,dest):
    verify(file,rows)
    with zipfile.ZipFile(file) as z:
        for name,want in rows.items():
            out=dest/name
            if out.resolve()!=out:raise ValueError('Unexpected link in path: '+name)
            with z.open(name) as data:place(data,out,want,0o755 if '/bin/' in name else 0o644)
    if TXZ in rows:
        with lzma.open(dest/TXZ) as raw:place(raw,dest/'.research/arm/base.tar',TAR,0o644)
        from proot_assets import stage
        stage(dest)
        license=ROOT/'rootfs/proot-COPYING'
        with license.open('rb') as stream:
            place(stream,dest/'app/src/main/assets/licenses/arm64-v8a/proot-COPYING',digest(license),0o644)
    print('Restored and verified',len(rows),'inputs')

if __name__=='__main__':
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('action',choices=['pack','verify','restore'])
    ap.add_argument('--binary',type=Path,default=BINARY)
    ap.add_argument('--base-txz',type=Path)
    ap.add_argument('--media-sources',type=Path,default=SOURCES)
    ap.add_argument('--dest',type=Path,default=ROOT)
    ap.add_argument('--only',choices=['binary','media'])
    args=ap.parse_args()
    for label,file,rows in [('media',args.media_sources,MEDIA),('binary',args.binary,binary())]:
        if args.only and label!=args.only:continue
        if args.action=='pack':pack(file,rows,args.base_txz)
        if args.action=='verify':
            verify(file,rows)
            print('Verified',len(rows),'inputs in',file.name)
        if args.action=='restore':restore(file,rows,args.dest.resolve())
