"""Embed an audited streaming hash library and the exact ordered list of release volumes."""
import argparse,hashlib,json,html,re
from pathlib import Path
from volumes import digest
ap=argparse.ArgumentParser()
ap.add_argument('folder',type=Path)
ap.add_argument('--hash-wasm',type=Path,required=True,help='hash-wasm@4.12.0 package directory')
a=ap.parse_args()
lib=a.hash_wasm/'dist/sha256.umd.min.js'
if digest(lib)!='ed7f5896b41aba98909ab143264c5b2ae5c81abf2e47f08dd2d1c0d02ce623de':raise ValueError('Unexpected hash-wasm input')
info=json.loads((a.folder/'parts.json').read_text())
assert re.fullmatch(r'[a-zA-Z0-9._-]+',info['file'])
assert len(info['parts'])>=2 and sum(p['bytes'] for p in info['parts'])==info['bytes']
for i,part in enumerate(info['parts'],1):
    assert part['file']==info['file']+'.'+str(i).zfill(3)
    assert digest(a.folder/part['file'])==part['sha256']
src=Path(__file__).with_name('join.html').read_text()
result=src.replace('__HASH_LIBRARY__',lib.read_text()).replace('__LICENSE__',html.escape((a.hash_wasm/'LICENSE').read_text()))
result=result.replace('__VOLUMES__',json.dumps(info,separators=(',',':')).replace('<','\\u003c'))
(a.folder/'join.html').write_text(result)
print('Verified release page',info['file'],len(result.encode()))
