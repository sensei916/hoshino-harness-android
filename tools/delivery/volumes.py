"""Split at fixed byte offsets for Drive and verify the full byte stream before publishing."""
import argparse, hashlib, json, os, re, shutil, tempfile
from pathlib import Path

MIB=1024*1024
def digest(path):
    with path.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()

def split(src,out,size):
    if not src.is_file() or src.is_symlink() or not re.fullmatch(r'[0-9A-Za-z_.-]+',src.name):
        raise ValueError('Supply one regular release file with an ASCII leaf name.')
    if not 1<=size<=96:raise ValueError('Expected 1 to 96 MiB')
    out.mkdir(parents=True,exist_ok=True)
    data={'file':src.name,'bytes':src.stat().st_size,'sha256':digest(src),'parts':[]}
    with src.open('rb') as source:
        index=0
        while source.tell()<data['bytes']:
            index+=1
            target=out/(src.name+'.'+str(index).zfill(3))
            remaining=size*MIB
            sha=hashlib.sha256()
            with tempfile.TemporaryDirectory(dir=out) as work:
                tmp=Path(work)/'part'
                with tmp.open('wb') as f:
                    while remaining:
                        chunk=source.read(min(remaining,MIB))
                        if not chunk:break
                        sha.update(chunk)
                        f.write(chunk)
                        remaining-=len(chunk)
                if target.exists() and digest(target)!=sha.hexdigest():raise FileExistsError(target.name)
                os.replace(tmp,target)
            data['parts'].append({'file':target.name,'bytes':target.stat().st_size,'sha256':sha.hexdigest()})
    if len(data['parts'])<2:raise ValueError('Use the whole file for a single volume')
    verified=hashlib.sha256()
    for row in data['parts']:
        path=out/row['file']
        if path.stat().st_size!=row['bytes'] or digest(path)!=row['sha256']:raise IOError(path.name)
        with path.open('rb') as f:
            while chunk:=f.read(MIB):verified.update(chunk)
    if verified.hexdigest()!=data['sha256']:raise IOError('Reassembled content mismatch')
    (out/'parts.json').write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps(data))
    return data

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('file',type=Path)
    parser.add_argument('folder',type=Path)
    parser.add_argument('--mib',type=int,default=96)
    a=parser.parse_args()
    split(a.file,a.folder,a.mib)
