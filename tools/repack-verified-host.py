#!/usr/bin/env python3
"""Rebuild bundled host JavaScript without changing native code or the locked dependency set."""
import argparse
import copy
import gzip
import hashlib
import io
import json
import lzma
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tarfile
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
PREFIX = "opt/hoshino/node-host/"
ABI = "arm64-v8a"
NATIVE = ("libproot.so", "libproot-loader.so", "libtalloc.so", "libandroid-shmem.so")
MAX_RUNTIME = 512 * 1024**2

def digest(stream):
    h = hashlib.sha256()
    size = 0
    for data in iter(lambda: stream.read(1024 * 1024), b""):
        size += len(data)
        if size > MAX_RUNTIME:
            raise ValueError("Runtime exceeds 512 MiB")
        h.update(data)
    return h.hexdigest()

def signed_seed(path, apksigner, aapt2, expected_cert):
    if not re.fullmatch("[0-9a-f]{64}", expected_cert):
        raise ValueError("Expected a pinned SHA-256 signing certificate")
    certificates = subprocess.check_output([apksigner, "verify", "--print-certs", path], text=True)
    found = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", certificates, re.M)
    if found != [expected_cert]:
        raise ValueError("Unexpected seed signing certificate")
    badging = subprocess.check_output([aapt2, "dump", "badging", path], text=True)
    if not re.search(r"(?m)^package: name='dev\.hoshino\.app' ", badging):
        raise ValueError("Seed APK is not Hoshino Harness")
    return ZipFile(path)

def compatible_lock(signed, local):
    """The old signed build omitted its already locked YAML from the root direct list."""
    if signed == local:
        return True
    candidate = copy.deepcopy(signed)
    signed_root = candidate.get("packages", {}).get("", {})
    local_root = local.get("packages", {}).get("", {})
    old_direct = signed_root.get("dependencies", {})
    new_direct = local_root.get("dependencies", {})
    yaml = candidate.get("packages", {}).get("node_modules/yaml", {})
    if "yaml" in old_direct or new_direct != {**old_direct, "yaml": "2.9.1"}:
        return False
    if yaml.get("version") != "2.9.1" or not yaml.get("integrity"):
        return False
    signed_root["dependencies"] = new_direct
    return candidate == local

def repack(root, apk, tmp):
    assets = root / "app/src/main/assets"
    dist = root / "node-host/dist"
    local_lock = json.loads((root / "node-host/package-lock.json").read_bytes())
    if not (dist / "node-host/src/main.js").is_file():
        raise ValueError("Build the host JavaScript first")
    if not (assets / "harness-source.zip").is_file():
        raise ValueError("Build the source bundle first")
    old = tmp / "seed.txz"
    name = f"assets/kernel/{ABI}.txz"
    if apk.namelist().count(name) != 1 or apk.getinfo(name).file_size > MAX_RUNTIME:
        raise ValueError("Missing or oversized ARM64 runtime")
    with apk.open(name) as src, old.open("wb") as dst:
        shutil.copyfileobj(src, dst)
    expected = json.loads(apk.read("assets/kernel/manifest.json")).get(ABI)
    with old.open("rb") as raw, lzma.open(old) as decoded:
        if expected not in (digest(raw), digest(decoded)):
            raise ValueError("Seed runtime does not match its signed manifest")
    with tarfile.open(old, mode="r:xz") as source:
        lock = source.extractfile(PREFIX + "package-lock.json")
        if lock is None or not compatible_lock(json.load(lock), local_lock):
            raise ValueError("Seed dependency lock differs from this source tree")
        yaml_file = source.extractfile(PREFIX + "node_modules/yaml/package.json")
        if yaml_file is None or json.load(yaml_file).get("version") != "2.9.1":
            raise ValueError("Expected locked YAML already present in the seed")
        for required in ("node_modules/yaml/dist/index.js", "node_modules/yaml/dist/doc/Document.js"):
            if not source.getmember(PREFIX + required).isfile():
                raise ValueError("Seed YAML runtime is incomplete")
    out_txz, out_tgz = tmp / "new.txz", tmp / "new.tgz"
    order = sorted(dist.rglob("*"))
    if any(p.is_symlink() for p in order):
        raise ValueError("Compiled host directory contains a symlink")
    with tarfile.open(old, mode="r|xz") as source, lzma.open(out_txz, "wb", preset=4) as xz, gzip.open(out_tgz, "wb", compresslevel=5) as gz:
        class Fork:
            def write(self, data):
                xz.write(data)
                gz.write(data)
                return len(data)
        with tarfile.open(fileobj=Fork(), mode="w|", format=tarfile.PAX_FORMAT) as target:
            for info in source:
                clean = info.name.removeprefix("./")
                p = PurePosixPath(clean)
                if p.is_absolute() or ".." in p.parts:
                    raise ValueError("Unexpected seed tar path")
                if clean in (PREFIX + "package.json", PREFIX + "package-lock.json"):
                    continue
                if clean == PREFIX + "dist" or clean.startswith(PREFIX + "dist/"):
                    continue
                target.addfile(info, source.extractfile(info) if info.isfile() else None)
            for name in ("package.json", "package-lock.json"):
                path = root / "node-host" / name
                target.add(path, arcname=PREFIX + name)
            for path in order:
                if not path.is_file():
                    continue
                member = tarfile.TarInfo(PREFIX + "dist/" + path.relative_to(dist).as_posix())
                member.mode = 0o644
                member.size = path.stat().st_size
                with path.open("rb") as data:
                    target.addfile(member, data)
    with lzma.open(out_txz) as stream:
        fingerprint = digest(stream)
    with gzip.open(out_tgz) as stream:
        if digest(stream) != fingerprint:
            raise ValueError("Runtime and benchmark differ")
    native = root / "app/src/main/jniLibs" / ABI
    licences = assets / "licenses" / ABI
    for dir in (assets / "kernel", root / ".research/runtime", native, licences):
        dir.mkdir(parents=True, exist_ok=True)
    for n in NATIVE:
        item = f"lib/{ABI}/{n}"
        if apk.namelist().count(item) != 1 or apk.getinfo(item).file_size > 16 * 1024**2:
            raise ValueError(f"Invalid signed native input: {n}")
        (native / n).write_bytes(apk.read(item))
    shutil.copyfile(root / "rootfs/proot-COPYING", licences / "proot-COPYING")
    for n in ("libandroid-shmem.txt", "libtalloc.txt"):
        item = "assets/licenses/" + n
        if item in apk.namelist():
            (licences / n).write_bytes(apk.read(item))
    runtime = assets / "kernel"
    manifest = runtime / "manifest.json"
    fingerprints = json.loads(manifest.read_bytes()) if manifest.exists() else {}
    fingerprints[ABI] = fingerprint
    shutil.move(out_txz, runtime / (ABI + ".txz"))
    shutil.move(out_tgz, root / ".research/runtime" / (ABI + ".tgz"))
    manifest.write_text(json.dumps(fingerprints, indent=2) + "\n")
    print(f"Rebuilt {ABI} from verified seed; tar SHA-256 {fingerprint}")

def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--seed", required=True, type=Path)
    p.add_argument("--apksigner", required=True, type=Path)
    p.add_argument("--aapt2", required=True, type=Path)
    p.add_argument("--cert", required=True)
    args = p.parse_args()
    with tempfile.TemporaryDirectory() as td, signed_seed(args.seed,args.apksigner,args.aapt2,args.cert) as apk:
        repack(ROOT, apk, Path(td))

if __name__ == "__main__":
    main()
