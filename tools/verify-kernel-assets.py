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
MAX_TAR = 3072 * 1024**2


def sha256(stream, limit=None):
    h = hashlib.sha256()
    total = 0
    while chunk := stream.read(1024 * 1024):
        total += len(chunk)
        if limit is not None and total > limit:
            raise ValueError(f'Runtime is larger than {limit//1024**2} MiB decoded')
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
        if abi == 'arm64-v8a' and (root/'rootfs/workstation-apk-lock.json').exists():
            required.update({'opt/codex/bin/codex','usr/bin/ffmpeg','usr/bin/ffprobe','usr/bin/rg','usr/bin/python3.12'})
            if (root/'rootfs/voice_assets.py').exists():
                for f,sha in [('model.int8.onnx','32e5f17cc9a77d480f8d94bda97b7cc7a40965b6651b35385813f561a74129c8'),
                              ('tokens.txt','6fed8c6c248516f38e7faa19404b57413e8ce259f1cbc1fa4aebc86eac32fdfd')]:
                    with require_file(assets/'voice'/f).open('rb') as source_voice:
                        if sha256(source_voice)!=sha:raise ValueError('Voice hash mismatch: '+f)
                required.add('usr/bin/openssl')
            for model,expected_hash in [('det','d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9'),
                                        ('rec','48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b')]:
                with require_file(assets/'ocr'/f'ch_PP-OCRv4_{model}_infer.onnx').open('rb') as f:
                    if sha256(f)!=expected_hash:raise ValueError('OCR hash mismatch: '+model)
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
            raise ValueError(f'{abi} missing runtime binaries {required - seen}')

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
