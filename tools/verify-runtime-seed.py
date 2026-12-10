#!/usr/bin/env python3
"""Verify a signed Hoshino APK's runtime against the current lock; optionally stage one ABI."""
import argparse
import importlib.util
import json
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import tempfile
from zipfile import ZipFile

SPEC = importlib.util.spec_from_file_location('apk_preflight', Path(__file__).with_name('check-update-apk.py'))
preflight = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(preflight)

HOST = 'opt/hoshino/node-host/'
SELECTION = 'opt/hoshino/runtime-selection.json'
ROOT = Path(__file__).resolve().parents[1]
MAX_JSON = 4 * 1024**2


def read_runtime(path, abi):
    json_entries = {}
    native = set()
    with ZipFile(path) as z, z.open(f'assets/kernel/{abi}.txz') as asset, tarfile.open(fileobj=asset, mode='r|xz') as tar:
        for entry in tar:
            name = entry.name.removeprefix('./')
            if name in ('usr/bin/node', 'opt/hoshino/libandroid-compat.so') and entry.isfile():
                native.add(name)
            if not (name in (SELECTION, HOST + 'package-lock.json') or
                    (name.startswith(HOST + 'node_modules/') and name.endswith('/package.json'))):
                continue
            if not entry.isfile() or entry.size > MAX_JSON:
                raise ValueError(f'Invalid or repeated runtime metadata: {name}')
            data = tar.extractfile(entry).read()
            if name in json_entries and json_entries[name] != data:
                raise ValueError(f'Conflicting runtime metadata: {name}')
            json_entries[name] = data
    if len(native) != 2:
        raise ValueError('Runtime lacks the Node binary or Android compatibility library')
    return {name: json.loads(data) for name, data in json_entries.items()}


def verify_dependencies(entries, current_lock):
    old = entries[HOST + 'package-lock.json']['packages']
    current = current_lock['packages']
    selected = entries[SELECTION]['packages']
    if not selected or len(selected) != len(set(selected)):
        raise ValueError('Missing or duplicate selection records')
    for name in selected:
        if not name.startswith(HOST + 'node_modules/'):
            raise ValueError('Invalid selected-package location')
        key = name.removeprefix(HOST)
        actual = entries.get(name + '/package.json', {})
        if key not in current or key not in old or not actual.get('version'):
            raise ValueError(f'Package missing from seed or lock: {key}')
        if actual['version'] != current[key].get('version') or any(
            old[key].get(field) != current[key].get(field) for field in ('version', 'resolved', 'integrity')
        ):
            raise ValueError(f'Locked package differs from seed: {key}')
    roots = current[''].get('dependencies', {})
    if any(HOST + 'node_modules/' + root not in selected for root in roots):
        raise ValueError('A current production dependency is absent from the selected runtime')
    return len(selected)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('baseline', type=Path)
    parser.add_argument('--abi', choices=preflight.ABIS, default=preflight.ABIS[0])
    parser.add_argument('--build-tools', required=True, type=Path)
    parser.add_argument('--signer', required=True, help='Expected SHA-256 of the trusted release certificate')
    parser.add_argument('--stage', type=Path, help='Optional new directory to stage the verified TXZ and ABI-only manifest')
    args = parser.parse_args()
    if not re.fullmatch(r'[a-fA-F0-9]{64}', args.signer):
        parser.error('--signer must be a SHA-256 fingerprint')
    try:
        apk = preflight.inspect(args.baseline, args.build_tools, args.abi)
        if apk.signers != (args.signer.lower(),):
            raise ValueError('APK does not have the expected signer')
        entries = read_runtime(args.baseline, args.abi)
        count = verify_dependencies(entries, json.loads((ROOT / 'node-host/package-lock.json').read_text()))
        if args.stage:
            target = args.stage.resolve()
            if target.exists():
                raise ValueError('Staging directory already exists')
            with tempfile.TemporaryDirectory(dir=target.parent) as tmp, ZipFile(args.baseline) as z:
                staged = Path(tmp) / 'seed'
                staged.mkdir()
                member = f'{args.abi}.txz'
                with z.open(f'assets/kernel/{member}') as src, (staged / member).open('wb') as dst:
                    shutil.copyfileobj(src, dst)
                (staged / 'manifest.json').write_text(json.dumps({args.abi: apk.fingerprint}, indent=2) + '\n')
                staged.rename(target)
    except (OSError, ValueError, KeyError, tarfile.TarError, subprocess.SubprocessError) as error:
        parser.exit(1, f'Runtime seed verification failed: {error}\n')
    print(f'Verified {args.abi} seed from {apk.version_name} ({apk.version_code}): {count} locked packages, '
          f'{apk.fingerprint_mode} fingerprint. This is not a new runtime or APK.')


if __name__ == '__main__':
    main()
