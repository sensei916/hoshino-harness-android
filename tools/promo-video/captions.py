"""One shared cue sheet for both masters."""
import json
from pathlib import Path
import argparse

def stamp(t):
    n=round(t*1000)
    return f'{n//3600000:02d}:{n//60000%60:02d}:{n//1000%60:02d},{n%1000:03d}'

def cue_lines(line):
    if len(line)<=16 or line.startswith('DeepSeek '):return [line]
    dividers=[n+1 for n,ch in enumerate(line[:-1]) if ch in '，、。 ']
    split=min(dividers,key=lambda p:abs(p-len(line)/2)) if dividers else len(line)//2
    return [line[:split].strip(),line[split:].strip()]

def write(out):
    script=json.loads(Path(__file__).with_name('storyboard.json').read_bytes())
    shots=[s for chapter in script['chapters'] for s in chapter['shots']]
    result=[]
    end=0
    for i,s in enumerate(shots,1):
        assert s['start']==end and end<s['end']
        end=s['end']
        result.append(f"{i}\n{stamp(s['start'])} --> {stamp(end)}\n"+'\n'.join(cue_lines(s['subtitle'])))
    assert end==script['length']==96 and len(shots)==22
    (out/'Hoshino-Harness-M4-Promo.srt').write_text('\n\n'.join(result)+'\n',encoding='utf-8')
if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('out',type=Path)
    write(p.parse_args().out)
