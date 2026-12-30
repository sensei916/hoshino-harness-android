"""Summarize the executable Kotlin/ONNX run without retaining any user microphone data."""
import json
import math
from pathlib import Path
import sys
import hashlib

source = Path(sys.argv[1])
out = Path(sys.argv[2])
manifest = Path(sys.argv[3])
cases = json.loads(manifest.read_text())
result = {"source": "synthetic-mandarin-melotts", "hardware": "host CPU / JVM / ONNX Runtime 1.22.0",
          "microphone": "UNVERIFIED", "sampleManifest": hashlib.sha256(manifest.read_bytes()).hexdigest()}
rows = []
for line in source.read_text().splitlines():
    r = line.split("\t")
    if r[0] == "feature":
        result["logMel80"] = dict(count=int(r[1]), mae=float(r[2]), worst=float(r[3]))
    if r[0] == "load_ms":
        result["loadMs"] = float(r[1])
    if r[0] == "record":
        assert len(r) == 13
        f = cases[len(rows)]
        assert (f['id'],f['utterance'],f['goal'] or '-') == tuple(r[1:4])
        rows.append(dict(id=r[1],utterance=r[2],expected=None if r[3]=='-' else r[3],
                         result=r[4],action=r[5],unmatchedLabel=r[12]=="label_rejected",inferMs=round(float(r[11]),3),speed=f["speed"],
                         noiseRms=round(f["noiseRms"],3),peak=f["peak"],sha256=f["sha256"]))
assert len(rows) == len(cases) and rows
times = sorted(r["inferMs"] for r in rows)
def quantile(p):
    return times[math.ceil(p * len(times))-1]
result.update(n=len(rows),boundLabelMismatches=sum(r["unmatchedLabel"] for r in rows),positive=sum(bool(r["expected"]) for r in rows),
              negative=sum(not r["expected"] for r in rows),
              quietPositive=sum(bool(r["expected"]) and r["peak"]<50 for r in rows),
              inferMs={"p50":quantile(.5),"p95":quantile(.95),"max":times[-1]},
              wrongAction=sum(bool(r["expected"]) and r["result"]=='wrong' for r in rows),
              falseActivation=sum(not r["expected"] and r["result"]=='wrong' for r in rows),
              counts={k:sum(r["result"]==k for r in rows) for k in ('ok','miss','wrong','reject')})
print(json.dumps(result,ensure_ascii=False))
result['samples']=rows
out.parent.mkdir(parents=True,exist_ok=True)
out.write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n')
if result['falseActivation'] or result['wrongAction']:
    sys.exit(1)
