"""CPU Skia drawing primitives for the two native-size video compositions."""
import math,os,json
from pathlib import Path
from functools import lru_cache
from contextlib import contextmanager
import numpy as np
import skia as sk
from math import pi,sin,cos,exp
from PIL import Image as PILImage

DIR=Path(__file__).resolve().parent
ROOT=DIR.parents[1]
T=math.tau
IVORY='#f4f9ff'
ICE='#b9cddd'
AQUA='#69f3db'
BLUE='#7aaeff'
LILAC='#beb2ff'
ROSE='#ff968e'
GOLD='#f9d798'
NAVY='#0c1725'
NIGHT='#080d15'
STEEL='#678198'
WHITE='#ffffff'
STREAM=sk.SamplingOptions(sk.FilterMode.kLinear)
RECT=sk.Rect.MakeXYWH

def clamp(t,a=0,b=1):
    return max(a,min(t,b))
def smooth(t):
    t=clamp(t)
    return t*t*(3-2*t)
def enter(t,d=.52):
    return 1-(1-clamp(t/d))**4
def color(h,a=1):
    return (round(clamp(a)*255)<<24)+int(h[1:],16)
@lru_cache(maxsize=2048)
def paint(h,a=1,stroke=0):
    p=sk.Paint(Color=color(h,a),AntiAlias=True)
    if stroke:
        p.setStyle(sk.Paint.kStroke_Style)
        p.setStrokeWidth(stroke)
        p.setStrokeCap(sk.Paint.kRound_Cap)
        p.setStrokeJoin(sk.Paint.kRound_Join)
    return p
def P(h,a=1,stroke=0):
    return paint(h,round(clamp(a)*255)/255,stroke)

@lru_cache(maxsize=8)
def face(kind):
    fonts=Path(os.environ.get('FONTS_DIR','/usr/share/fonts'))
    fname,slot={
        'zh':('opentype/noto/NotoSansCJK-Regular.ttc',2),
        'zb':('opentype/noto/NotoSansCJK-Bold.ttc',2),
        'mono':('truetype/dejavu/DejaVuSansMono.ttf',0),
        'latin':('truetype/open-sans/OpenSans-Semibold.ttf',0),
        'bold':('truetype/open-sans/OpenSans-Bold.ttf',0),
        'black':('truetype/open-sans/OpenSans-ExtraBold.ttf',0)
    }[kind]
    ft=sk.Typeface.MakeFromFile(str(fonts/fname),slot)
    if ft is None:raise FileNotFoundError(str(fonts/fname))
    return ft

@lru_cache(maxsize=400)
def font(kind,size):
    f=sk.Font(face(kind),size)
    f.setSubpixel(True)
    f.setEdging(sk.Font.Edging.kAntiAlias)
    f.setHinting(sk.FontHinting.kNone)
    return f

@lru_cache(maxsize=50)
def image(file):
    result=sk.Image.open(str(file))
    if result is None:raise ValueError(file)
    return result.makeRasterImage()

@contextmanager
def local(c,x=0,y=0,k=1,angle=0):
    c.save()
    c.translate(x,y)
    if k!=1:c.scale(k,k)
    if angle:c.rotate(angle)
    try:yield
    finally:c.restore()

def text(c,label,x,y,size,tint=IVORY,kind='zb',align='left',alpha=1,limit=0):
    label=str(label)
    f=font(kind,size)
    if limit>0 and f.measureText(label)>limit:
        f=font(kind,max(9,math.floor(size*limit/f.measureText(label))))
    w=f.measureText(label)
    offset={'center':w/2,'left':0,'right':w}[align]
    c.drawString(label,x-offset,y,f,P(tint,alpha))
    return w

def box(c,x,y,w,h,r,tint=NAVY,alpha=1,stroke=0):
    if w>0 and h>0:c.drawRoundRect(RECT(x,y,w,h),r,r,P(tint,alpha,stroke))
def glass(c,x,y,w,h,r=26,a=.95):
    box(c,x+1,y+14,w,h,r+1,'#040914',a*.34)
    p=sk.Paint(AntiAlias=True)
    p.setShader(sk.GradientShader.MakeLinear([(x,y),(x+w*.5,y+h)],
        [color('#1a2c40',a),color('#0c1625',a)]))
    c.drawRoundRect(RECT(x,y,w,h),r,r,p)
    box(c,x+.5,y+.5,w-1,h-1,r,ICE,.2*a,1.5)
def dot(c,x,y,r,tint=AQUA,alpha=1,stroke=0):
    c.drawCircle(x,y,r,P(tint,alpha,stroke))
def line(c,x,y,x1,y1,tint=STEEL,a=1,sw=2):
    c.drawLine(x,y,x1,y1,P(tint,a,sw))
def arc(c,x,y,r,start,end,tint,a=1,stroke=2):
    c.drawArc(RECT(x-r,y-r,r*2,r*2),start,end-start,False,P(tint,a,stroke))
def tag(c,x,y,s,tint=AQUA,size=24,kind='zb',a=1,center=False):
    w=font(kind,size).measureText(s)+size*1.68
    h=size*2
    if center:x-=w/2
    box(c,x,y,w,h,h/2,tint,.12*a)
    box(c,x,y,w,h,h/2,tint,.4*a,1.25)
    text(c,s,x+w/2,y+h*.69,size,tint,kind,'center',a)
    return w

