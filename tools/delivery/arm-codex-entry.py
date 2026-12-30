#!/usr/bin/env python3
"""Exercise the pinned Linux ARM64 app-server, using a host node process and local, account-free fixtures."""
from pathlib import Path
import argparse
import json
import subprocess
import os
import platform
import shlex
import shutil
import tempfile
from evidence import ROOT, digest

ap=argparse.ArgumentParser(description=__doc__)
ap.add_argument('runtime',type=Path,help='Verified unpacked ARM64 runtime directory')
ap.add_argument('--include-mobile-fixture',action='store_true')
args=ap.parse_args()
runtime=args.runtime.resolve()
server=runtime/'opt/codex/bin/codex'
expected=json.loads((ROOT/'licenses/m4/runtime-index.json').read_text())['versions']['codexSha256']
if server.is_symlink() or digest(server)!=expected:raise SystemExit('ARM64 payload differs from the pinned build')
emulator=[] if platform.machine()=='aarch64' else [shutil.which('qemu-aarch64'),'-L',str(runtime)]
if None in emulator:raise SystemExit('Need QEMU linux-user')
print('ARM64 app-server',expected,'QEMU' if emulator else 'native','host Node + local transport mocks',flush=True)
with tempfile.TemporaryDirectory(prefix='hoshino-arm-',dir=ROOT/'.research') as d:
    base=Path(d)
    wrapper=base/'codex'
    wrapper.write_text('#!/bin/sh\nexec '+shlex.join(emulator+[str(server)])+' "$@"\n')
    wrapper.chmod(0o700)
    env={k:v for k,v in os.environ.items() if k in ['PATH','LANG','LC_ALL','LD_LIBRARY_PATH','MCP_SDK_ROOT']}
    scratch=base/'run'
    scratch.mkdir(mode=0o700)
    env.update(M4_TEST_CODEX=str(wrapper),M4_TEST_POLICY='read-only',HOME=d,OPENBLAS_NUM_THREADS='1',
               DSH_TELEMETRY_DISABLED='1',NO_COLOR='1',TMPDIR=str(scratch))
    if emulator:env["M4_TEST_ARM64_ROOT"]=str(runtime)
    ver=subprocess.check_output([wrapper,'--version'],text=True,env=env,timeout=60).strip()
    if ver!='codex-cli 0.180.0':raise SystemExit('Unexpected version')
    print(ver,flush=True)
    tests=['test/codex-native-zero-config.test.mjs']
    if args.include_mobile_fixture:tests.append('test/embedded-entry.test.mjs')
    job=subprocess.run(['node','--test','--test-concurrency=1',*tests],
                       cwd=ROOT/'node-host',env=env,timeout=420)
    raise SystemExit(job.returncode)
