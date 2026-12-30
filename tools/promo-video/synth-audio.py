"""Original 96-second electronic instrumental, edit cues and narration mix for Hoshino.
All oscillators and noise are synthesized. No music downloads or reference audio."""
from pathlib import Path
import argparse,json,math
import numpy as np
from scipy.io import wavfile
from scipy.signal import butter,sosfilt
from scipy.ndimage import maximum_filter1d,uniform_filter1d

FS=48000
B=.50
DURATION=96
RNG=np.random.default_rng(297041)
TAU=math.tau

def grid(d):
    return np.arange(round(FS*d),dtype=np.float64)/FS

def filter(x,cut,kind):
    return sosfilt(butter(2,cut,kind,fs=FS,output='sos'),x)

def noise(t):
    return RNG.normal(0,1,len(t))

def note(n):
    return 440*2**((n-69)/12)

def window(t,attack,release):
    return np.minimum(1,t/max(1/FS,attack))*np.minimum(1,(t[-1]-t)/max(1/FS,release))

def pan(x,p):
    return x[:,None]*np.array([math.cos(math.pi*(p+1)/4),math.sin(math.pi*(p+1)/4)])

def put(out,start,x,p=0,gain=1):
    i=round(start*FS)
    a=max(0,-i)
    b=min(len(x),len(out)-i)
    if b>a:out[i+a:i+b]+=pan(x[a:b],p)*gain

def tick(n,length=1.1,colour=1.0):
    t=grid(length)
    phi=TAU*note(n)*t
    bell=np.sin(phi+.85*colour*np.exp(-t*31)*np.sin(2.006*phi))
    harmonics=np.sin(2.002*phi)*.30*np.exp(-6*t)+np.sin(3.998*phi)*.12*np.exp(-18*t)
    return (bell+harmonics)*np.exp(-4.1*t)*window(t,.004,.10)

def wash(n,duration):
    t=grid(duration)
    base=note(n)
    wave=sum(np.sin(TAU*t*(base*detune)+.03*np.sin(t*9+detune)) for detune in (.9985,1.0015,2.001))/3
    return wave*window(t,.38,.48)*(.74+.22*np.sin(4*np.pi*t-1.2))

def bass(n,duration):
    t=grid(duration)
    a=TAU*t*note(n)
    return np.tanh(np.sin(a)*1.2+.21*np.sin(a*2)+.1*np.sin(a*3))*window(t,.014,.1)*np.exp(-1.9*t)

def thump():
    t=grid(.43)
    p=TAU*(49*t+106*(1-np.exp(-38*t))/38)
    return (.9*np.sin(p)*np.exp(-9*t)+.11*noise(t)*np.exp(-600*t))*window(t,.001,.08)

def clap():
    t=grid(.22)
    grain=filter(noise(t),[1100,9500],'bandpass')
    x=np.zeros_like(t)
    for lag in (0,.009,.022):x+=grain*np.exp(-np.maximum(t-lag,0)*33)*(t>=lag)
    return (.45*x+.11*np.sin(TAU*201*t)*np.exp(-26*t))*window(t,.002,.08)

def hat():
    t=grid(.135)
    return filter(noise(t),8100,'highpass')*np.exp(-55*t)*window(t,.001,.05)

def whoosh(amt):
    t=grid(.72)
    bend=np.sin(np.pi*(t/.72)**1.55)**3
    x=filter(noise(t),[470,5200],'bandpass')
    return amt*bend*(.5*x+.08*np.sin(TAU*(140*t+355*t*t)))

