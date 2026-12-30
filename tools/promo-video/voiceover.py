"""Offline Mandarin voice-over. Use original copy and a licensed MeloTTS voice."""
import hashlib
import json
import os
from pathlib import Path
import argparse
import numpy as np
import sherpa_onnx as sherpa
from scipy.io import wavfile
from scipy.signal import resample_poly

ROOT=Path(__file__).resolve().parent
MODEL_URL='https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-melo-tts-zh_en.tar.bz2'
MODEL_ARCHIVE_SHA256='826530766943389dad1512371db97997f51676922039268178105d79b5db8217'

def engine(model,output):
    lexicon=output/'pronunciation.txt'
    # The supplied dictionary has "code", "index", "deep", "seek". Add the joined proper nouns.
    words=(model/'lexicon.txt').read_text()
    extra="codex k ow d eh k s 7 9 7 8 7 7\ndeepseek d iy p s iy k 7 9 7 7 9 7\n"
    lexicon.write_text(words.rstrip()+'\n'+extra)
    vits=sherpa.OfflineTtsVitsModelConfig(model=str(model/'model.onnx'),lexicon=str(lexicon),
        tokens=str(model/'tokens.txt'),noise_scale=0.43,noise_scale_w=0.54,length_scale=1.0)
    config=sherpa.OfflineTtsConfig(model=sherpa.OfflineTtsModelConfig(vits=vits,num_threads=2,debug=False,
        provider='cpu'),max_num_sentences=1)
    if not config.validate():raise ValueError('Bad voice model configuration')
    return sherpa.OfflineTts(config)

def clipped(engine,text,speed):
    voice=engine.generate(text,sid=0,speed=speed)
    x=np.asarray(voice.samples,dtype=np.float64)
    fs=voice.sample_rate
    active=np.flatnonzero(np.abs(x)>0.008)
    if not len(active):raise RuntimeError('Empty voice-over')
    x=x[max(0,active[0]-int(.050*fs)):int(active[-1]+.125*fs)]
    return resample_poly(x,48000,fs)

def save(path,x):
    wavfile.write(str(path),48000,(32766*np.clip(x,-1,1)).astype(np.int16))

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('out',type=Path)
    parser.add_argument('--script',type=Path,default=ROOT/'storyboard.json')
    parser.add_argument('--model',type=Path,default=os.getenv('MELO_DIR'))
    parser.add_argument('--speed',type=float,default=1.02)
    parser.add_argument('--only',nargs='+')
    parser.add_argument('--reuse',action='store_true',help='reuse unchanged, checksummed recordings')
    args=parser.parse_args()
    out=args.out
    out.mkdir(exist_ok=True,parents=True)
    script=json.loads(args.script.read_bytes())
    tts=engine(args.model,out)
    records=[]
    cache={}
    manifest=out/'voiceover.json'
    if args.reuse and manifest.exists():
        previous=json.loads(manifest.read_bytes())
        if previous['modelSha256']==hashlib.sha256((args.model/'model.onnx').read_bytes()).hexdigest():
            cache={r['key']:r for r in previous['clips']}
    full=np.zeros(round(script['length']*48000))
    for shot in [s for chapter in script['chapters'] for s in chapter['shots']]:
        if args.only and shot['key'] not in args.only:continue
        seconds=shot['end']-shot['start']
        budget=seconds-0.27
        old=cache.get(shot["key"],{})
        filename=out/(shot["key"]+".wav")
        script_sha=hashlib.sha256(json.dumps(shot,sort_keys=True).encode()).hexdigest()
        if old.get("scriptSha256")==script_sha and filename.is_file() and hashlib.sha256(filename.read_bytes()).hexdigest()==old['sha256']:
            rate,x=wavfile.read(str(filename))
            if rate!=48000:raise ValueError("Voice cache sample rate")
            i=int(old.get("firstSample",round(old["start"]*48000)))
            full[i:i+len(x)]=x.astype(np.float64)/32766
            records.append(old)
            print("verified cached take",shot['key'],flush=True)
            continue
        speed=args.speed
        x=clipped(tts,shot['voice'],speed)
        for i in range(3):
            ratio=len(x)/(budget*48000)
            if .77<=ratio<=1:break
            if ratio>1:speed=min(1.32,speed*ratio*1.035)
            elif speed>.934:speed=max(.93,speed*ratio/.83)
            else:break
            x=clipped(tts,shot['voice'],speed)
        elapsed=len(x)/48000
        start=shot['start']+.12+max(0,budget-elapsed)*.28
        if elapsed>budget+.05:raise ValueError(f"Shorten line {shot['key']}, duration {elapsed:.2f}/{budget:.2f}")
        rms=np.sqrt(np.mean(x*x))
        x=x*(.131/max(rms,.0001))
        x=.88*np.tanh(x/.88)
        fade=np.linspace(0,1,600)
        x[:600]*=fade
        x[-600:]*=fade[::-1]
        i=int(start*48000)
        full[i:i+len(x)]=x
        filename=out/(shot['key']+'.wav')
        save(filename,x)
        record=dict(scriptSha256=script_sha,firstSample=i,key=shot['key'],duration=round(elapsed,3),start=round(start,3),speed=round(speed,3),
                    sha256=hashlib.sha256(filename.read_bytes()).hexdigest())
        records.append(record)
        print(shot['key'],f'{elapsed:.3f}/{budget:.3f}s',f'speed {speed:.3f}',flush=True)
    if not args.only:
        save(out/'voiceover.wav',full)
        (out/'voiceover.json').write_text(json.dumps(dict(engine='sherpa-onnx '+sherpa.__version__,model=MODEL_URL,
            archiveSha256=MODEL_ARCHIVE_SHA256,modelSha256=hashlib.sha256((args.model/'model.onnx').read_bytes()).hexdigest(),
            speaker=0,sampleRate=48000,clips=records),indent=2))

if __name__=='__main__':main()
