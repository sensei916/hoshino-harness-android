#!/usr/bin/env python3
"""Emit a component and license inventory from the selected deployment, not the dev dependency tree."""
import argparse,hashlib,json,tarfile
from collections import Counter
from pathlib import Path
ROOT=Path(__file__).resolve().parents[2]
PREFIX='opt/hoshino/node-host/'
def sha(x):return hashlib.sha256(x).hexdigest()
def read(path):return json.loads(path.read_bytes())
def get_inputs(p):
    selection='opt/hoshino/runtime-selection.json'
    if p.is_dir():
        runtime=read(p/selection)
        return runtime,{name:(p/PREFIX/name/'package.json').read_bytes() for name in runtime['packages']}
    with tarfile.open(p,'r|xz') as z:
        runtime=None
        records={}
        for member in z:
            n=member.name.removeprefix('./')
            if not member.isfile():continue
            if n==selection:runtime=json.load(z.extractfile(member))
            if n.startswith(PREFIX+'node_modules/') and n.endswith('/package.json'):
                key=n[len(PREFIX):-len('/package.json')]
                records[key]=z.extractfile(member).read()
    if not runtime:raise ValueError('No selection manifest')
    return runtime,records

def report(p):
    runtime,records=get_inputs(p)
    lock=read(ROOT/'node-host/package-lock.json')['packages']
    npm=[]
    for name,release in sorted(runtime['packages'].items()):
        raw=records[name];data=json.loads(raw)
        if data['version']!=release or release!=lock[name]['version']:raise ValueError(name)
        s=lock[name].get('integrity','')
        if not s.startswith('sha512-'):raise ValueError('No SRI for '+name)
        npm.append({'location':name,'name':data['name'],'version':release,'license':data.get('license','NOASSERTION'),
            'npmIntegrity':s,'packageMetadataSha256':sha(raw)})
    osdeps=[{k:x[k] for k in ('package','version','license','sha256','url')} for x in
            read(ROOT/'rootfs/workstation-apk-lock.json') if not x['buildOnly']]
    return {'format':1,'scope':'Selected npm manifests and pinned Alpine packages in the workstation overlay. '
            'Inherited filesystem, native programs and media licenses are documented separately in THIRD_PARTY.md.',
            'versions':{k:runtime[k] for k in ('codexVersion','dshVersion','codexSha256')},
            'counts':{'npm':len(npm),'alpine':len(osdeps)},
            'npmLicenseDeclarations':dict(sorted(Counter(x['license'] for x in npm).items())),
            'npm':npm,'alpine':osdeps}
if __name__=='__main__':
    cli=argparse.ArgumentParser()
    cli.add_argument('image',type=Path,help='Rootfs folder or packaged .txz')
    cli.add_argument('--check',action='store_true')
    cli.add_argument('--output',type=Path,default=ROOT/'licenses/m4/runtime-index.json')
    args=cli.parse_args()
    data=report(args.image)
    raw=(json.dumps(data,ensure_ascii=False,indent=2)+'\n').encode()
    if args.check:
        if args.output.read_bytes()!=raw:raise ValueError('Inventory differs in final runtime')
    else:args.output.write_bytes(raw)
    print(json.dumps({'sha256':sha(raw),'mode':'verify' if args.check else 'generate',
        'counts':data['counts'],'npmLicenseDeclarations':data['npmLicenseDeclarations']}))
