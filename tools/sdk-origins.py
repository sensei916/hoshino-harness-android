"""Locate raw hard-gate references in unmodified Android build artifacts."""
import hashlib
import io
import json
from pathlib import Path
import zipfile
import os
import argparse
import sys

NAMESPACES=[b'com.google.android.gms',b'com.google.firebase',b'com.google.mlkit']
def search(z,origin):
    for info in z.infolist():
        if info.filename=='classes.jar':
            with zipfile.ZipFile(io.BytesIO(z.read(info))) as child:yield from search(child,origin)
        elif info.filename.endswith('.class'):
            content=z.read(info)
            for prefix in NAMESPACES:
                for item in (prefix,prefix.replace(b'.',b'/')):
                    if item in content:
                        i=content.index(item)
                        j=i
                        while j<len(content) and content[j] in b'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_./$':j+=1
                        yield dict(artifact=origin.name,sha256=hashlib.sha256(origin.read_bytes()).hexdigest(),
                                   sourceClass=info.filename,reference=content[i:j].decode())

def main():
    p=argparse.ArgumentParser()
    p.add_argument('artifacts',type=Path,help='JSON list of resolved APK runtime libraries')
    a=p.parse_args()
    origins=[]
    names=[]
    checksums={}
    for name in sorted(json.loads(a.artifacts.read_bytes())):
        origin=Path(name)
        if not origin.name.endswith(('.jar','.aar')):continue
        names.append(origin.name)
        with origin.open('rb') as fh:
            digest=hashlib.file_digest(fh,'sha256').hexdigest()
        if origin.name in checksums and checksums[origin.name]!=digest:raise ValueError('Conflicting artifacts: '+origin.name)
        checksums[origin.name]=digest
        with zipfile.ZipFile(origin) as z:origins.extend(search(z,origin))
    print(json.dumps({'artifacts':names,'sha256':checksums,'references':origins,'status':'FAIL' if origins or not names else 'PASS'},indent=2))
if __name__=='__main__':main()