def instrumental(board):
    mix=np.zeros((DURATION*FS,2),dtype=np.float32)
    dry=np.zeros_like(mix)
    # A 16-bar sequence for seven edits. The top note and the bass move independently.
    harmony=[
        (38,[57,62,65,69,76]),(34,[53,60,62,69,74]),(41,[57,60,65,67,72]),(36,[55,62,64,69,72]),
        (31,[53,58,62,69,74]),(38,[57,62,65,69,76]),(39,[55,58,62,65,70]),(36,[55,60,64,67,74]),
        (34,[53,57,62,65,72]),(33,[53,57,60,65,67]),(31,[53,58,62,65,69]),(36,[55,60,65,67,76]),
        (38,[53,57,62,64,69]),(41,[57,60,65,67,72]),(34,[53,58,62,65,69]),(36,[55,60,62,64,67])]
    for bar in range(48):
        start=2*bar
        root,chord=harmony[(bar+bar//16*3)%len(harmony)]
        if bar>=46:root,chord=harmony[0 if bar==47 else 14]
        intensity=.6 if start<5 else .82 if 52<=start<62 else 1
        for i,n in enumerate(chord):
            put(dry,start-.06,wash(n,2.44),-.68+i*.34,.064*intensity)
        if bar not in (0,1,47):
            for j,(offset,n,dur) in enumerate([(0,root,.68),(1.5,root+12,.24),(2.75,root+7,.45)]):
                put(mix,start+B*offset,bass(n,dur),0,.22*intensity*(1-j*.16))
        arps=([1,3,2,4],[3,0,4,2],[4,1,0,3],[1,2,4,0])[bar%4]
        for j,beat in enumerate((.5,1.25,2.25,3.5)):
            if (bar+j)%5==0 or bar<2 or bar==47:continue
            n=chord[arps[j]]+(12 if (bar+j)%7==0 else 0)
            place=start+beat*B
            put(dry,place,tick(n),-.5 if j%2 else .47,.091*intensity)
        if bar==47:continue
        for j in ([0,2.75] if bar%4==0 else [0,1.75,2.5]):
            put(mix,start+B*j,thump(),0,.36*intensity)
        if bar>1:
            for j in (1,3):
                put(mix,start+B*j,clap(),-.12,.107*intensity)
            for j in range(8):
                if j%4==0:continue
                put(mix,start+.25*j+(.013 if j%2 else 0),hat(),RNG.uniform(-.44,.44),.061*intensity)
    for chapter in board['chapters']:
        s=chapter['start']
        if s:put(mix,s-.47,whoosh(.27),-.12)
        for j,n in enumerate((62,69,76)):
            put(dry,s+.087*j,tick(n,1.45),-.4+j*.4,.104)
        put(mix,s,thump(),0,.42)
        for shot in chapter['shots'][1:]:
            put(dry,shot['start']+.02,tick(81,.20,.35),.15,.061)
    put(dry,94.22,tick(74,1.7),-.15,.147)
    put(dry,94.42,tick(81,1.54),.20,.068)
    mix+=dry
    for delay,level in ((.18,.22),(.37,.145),(.737,.085)):
        i=round(FS*delay)
        mix[i:]+=dry[:-i,::-1]*level
    fade=np.linspace(1,0,round(1.17*FS))[:,None]
    mix[-len(fade):]*=fade
    return mix

def render(out,board):
    backing=instrumental(board)
    fs,x=wavfile.read(str(out/'voiceover.wav'))
    if fs!=FS or x.ndim!=1 or len(x)!=len(backing) or x.dtype!=np.int16:raise ValueError('Bad narration')
    voice=filter(x.astype(np.float64)/32768,85,'highpass')
    voice=voice+.116*filter(voice,[1800,5100],'bandpass')
    envelope=maximum_filter1d(np.abs(voice),int(.43*FS))
    envelope=uniform_filter1d(np.minimum(1,envelope*16),int(.24*FS))
    gain=.69-.39*envelope
    music=backing*gain[:,None]
    mixed=music+voice[:,None]*1.15
    wavfile.write(str(out/'backing.wav'),FS,backing.astype(np.float32))
    wavfile.write(str(out/'premix.wav'),FS,(.94*np.tanh(mixed/.94)).astype(np.float32))
    result=dict(sampleRate=FS,seconds=DURATION,channels=2,tempo=120,seed=297041,
        voiceover='original-cn-melotts',duckDb=round(20*math.log10(gain.min()/gain.max()),2),
        peakPremix=round(float(20*np.log10(np.max(np.abs(mixed)))),2))
    (out/'mix.json').write_text(json.dumps(result,indent=2))
    print(json.dumps(result))

if __name__=='__main__':
    p=argparse.ArgumentParser()
    p.add_argument('output',type=Path)
    p.add_argument('--script',type=Path,default=Path(__file__).with_name('storyboard.json'))
    args=p.parse_args()
    render(args.output,json.loads(args.script.read_bytes()))
