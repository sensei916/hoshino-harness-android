"""Two-pass master. Audit the *decoded AAC* loudness before video mux."""
from pathlib import Path
import argparse,subprocess,json,re,hashlib

def ff(src,af,tail):
    cmd=['ffmpeg','-nostdin','-hide_banner','-nostats','-y','-filter_threads','2','-threads','2','-i',str(src),
         '-vn','-af',af,*tail]
    p=subprocess.run(cmd,capture_output=True,text=True)
    if p.returncode:raise RuntimeError(p.stderr[-1600:])
    values=re.findall(r'\{[^{}]*"input_i"[^{}]*\}',p.stderr,re.S)
    if not values:raise RuntimeError('Missing loudnorm telemetry')
    return json.loads(values[-1])
def measure(src):
    return ff(src,"loudnorm=I=-14:LRA=7:TP=-1:print_format=json",['-f','null','-'])
def main(out):
    premix=out/'premix.wav'
    master=out/'master.m4a'
    info=measure(premix)
    attempts=[]
    target=-14
    ceiling=-1.60
    for i in range(4):
        filter_spec=(f'loudnorm=I={target:.2f}:LRA=7:TP={ceiling:.2f}:measured_I={info["input_i"]}:'
            f'measured_TP={info["input_tp"]}:measured_LRA={info["input_lra"]}:measured_thresh={info["input_thresh"]}:'
            f'offset={info["target_offset"]}:linear=true:print_format=json,aresample=48000')
        result=ff(premix,filter_spec,['-c:a','aac','-b:a','192k','-ar','48000','-ac','2','-movflags','+faststart',str(master)])
        actual=measure(master)
        attempts.append(dict(target=target,ceiling=ceiling,analyzed=info,applied=result,decodedAac=actual))
        tp=float(actual['input_tp'])
        lufs=float(actual['input_i'])
        if tp<=-1 and abs(lufs+14)<=.16:break
        target+=-14-lufs
        if tp>-1:ceiling-=tp+1.24
    report=dict(sha256=hashlib.sha256(master.read_bytes()).hexdigest(),measurements=attempts,integrated=lufs,truePeak=tp,
                passed=abs(lufs+14)<=.16 and tp<=-1)
    (out/'master.json').write_text(json.dumps(report,indent=2))
    print(f'Decoded AAC {lufs} LUFS, {tp} dBTP ({len(attempts)} pass pairs)',flush=True)
    if not report['passed']:raise RuntimeError("Master outside target")
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('audio',type=Path)
    main(p.parse_args().audio)
