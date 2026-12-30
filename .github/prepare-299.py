"""Restore the two independently signed APKs from their public backup parts."""
import hashlib
import json
import shutil
import subprocess
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor
from zipfile import ZipFile

files = [
  {
    "name": "Hoshino-Harness-0.4.0-m4.5-arm64-v8a.apk",
    "sha": "e14b484d5d5274e9899b6e740d8b4384ab9fbf434b8c695ccecf02d0af77d40b",
    "parts": [
      [
        "1lVwu5IdGXPd0VD-SCDs02gDuvhwqZ420",
        "f2b89ef9492810da42644d7b1bf398f4b9188070a2e56f1a6f0399e045284247"
      ],
      [
        "1FP34Br5ouHyDQl0Wz_WmrGLrenZzDnVq",
        "a2235c80cb66daa532fd0a0f7a3a296c2f795840cc20603b72488508593c1fea"
      ],
      [
        "1wtBWh25W1w_5kdWN9RH5opDsYUVzx3SM",
        "1f4291048e0099adfe57ffb63cdfd06728f3862eae6dc06dceea25098d3e328b"
      ],
      [
        "1BlaGdJIuKWtYKmo1WEkl0pEwomI8Ghpt",
        "f68b00348f473a7de2eb20c5d9c9e4523f9f22b0c572ec38bb27acde55e04699"
      ]
    ]
  },
  {
    "name": "Hoshino-Harness-0.4.0-m4.5-arm64-v8a-coexist.apk",
    "sha": "eb0bed1e70856ea1cefda850a79980a44972c25644dacaa2f0d71662be2a3998",
    "parts": [
      [
        "1V563b65qjK6B3JUg0P7r55-wKLzcomFJ",
        "3ba5db0b446bf6d1baaf498627a145492e73d20f287bb92c078de003a13d1d03"
      ],
      [
        "1dkxCL9j1Z0SSm2HmT9wEXvJ45lkJ3sGW",
        "ffe64b7d6cbbb5663a0ea2866405b7547fdf9b45dd09c16571d477b2101b5376"
      ],
      [
        "1SYGia-BB2ZkZDkSVzhSp8MmKrAWRA0Ns",
        "7b86d95bdafd0241ea6ae0c13a67d8355402b8d91864a19d85da9a6cf171f500"
      ],
      [
        "1DzUqMUrLBzzIdqPYxykKiQBw1AeCGO-P",
        "2d3edec0338b600ac86e913dec0f9c0b68e3f91f6ac4b1f3ccb4b544edefd4a5"
      ]
    ]
  },
  {
    "name": "Hoshino-Harness-M4.5-handoff.zip",
    "sha": "8919a32300883c9be5551db6360e2bb8971e69b6b4966c9c034fe217922eda70",
    "parts": [
      [
        "1_gBxFmr87SVzNUKuj7uW8F0EgexAe404",
        "8919a32300883c9be5551db6360e2bb8971e69b6b4966c9c034fe217922eda70"
      ]
    ]
  },
  {
    "name": "hoshino-worker-v2.tgz",
    "sha": "e551ccdbc5bc99c45d90327e45464afe8d2642c96e38fbedc6aeddce3de4e371",
    "parts": [
      [
        "1HdNYZOGj8apN9un0WwrTKaG77C8jAGqv",
        "e551ccdbc5bc99c45d90327e45464afe8d2642c96e38fbedc6aeddce3de4e371"
      ]
    ]
  }
]

def digest(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def fetch(pair):
    key, expected = pair
    p = Path('part-' + expected)
    for url in [f'https://drive.usercontent.google.com/download?id={key}&export=download&confirm=t',
                f'https://drive.google.com/uc?export=download&confirm=t&id={key}']:
        r = subprocess.run(['curl', '--proto', '=https', '-fsSL', '--retry', '3',
                            '--max-time', '240', '-o', str(p), url])
        if not r.returncode and digest(p) == expected:
            print('OK', expected, flush=True)
            return p
    raise RuntimeError('Download failed or checksum mismatch: ' + expected)

with ThreadPoolExecutor(max_workers=3) as pool:
    for f in files:
        out = Path('assets') / f['name']
        with out.open('xb') as w:
            for p in pool.map(fetch, f['parts']):
                with p.open('rb') as part:
                    shutil.copyfileobj(part, w)
        if digest(out) != f['sha']:
            raise ValueError(out)
        print('Verified', out, flush=True)
with ZipFile('assets/Hoshino-Harness-M4.5-handoff.zip') as archive:
    for name in ['VERIFICATION_PART2.json','CODEX_SURPASS_ARENA.json']:
        (Path('assets') / name).write_bytes(archive.read(name))
    source = archive.read('harness-source.zip')
for apk in Path('assets').glob('*.apk'):
    with ZipFile(apk) as z:
        if z.read('assets/harness-source.zip') != source:
            raise ValueError('Packaged source differs')