def picture(c,im,x,y,w,h,rad=0,alpha=1,mode='contain',gravity=.5):
    im=image(im) if isinstance(im,(str,Path)) else im
    iw,ih=im.width(),im.height()
    c.save()
    if rad:c.clipRRect(sk.RRect.MakeRectXY(RECT(x,y,w,h),rad,rad),True)
    if mode=='contain':
        k=min(w/iw,h/ih)
        dst=RECT(x+(w-iw*k)/2,y+(h-ih*k)/2,iw*k,ih*k)
        src=RECT(0,0,iw,ih)
    else:
        k=max(w/iw,h/ih)
        dst=RECT(x,y,w,h)
        src=RECT((iw-w/k)/2,(ih-h/k)*gravity,w/k,h/k)
    c.drawImageRect(im,src,dst,STREAM,P(WHITE,alpha))
    c.restore()

def brand(c,x,y,size,tint=IVORY,alpha=1):
    # Original Android artwork. Same two rails and four swept star quadrants as ic_hoshino_mark.xml.
    with local(c,x,y,size/48):
        for px in (8.5,32.5):box(c,px,7,7,34,2.4,tint,alpha)
        for k in (-1,1):
            for j in (-1,1):
                c.save();c.translate(24,24);c.scale(k,j)
                path=sk.Path()
                path.moveTo(.55,.55);path.lineTo(.55,13.05)
                path.quadTo(3.55,3.55,6.95,.55);path.close()
                c.drawPath(path,P(tint,alpha));c.restore()

def night(w,h):
    # A light field sampled once. Tiny spatial dither avoids banding on mobile OLED panels.
    w+=112;h+=80
    yy,xx=np.mgrid[0:h,0:w].astype(np.float32)
    x=xx/w;y=yy/h
    arr=np.zeros((h,w,4),dtype=np.uint8)
    screen=np.empty((h,w,3),dtype=np.float32)
    screen[:]=[7,10,16]
    for xc,yc,rx,ry,rgb,ang in [
        (.77,.32,.32,.45,[13,27,63],.3),(.33,.56,.37,.34,[0,34,38],-.56),
        (.9,.60,.14,.56,[8,9,30],.42),(.1,.12,.5,.33,[4,9,15],0)]:
        dx=(x-xc)*cos(ang)-(y-yc)*sin(ang)
        dy=(x-xc)*sin(ang)+(y-yc)*cos(ang)
        g=np.exp(-((dx/rx)**2+(dy/ry)**2)*1.6)
        for i in range(3):screen[:,:,i]+=rgb[i]*g
    for i in (0,1):
        yy0=.44+.18*np.sin(x*4.68+.3)+i*.02
        g=np.exp(-((y-yy0)/(.063+i*.04))**2)*np.sin(x*pi)
        for j,b in enumerate((2,11,11)):screen[:,:,j]+=g*b
    n=np.random.default_rng(42).random((h,w),dtype=np.float32)
    arr[:,:,:3]=np.uint8(np.clip(screen+n[:,:,None]*1.1,0,255))
    arr[:,:,3]=255
    return sk.Image.fromarray(arr,colorType=sk.ColorType.kRGBA_8888_ColorType)

def background(c,bg,t,w,h,center):
    c.drawImage(bg,-56+50*cos(t*.27),-40+32*sin(t*.36),STREAM)
    cx,cy=center
    for i in range(54):
        x=(i*541.627+12*t)%w
        y=(i*i*144.22+i*97-7*t)%h
        dot(c,x,y,1.2+(i%5)/5,ICE,(.16+.13*sin(i+t*2.4)))
    for i,r in enumerate((389,437,514)):
        dot(c,cx,cy,r,ICE,.075,1.2)
        start=t*(7+i*3)+i*113
        arc(c,cx,cy,r,start,start+38,AQUA if i==0 else BLUE,.25,1.7)
        dot(c,cx+r*cos(start*pi/180),cy+r*sin(start*pi/180),3.1,AQUA,.7)

def ring(c,x,y,r,t,a=1,tint=AQUA):
    for i in range(72):
        theta=T*i/72
        n=cos(theta);m=sin(theta)
        d=12 if i%6==0 else 5
        line(c,x+n*r,y+m*r,x+n*(r+d),y+m*(r+d),tint,a*(.54 if i%6==0 else .22),1.9)
    arc(c,x,y,r-8,210+t*32,280+t*32,tint,a*.8,4)
    arc(c,x,y,r-8,17+t*32,61+t*32,tint,a*.29,2)

class Board:
    def __init__(self,checks,ui,report):
        self.checks=checks
        self.ui=ui
        self.v=json.loads(report.read_bytes())
        self.stats=self.v['promoFacts']
        self.flight=checks/'flight'
        self.spin=checks/'3d/blender'
        self.proof=json.loads((self.flight/'viewport-report.json').read_bytes())
        assert self.proof['pass'] and len(self.proof['reports'])==3
        self.scene=json.loads((DIR/'storyboard.json').read_bytes())
        self.clips=[(i+1,ch,s) for i,ch in enumerate(self.scene['chapters']) for s in ch['shots']]
    def frame(self,t):
        return next(v for v in self.clips if v[2]['start']<=t<v[2]['end'])
    def shot(self,label,mode='dark',viewport='390x844'):
        if label.startswith('!'):return self.ui/(label[1:]+'-'+mode+'.png')
        return self.ui/'m4'/f'm4-{viewport}-{mode}-{label}.png'
    def spin_image(self,t):
        return self.spin/('%04d.png'%(int(t*60+1e-5)%600+1))
