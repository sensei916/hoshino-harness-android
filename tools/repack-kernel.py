#!/usr/bin/env python3
"""Repack a verified kernel seed, preserving the native runtime and upstream modules.

Legacy mode overlays selected files from a supplied dist. --replace-dist instead
runs a fresh strict build in an isolated directory and replaces the whole subtree.
Both modes update the manifest with the SHA-256 of the decoded tar.
"""
import argparse
import hashlib
import io
import json
import lzma
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
PREFIX = 'opt/hoshino/node-host/dist'
SELF_DOCS = frozenset('generated-self-root/self/' + name for name in (
    'BRIDGE.md', 'DIY.md', 'PATHS.md', 'PLUGINS.md', 'SELF.md', 'TOOLS.md', 'UI.md', 'manifest.json', 'runtime.json'))


def collect(dist, whole=False, with_self=False):
    compiled = {}
    for path in sorted(dist.rglob('*')):
        if path.is_symlink():
            raise ValueError(f'Unexpected link in compiled dist: {path}')
        if not path.is_file():
            continue
        rel = path.relative_to(dist).as_posix()
        if whole and rel.startswith('generated-self-root/') and rel not in SELF_DOCS:
            continue
        if whole or rel.endswith('.js') or with_self and (rel == 'self-input.json' or rel.startswith('generated-self-root/')):
            compiled[f'{PREFIX}/{rel}'] = path.read_bytes()
    if not compiled:
        raise ValueError(f'No compiled files in {dist}')
    if whole:
        required = ('node-host/src/main.js', 'node-host/src/verify-runtime.js',
                    'self-input.json', 'generated-self-root/self/manifest.json')
        if any(not compiled.get(f'{PREFIX}/{key}') for key in required):
            raise ValueError('Fresh build is missing a runtime entry point or generated self registry')
    return compiled


def rewrite(source, output, compiled, *, whole=False):
    """Copy an archive without extracting paths. Returns the files replaced/added."""
    seen, changed = set(), []
    template = None
    with tarfile.open(fileobj=source, mode='r|xz') as old, tarfile.open(fileobj=output, mode='w|', format=tarfile.PAX_FORMAT) as out:
        for m in old:
            name = m.name.removeprefix('./')
            in_dist = name == PREFIX or name.startswith(PREFIX + '/')
            if m.islnk():
                raise ValueError(f'Hard link in rootfs: {name}')
            if in_dist and m.isfile() and template is None:
                template = m
            if whole and in_dist:
                continue
            data = old.extractfile(m) if m.isfile() else None
            if name in compiled:
                if not m.isfile():
                    raise ValueError(f'Non-regular dist member: {name}')
                seen.add(name)
                existing = data.read()
                if compiled[name] != existing:
                    existing = compiled[name]
                    m.size = len(existing)
                    m.mtime = int(time.time())
                    changed.append(name)
                data = io.BytesIO(existing)
            out.addfile(m, data)
        if template is None:
            raise ValueError('Seed does not contain an existing compiled runtime')
        for name in sorted(set(compiled) - seen):
            ti = tarfile.TarInfo(name)
            data = compiled[name]
            ti.size = len(data)
            ti.mode, ti.uid, ti.gid = (0o755 if name.endswith('/hoshino-token-diet/cli.js') else 0o644), template.uid, template.gid
            ti.uname, ti.gname, ti.mtime = template.uname, template.gname, int(os.getenv("SOURCE_DATE_EPOCH", "0"))
            out.addfile(ti, io.BytesIO(data))
            changed.append(name)
    return changed


def fresh_build(out):
    host = ROOT / 'node-host'
    subprocess.run(['node', str(host / 'node_modules/typescript-native/bin/tsc'), '--project', str(host / 'tsconfig.json'),
                    '--outDir', str(out), '--strict', '--noEmitOnError'], cwd=host, check=True)
    subprocess.run(['node', str(ROOT / 'tools/generate-self.mjs')], cwd=host,
                   env={**os.environ, 'HOSHINO_BUILD_DIST': str(out)}, check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('dist', nargs='?', type=Path)
    parser.add_argument('--abi', choices=('arm64-v8a', 'x86_64'), default='arm64-v8a')
    parser.add_argument('--with-self', action='store_true')
    parser.add_argument('--replace-dist', action='store_true')
    args = parser.parse_args()
    if args.replace_dist == (args.dist is not None) or args.replace_dist and args.with_self:
        parser.error('specify either a dist directory [--with-self] or --replace-dist (fresh strict build)')
    base = ROOT / 'app/src/main/assets/kernel'
    asset = base / f'{args.abi}.txz'
    manifest = base / 'manifest.json'
    with tempfile.TemporaryDirectory(prefix='.kernel-repack-', dir=base) as tmp:
        folder = Path(tmp)
        raw = folder / 'runtime.tar'
        with asset.open('rb') as source, raw.open('wb') as output:
            if args.replace_dist:
                with tempfile.TemporaryDirectory(prefix='.repack-dist-', dir=ROOT / 'node-host') as dist:
                    fresh_build(Path(dist))
                    changed = rewrite(source, output, collect(Path(dist), whole=True), whole=True)
            else:
                changed = rewrite(source, output, collect(args.dist, with_self=args.with_self))
        with raw.open('rb') as source:
            digest = hashlib.file_digest(source, 'sha256').hexdigest()
        compressed = folder / 'runtime.txz'
        import sys
        sys.path.insert(0,str(ROOT/'rootfs'))
        from pack import compress_pair
        compress_pair(raw,compressed,ROOT/'.research/runtime'/f'{args.abi}.tgz')
        metadata = json.loads(manifest.read_text())
        metadata[args.abi] = digest
        ready_manifest = folder / 'manifest.json'
        ready_manifest.write_text(json.dumps(metadata, indent=2) + '\n')
        os.replace(compressed, asset)
        os.replace(ready_manifest, manifest)
    print(f'{len(changed)} compiled files written; sha256(tar) {digest}; txz bytes {asset.stat().st_size}')


if __name__ == '__main__':
    main()
