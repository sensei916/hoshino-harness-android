#!/usr/bin/env python3
"""Fail closed on a missing, mismatched or mislabeled selected-ABI runtime."""
import argparse
import gzip
import hashlib
import json
import lzma
from pathlib import Path
import struct
import tarfile
from zipfile import BadZipFile, ZipFile

ABI_MACHINE = {'arm64-v8a': 183, 'x86_64': 62}
NATIVE = ('libproot.so', 'libproot-loader.so', 'libtalloc.so', 'libandroid-shmem.so')
MAX_TAR = 512 * 1024**2


def sha256(stream, limit=None):
    h = hashlib.sha256()
    total = 0
    while chunk := stream.read(1024 * 1024):
        total += len(chunk)
        if limit is not None and total > limit:
            raise ValueError('Runtime is larger than 512 MiB decoded')
        h.update(chunk)
    if not total:
        raise ValueError('File is empty')
    return h.hexdigest()


def verify_elf(stream, abi, label):
    header = stream.read(20)
    if (len(header) < 20 or header[:7] != b'\x7fELF\x02\x01\x01'
            or struct.unpack_from('<H', header, 18)[0] != ABI_MACHINE[abi]):
        raise ValueError(f'{label} is not an ELF64 executable/library for {abi}')


def require_file(path):
    if not path.is_file() or path.stat().st_size == 0:
        raise ValueError(f'Missing or empty asset: {path}')
    return path


def verify(root, abi):
    assets = root / 'app/src/main/assets'
    kernel = assets / 'kernel'
    txz = require_file(kernel / f'{abi}.txz')
    tgz = require_file(root / '.research/runtime' / f'{abi}.tgz')
    manifest = json.loads(require_file(kernel / 'manifest.json').read_bytes())
    expected = manifest.get(abi) if isinstance(manifest, dict) else None
    with txz.open('rb') as compressed:
        compressed_digest = sha256(compressed)
    with lzma.open(txz) as decoded, gzip.open(tgz) as benchmark:
        digest = sha256(decoded, MAX_TAR)
        if digest != sha256(benchmark, MAX_TAR):
            raise ValueError(f'{abi} runtime and benchmark have different decoded contents')
    if expected not in (compressed_digest, digest):
        raise ValueError(f'{abi} runtime does not match its manifest fingerprint')

    with tarfile.open(txz, mode='r|xz') as runtime:
        required = {'usr/bin/node', 'opt/hoshino/libandroid-compat.so'}
        seen = set()
        for member in runtime:
            name = member.name.removeprefix('./')
            if name not in required:
                continue
            if not member.isfile() or name in seen:
                raise ValueError(f'Invalid or duplicate runtime member: {name}')
            with runtime.extractfile(member) as native:
                verify_elf(native, abi, name)
            seen.add(name)
        if seen != required:
            raise ValueError(f'{abi} runtime lacks Node or Android compatibility library')

    for name in NATIVE:
        with require_file(root / 'app/src/main/jniLibs' / abi / name).open('rb') as native:
            verify_elf(native, abi, name)
    for path in (assets / 'licenses' / abi / 'proot-COPYING',
                 root / 'THIRD_PARTY.md', assets / 'codex-models.json', assets / 'mcp-directory.json'):
        require_file(path)
    with ZipFile(require_file(assets / 'harness-source.zip')) as source:
        path = '.hoshino-source-manifest.json'
        names = source.namelist()
        required_sources = {'app/build.gradle.kts', 'node-host/package-lock.json'}
        if names.count(path) != 1 or not required_sources.issubset(names) or source.testzip():
            raise ValueError('Missing or invalid source bundle; run tools/package-source.py')
        listed = json.loads(source.read(path))
        if not isinstance(listed, list) or not required_sources.issubset(listed):
            raise ValueError('Source bundle does not list required project sources')
    return digest


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--abi', required=True, choices=ABI_MACHINE)
    parser.add_argument('--root', type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args()
    try:
        print(f'Verified {args.abi} assets: decoded tar SHA-256 {verify(args.root, args.abi)}')
    except (OSError, EOFError, ValueError, tarfile.TarError, BadZipFile, lzma.LZMAError) as error:
        parser.exit(1, f'Kernel asset verification failed: {error}\n')


if __name__ == '__main__':
    main()
