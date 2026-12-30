"""Reconcile the immutable npm archives with the actual runtime, including transitive DSH modules."""
import argparse, base64, concurrent.futures, hashlib, json, os, re, subprocess, tarfile
from pathlib import Path, PurePosixPath
from alpine_lock import ROOT, download

HOST=ROOT/'node-host'
PACKAGE_ROOT='opt/hoshino/node-host'
OMIT_DIRS={'.git','node_modules','prebuilds','test','tests','__tests__','examples','glibc','linux_arm64'}
OMIT_EXT=('.map','.d.ts','.d.cts','.d.mts','.dll','.dylib')

def omitted(path):
    p=PurePosixPath(path)
    return bool(set(p.parts)&OMIT_DIRS) or p.name.endswith(OMIT_EXT)

def archive_for(cache, row):
    url=row['resolved']
    if not re.fullmatch(r'https://registry\.npmjs\.org/@(?:deepseek-ai|earendil-works)/[a-z0-9_.-]+/-/[A-Za-z0-9_.+-]+\.tgz',url):
        raise ValueError('Unexpected upstream source')
    algorithm,signature=row['integrity'].split('-',1)
    if algorithm!='sha512':raise ValueError('Expected npm SHA-512')
    digest=base64.b64decode(signature,validate=True)
    name=digest.hex()
    path=cache/'_cacache'/'content-v2'/'sha512'/name[:2]/name[2:4]/name[4:]
    if not path.is_file():
        path=download(url,ROOT/'.research/upstream'/(name+'.tgz'))
    with path.open('rb') as f:
        if hashlib.file_digest(f,'sha512').digest()!=digest:raise ValueError('npm SRI mismatch for '+url)
    return path

def audit_package(target, cache, key, row):
    archive=archive_for(cache,row)
    expected={}
    excluded=0
    with tarfile.open(archive,'r:gz') as source:
        for item in source:
            if item.isdir():continue
            p=PurePosixPath(item.name)
            if not item.isfile() or not p.parts or p.parts[0]!='package' or '..' in p.parts:
                raise ValueError('Unexpected archive member for '+key)
            sub=p.relative_to('package').as_posix()
            if omitted(sub):
                excluded+=1
                continue
            if sub in expected:raise ValueError('Duplicate path in '+key)
            with source.extractfile(item) as f:expected[sub]=hashlib.file_digest(f,'sha256').hexdigest()
    actual={}
    root=target/key
    for folder,dirs,files in os.walk(root):
        if 'node_modules' in dirs:dirs.remove('node_modules')
        for name in [*dirs,*files]:
            if (Path(folder)/name).is_symlink():raise ValueError('Unexpected link in '+key)
        for name in files:
            path=Path(folder)/name
            with path.open('rb') as f:actual[path.relative_to(root).as_posix()]=hashlib.file_digest(f,'sha256').hexdigest()
    if not actual or expected!=actual:
        diff=[k for k in sorted(set(expected)|set(actual)) if expected.get(k)!=actual.get(k)]
        raise ValueError('Byte difference for '+key+' '+str(diff[:6]))
    h=hashlib.sha256(json.dumps(actual,sort_keys=True,separators=(',',':')).encode()).hexdigest()
    return {'name':key.split('node_modules/')[-1],'version':row['version'],'integrity':row['integrity'],
            'deployedFiles':len(actual),'excludedFiles':excluded,'treeSha256':h}

def audit(dest, chosen=None):
    lock=json.loads((HOST/'package-lock.json').read_bytes())['packages']
    if chosen is None:chosen=json.loads((dest/'opt/hoshino/runtime-selection.json').read_bytes())['packages']
    keys=sorted(k for k in chosen if k.split('node_modules/')[-1].startswith(('@deepseek-ai/','@earendil-works/')))
    if chosen.get('node_modules/@deepseek-ai/dsh')!='0.4.0-rc.1':raise ValueError('Incorrect DSH')
    cache=Path(subprocess.check_output(['npm','config','get','cache'],cwd=HOST,text=True).strip())
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        packages=list(pool.map(lambda k:audit_package(dest/PACKAGE_ROOT,cache,k,lock[k]),keys))
    summary={'algorithm':'npm SRI SHA-512 + SHA-256 per deployed file','verified':True,
             'archives':len(packages),'deployedFiles':sum(r['deployedFiles'] for r in packages),
             'omittedFiles':sum(r['excludedFiles'] for r in packages),
             'excludedDirs':sorted(OMIT_DIRS),'excludedSuffixes':list(OMIT_EXT)}
    print(json.dumps({k:v for k,v in summary.items() if not k.startswith('excluded')}),flush=True)
    return {**summary,'packages':packages}

if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--stage',type=Path)
    ap.add_argument('--out',type=Path,default=ROOT/'dist/checks/upstream.json')
    args=ap.parse_args()
    source=args.stage or Path((ROOT/'.research/arm/last-stage.txt').read_text().strip())
    result=audit(source)
    args.out.parent.mkdir(parents=True,exist_ok=True)
    args.out.write_text(json.dumps(result,indent=2)+'\n')
