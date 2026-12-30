#!/usr/bin/env python3
"""Stage the pinned Apache-2.0 Mandarin command model. Fetching is a build operation only."""
import argparse,hashlib,os,tempfile
from pathlib import Path
from urllib.request import Request,urlopen

BASE=Path(__file__).resolve().parents[1]
REPO='csukuangfj/sherpa-onnx-zipformer-ctc-small-zh-int8-2025-07-16'
COMMIT='220fccc064f49a904d0db9500e4d7e50a9da2490'
FILES={'model.int8.onnx':(62666860,'32e5f17cc9a77d480f8d94bda97b7cc7a40965b6651b35385813f561a74129c8'),
       'tokens.txt':(13366,'6fed8c6c248516f38e7faa19404b57413e8ce259f1cbc1fa4aebc86eac32fdfd')}

def valid(p,k):
    if not p.is_file() or p.is_symlink() or p.stat().st_size!=FILES[k][0]:return False
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()==FILES[k][1]

def stage(root=BASE,source=None,fetch=False):
    destination=root/'app/src/main/assets/voice'
    destination.mkdir(parents=True,exist_ok=True)
    if destination.resolve()!=destination:raise ValueError('Voice assets path may not be a symlink')
    for k,(length,sha) in FILES.items():
        path=destination/k
        if not valid(path,k):
            if source and valid(source/k,k):
                inp=(source/k).open('rb')
            elif fetch:
                url='https://huggingface.co/'+REPO+'/resolve/'+COMMIT+'/'+k
                inp=urlopen(Request(url,headers={'User-Agent':'Harness-offline-build/0.4'}),timeout=240)
            else:raise ValueError('Missing verified voice asset: '+k)
            with inp,tempfile.TemporaryDirectory(dir=destination) as d:
                part=Path(d)/k
                with part.open('wb') as out:
                    while chunk:=inp.read(131072):
                        out.write(chunk)
                        if out.tell()>length:raise ValueError('Voice asset too large')
                if not valid(part,k):raise ValueError('Voice asset checksum mismatch: '+k)
                os.replace(part,path)
        print('voice',k,length,sha)

if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--source',type=Path)
    parser.add_argument('--fetch',action='store_true')
    args=parser.parse_args()
    stage(BASE,args.source,args.fetch)
