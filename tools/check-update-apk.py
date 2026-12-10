#!/usr/bin/env python3
"""Read-only signature, version, ABI and runtime preflight for a Hoshino update."""
import argparse
import hashlib
import json
import lzma
import os
from dataclasses import dataclass
from pathlib import Path
import re
import subprocess
from zipfile import BadZipFile, ZipFile

APP_ID = 'dev.hoshino.app'
ABIS = ('arm64-v8a', 'x86_64')
MAX_TAR = 512 * 1024**2


@dataclass(frozen=True)
class Apk:
    package: str
    version_code: int
    version_name: str
    signers: tuple[str, ...]
    fingerprint: str
    fingerprint_mode: str
    tar_sha256: str


def runtime_digests(archive, member):
    with archive.open(member) as stream:
        txz = hashlib.file_digest(stream, 'sha256').hexdigest()
    tar_digest = hashlib.sha256()
    total = 0
    with archive.open(member) as stream, lzma.LZMAFile(stream) as tar:
        while chunk := tar.read(1024 * 1024):
            total += len(chunk)
            if total > MAX_TAR:
                raise ValueError('Runtime exceeds 512 MiB uncompressed')
            tar_digest.update(chunk)
    if not total:
        raise ValueError('Empty runtime archive')
    return txz, tar_digest.hexdigest()


def inspect(path, build_tools, abi):
    def run(program, *argv):
        return subprocess.check_output([build_tools / program, *argv, path], text=True,
                                       stderr=subprocess.STDOUT, timeout=60)
    verified = run('apksigner', 'verify', '--print-certs')
    signers = tuple(sorted(re.findall(r'^Signer #\d+ certificate SHA-256 digest: ([a-fA-F0-9]{64})$',
                                      verified, re.M | re.I)))
    if not signers:
        raise ValueError('APK signature verified but signer fingerprints were not reported')
    badging = run('aapt2', 'dump', 'badging')
    package = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", badging, re.M)
    if not package:
        raise ValueError('Could not read package/version metadata')
    if package[1] != APP_ID:
        raise ValueError(f'Unexpected application ID: {package[1]}')
    with ZipFile(path) as archive:
        runtime = f'assets/kernel/{abi}.txz'
        manifest = 'assets/kernel/manifest.json'
        names = archive.namelist()
        runtimes = [n for n in names if n.startswith('assets/kernel/') and n.endswith('.txz')]
        if runtimes != [runtime] or names.count(manifest) != 1:
            raise ValueError(f'Expected exactly one {abi} runtime and one manifest')
        native = {n.split('/')[1] for n in names if n.startswith('lib/') and n.endswith('.so')}
        if native != {abi} or names.count(f'lib/{abi}/libproot.so') != 1:
            raise ValueError(f'Expected native libraries exclusively for {abi}, including standalone PRoot')
        if archive.getinfo(manifest).file_size > 4096:
            raise ValueError('Unexpected runtime manifest size')
        metadata = json.loads(archive.read(manifest))
        fingerprint = metadata.get(abi) if isinstance(metadata, dict) else None
        if not isinstance(fingerprint, str) or not re.fullmatch(r'[0-9a-f]{64}', fingerprint):
            raise ValueError(f'Missing or invalid {abi} runtime fingerprint')
        txz, tar = runtime_digests(archive, runtime)
        mode = 'txz' if fingerprint == txz else 'tar' if fingerprint == tar else ''
        if not mode:
            raise ValueError('Runtime fingerprint matches neither compressed TXZ nor decoded tar')
    return Apk(package[1], int(package[2]), package[3], tuple(s.lower() for s in signers),
               fingerprint, mode, tar)


def violations(baseline, candidate):
    problems = []
    if candidate.package != baseline.package:
        problems.append('application ID must match the baseline')
    if candidate.version_code <= baseline.version_code:
        problems.append('candidate versionCode must be greater than baseline')
    if candidate.signers != baseline.signers:
        problems.append('signing certificates differ')
    if candidate.tar_sha256 == baseline.tar_sha256:
        problems.append('candidate still contains the same runtime tar payload')
    if candidate.fingerprint == baseline.fingerprint:
        problems.append('runtime cache fingerprint must change')
    return problems


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('candidate', type=Path, nargs='?')
    parser.add_argument('--abi', choices=ABIS, default=ABIS[0])
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    parser.add_argument('--build-tools', type=Path,
                        default=Path(sdk) / 'build-tools/36.0.0' if sdk else None)
    args = parser.parse_args()
    if args.build_tools is None:
        parser.error('specify --build-tools or set ANDROID_HOME')
    try:
        for label, path in [('Baseline', args.baseline), ('Candidate', args.candidate)]:
            if path is None:
                break
            apk = inspect(path, args.build_tools, args.abi)
            print(f'{label}: {apk.package} {apk.version_name} ({apk.version_code}), '
                  f'{args.abi}, verified {apk.fingerprint_mode} fingerprint', flush=True)
            if label == 'Baseline':
                baseline = apk
            elif problems := violations(baseline, apk):
                raise ValueError('; '.join(problems))
    except (OSError, EOFError, ValueError, BadZipFile, lzma.LZMAError, subprocess.TimeoutExpired,
            subprocess.CalledProcessError) as error:
        parser.exit(1, f'APK preflight failed: {error}\n')
    if args.candidate is not None:
        print('Preflight passed. An on-device update is still required.')


if __name__ == '__main__':
    main()
