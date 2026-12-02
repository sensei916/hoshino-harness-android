#!/usr/bin/env python3
"""Repack the arm64 kernel rootfs (app/src/main/assets/kernel/arm64-v8a.txz) with freshly compiled node-host/plugin JS.

Used because rootfs/prepare.py (Docker + NDK) cannot run in every build environment. Only files under
opt/hoshino/node-host/dist/ that differ from the archive (or are new) are replaced; every other member keeps its exact
bytes and metadata. The manifest fingerprint is the SHA-256 of the uncompressed tar, which makes the app re-extract.

usage: repack-kernel.py <compiled dist dir> [--abi arm64-v8a] [--with-self]

--with-self: also take dist/self-input.json and everything under dist/generated-self-root/ (the self manuals TOOLS.md,
PLUGINS.md, manifest.json … written by tools/generate-self.mjs), so the AI's self manual matches the repacked tools.
"""
import hashlib, io, json, lzma, os, sys, tarfile, time

dist = sys.argv[1]
abi = sys.argv[sys.argv.index('--abi') + 1] if '--abi' in sys.argv else 'arm64-v8a'
with_self = '--with-self' in sys.argv
root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
asset = os.path.join(root, 'app/src/main/assets/kernel', f'{abi}.txz')
manifest = os.path.join(root, 'app/src/main/assets/kernel/manifest.json')
prefix = 'opt/hoshino/node-host/dist/'

compiled = {}
for d, _, files in os.walk(dist):
    for f in files:
        p = os.path.join(d, f)
        rel = os.path.relpath(p, dist).replace(os.sep, '/')
        if f.endswith('.js') or (with_self and (rel == 'self-input.json' or rel.startswith('generated-self-root/'))):
            compiled[prefix + os.path.relpath(p, dist).replace(os.sep, '/')] = open(p, 'rb').read()

src = tarfile.open(fileobj=lzma.open(asset))
buf = io.BytesIO()
out = tarfile.open(fileobj=buf, mode='w', format=src.format)
seen, changed = set(), []
template = None
for m in src:
    if m.islnk():
        sys.exit('hard link in rootfs: ' + m.name)
    data = src.extractfile(m).read() if m.isfile() else None
    if m.isfile() and m.name.startswith(prefix):
        template = template or m
    if m.name in compiled:
        seen.add(m.name)
        if compiled[m.name] != data:
            data = compiled[m.name]; m.size = len(data); m.mtime = int(time.time()); changed.append(m.name)
    out.addfile(m, io.BytesIO(data) if data is not None else None)
for name in sorted(set(compiled) - seen):
    ti = tarfile.TarInfo(name); data = compiled[name]
    ti.size = len(data); ti.mode = template.mode; ti.uid = template.uid; ti.gid = template.gid
    ti.uname = template.uname; ti.gname = template.gname; ti.mtime = int(time.time())
    out.addfile(ti, io.BytesIO(data)); changed.append(name + ' (new)')
out.close()
raw = buf.getvalue()
digest = hashlib.sha256(raw).hexdigest()
tmp = asset + '.tmp'
with open(tmp, 'wb') as f:
    f.write(lzma.compress(raw, format=lzma.FORMAT_XZ, check=lzma.CHECK_CRC64, preset=9))
os.replace(tmp, asset)
m = json.load(open(manifest)); m[abi] = digest
json.dump(m, open(manifest, 'w'), indent=2); open(manifest, 'a').write('\n')
print('changed:', *changed, sep='\n  ')
print('sha256(tar)', digest, 'txz bytes', os.path.getsize(asset))
