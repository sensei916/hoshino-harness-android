"""Resolve and cache the exact Alpine musl dependency closure used in the mobile workstation."""
import base64, concurrent.futures, hashlib, io, json, re, subprocess, tarfile, zlib
from pathlib import Path
ROOT=Path(__file__).resolve().parents[1]
CACHE=ROOT/'.research/apk'
REMOTE='https://dl-cdn.alpinelinux.org/alpine/v3.23'
LOCK=ROOT/'rootfs/workstation-apk-lock.json'
def digest(p):
    with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def download(url,p,checksum=None):
    p.parent.mkdir(exist_ok=True,parents=True)
    if p.is_file() and (not checksum or digest(p)==checksum): return p
    tmp=p.with_suffix('.download')
    subprocess.run(['curl','-fsSL','--proto','=https','--retry','3','--max-time','240',url,'-o',tmp],check=True)
    if checksum and digest(tmp)!=checksum: raise ValueError('Hash mismatch: '+p.name)
    tmp.replace(p)
    return p

def index(arch):
    pkgs={};aliases={}
    for repo in ['main','community'] if arch=='aarch64' else ['main']:
        src=download(f'{REMOTE}/{repo}/{arch}/APKINDEX.tar.gz',CACHE/f'{repo}-{arch}.tar.gz')
        with tarfile.open(src) as archive:
            for rec in archive.extractfile('APKINDEX').read().decode().split('\n\n'):
                item={ln[0]:ln[2:] for ln in rec.splitlines() if len(ln)>2}
                if 'P' not in item:continue
                item['repo']=repo
                pkgs[item['P']]=item
                for alias in item.get('p','').split():
                    key=alias.split('=')[0]
                    aliases.setdefault(key,item['P'])
    return pkgs,aliases

def resolve(arch):
    pkgs,aliases=index(arch)
    want='nodejs nodejs-dev nodejs-libs'.split()
    if arch=='aarch64':
        want+='ripgrep python3 py3-numpy py3-scipy py3-pillow py3-networkx py3-packaging py3-typing-extensions git curl jq sqlite openssh-client-default zip unzip tree-sitter bash coreutils ca-certificates openssl'.split()
    result={}
    def visit(k,headers=False):
        if k.startswith('!'):return
        k=re.split('[<>=~]',k)[0]
        if k=='/bin/sh':k='busybox-binsh'
        if k not in pkgs:k=aliases.get(k,k)
        if k in result:return
        item=pkgs[k];v=item['V']
        filename=f'{k}-{v}.apk'
        url=f"{REMOTE}/{item['repo']}/{arch}/{filename}"
        result[k]={'version':v,'url':url,'bytes':int(item['S']),'license':item.get('L',''),
                   'index':item['C'],'package':k,'buildOnly':headers}
        if not headers:
            for dep in item.get('D','').split():visit(dep)
    for name in want:visit(name,arch!='aarch64' or name in ('nodejs-dev','nodejs-libs'))
    return result

def verify_package(path,record):
    raw=path.read_bytes()
    if len(raw)!=record['bytes']:raise ValueError(path.name+' size')
    def member(raw):
        decoder=zlib.decompressobj(31)
        data=decoder.decompress(raw)
        assert decoder.eof
        return data,raw[:len(raw)-len(decoder.unused_data)],decoder.unused_data
    _,_,rest=member(raw)
    control,signed,payload=member(rest)
    control_digest='Q1'+base64.b64encode(hashlib.sha1(signed,usedforsecurity=False).digest()).decode()
    if record['index']!=control_digest:raise ValueError(path.name+' index mismatch')
    with tarfile.open(fileobj=io.BytesIO(control)) as z:
        meta=z.extractfile('.PKGINFO').read().decode()
        expected=re.search(r'^datahash = (.+)$',meta,re.M).group(1)
        if hashlib.sha256(payload).hexdigest()!=expected:raise ValueError(path.name+' payload hash')
    return payload

def fetch(record):
    url=record['url']
    f=download(url,CACHE/url.split('/')[-2]/url.split('/')[-1],record.get('sha256'))
    verify_package(f,record)
    record['sha256']=digest(f)
    return f

def all_packages(rows):
    with concurrent.futures.ThreadPoolExecutor(10) as pool:
        return list(pool.map(fetch,rows))

def main():
    tables={a:resolve(a) for a in ['aarch64','x86_64']}
    rows=[r for table in tables.values() for r in table.values()]
    print('Fetching',len(rows),'verified Alpine packages',sum(r['bytes'] for r in rows),flush=True)
    all_packages(rows)
    nodes={}
    for abi,arch in [('arm64-v8a','aarch64'),('x86_64','x86_64')]:
        def fields(n):return {k:tables[arch][n][k] for k in ('version','sha256','url','bytes')}
        nodes[abi]={**fields('nodejs'),'headers':fields('nodejs-dev'),'developmentLibraries':fields('nodejs-libs')}
    LOCK.write_text(json.dumps(list(tables['aarch64'].values()),indent=2,sort_keys=True)+'\n')
    (ROOT/'rootfs/node-apk-lock.json').write_text(json.dumps(nodes,indent=2)+'\n')
if __name__=='__main__':main()
