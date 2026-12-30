#!/usr/bin/env python3
"""Fail when Android binaries refer to the SDK namespaces in the release specification.

Count definitions and string/type references separately. This is a package-name gate,
not proof that all third-party packages are open-source or that traffic is absent.
"""
import argparse
import hashlib
import json
import re
from pathlib import Path
import struct
from zipfile import ZipFile

DENIED={'mlkit':'com/google/mlkit','gms':'com/google/android/gms','firebase':'com/google/firebase'}

def u32(blob,pos):
    return struct.unpack_from('<I',blob,pos)[0]

def dex_definitions(blob):
    if not re.match(rb'dex\n0[34][0-9]\x00',blob[:8]):raise ValueError("Invalid dex")
    nstr,strings,ntyp,types=struct.unpack_from('<4I',blob,56)
    count,offset=struct.unpack_from('<2I',blob,96)
    if u32(blob,32)!=len(blob) or strings+nstr*4>len(blob) or types+ntyp*4>len(blob) or offset+count*32>len(blob):
        raise ValueError("Bad dex lengths")
    for i in range(count):
        index=u32(blob,offset+32*i)
        if index>=ntyp:raise ValueError("Bad dex class type")
        sid=u32(blob,types+4*index)
        if sid>=nstr:raise ValueError("Bad dex type name")
        p=u32(blob,strings+4*sid)
        for size in range(5):
            if blob[p+size]<128:
                p+=size+1
                break
        else:raise ValueError('Bad string length')
        yield blob[p:blob.index(b'\x00',p)]

def detect(blob):
    found={}
    for name,prefix in DENIED.items():
        count=0
        for namespace in [prefix,prefix.replace('/','.')]:
            for codec in ('ascii','utf-16le'):
                count+=blob.count(namespace.encode(codec))
        if count:found[name]=count
    return found

def scan(apk):
    hits=[]
    definitions={name:0 for name in DENIED}
    counts=dict(dex=0,classes=0,native=0,manifest=0,zipPaths=0)
    with ZipFile(apk) as archive:
        names=archive.namelist()
        if len(names)!=len(set(names)):raise ValueError("Duplicated APK member")
        if not {'AndroidManifest.xml','classes.dex'}<=set(names):raise ValueError("Missing APK entry point")
        for member in names:
            counts['zipPaths']+=1
            found=detect(member.encode())
            if found:hits.append({'entry':member,'source':'path','matches':found})
            if member.endswith('.dex'):
                blob=archive.read(member)
                counts['dex']+=1
                for cls in dex_definitions(blob):
                    counts['classes']+=1
                    for key,pattern in DENIED.items():
                        if cls.startswith(('L'+pattern+'/').encode()):definitions[key]+=1
            elif member=='AndroidManifest.xml':
                counts['manifest']+=1
                blob=archive.read(member)
            elif member.endswith('.so'):
                counts['native']+=1
                blob=archive.read(member)
            elif member=='resources.arsc' or member.startswith('res/') and member.endswith('.xml'):
                blob=archive.read(member)
            else:continue
            found=detect(blob)
            if found:hits.append({'entry':member,'source':'binary','matches':found})
    with apk.open('rb') as stream:sha=hashlib.file_digest(stream,'sha256').hexdigest()
    return dict(status='FAIL' if hits or any(definitions.values()) else 'PASS',
                scope='DEX classes & references; APK paths; resources; binary manifest; native Android libraries',
                exclusions='No obfuscation inference, remote traffic or full license audit. Source archives and Linux rootfs excluded.',
                apk=apk.name,sha256=sha,patterns=DENIED,checked=counts,definitions=definitions,hits=hits)

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('apk',type=Path)
    p.add_argument('--json',type=Path)
    a=p.parse_args()
    report=scan(a.apk)
    output=json.dumps(report,ensure_ascii=False,indent=2)
    print(output)
    if a.json:a.json.write_text(output+'\n')
    raise SystemExit(report['status']!='PASS')
