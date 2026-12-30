"""Render the embedded Kotlin shader with Mesa/EGL ES 2 on the host. No device performance is inferred."""
from ctypes import (c_int as I, c_float as F, c_uint as U, c_void_p as V, c_char_p as S,
                    c_ubyte as B, POINTER as P, byref, CDLL, create_string_buffer)
import argparse, hashlib, json, math, os, re, time
from pathlib import Path

import numpy as np
from PIL import Image

os.environ.setdefault("EGL_PLATFORM", "surfaceless")
os.environ.setdefault("LIBGL_ALWAYS_SOFTWARE", "1")
os.environ.setdefault("LP_NUM_THREADS", "2")
E=CDLL("libEGL.so.1")
G=CDLL("libGLESv2.so.2")
HERE=Path("app/src/main/java/app/hoshino/harness/ui/preview")

def bind(lib,name,returns,*args):
    fn=getattr(lib,name)
    fn.restype=returns
    fn.argtypes=args
    return fn

def init(width):
    disp=bind(E,"eglGetDisplay",V,V)(None)
    assert disp and bind(E,"eglInitialize",U,V,P(I),P(I))(disp,None,None)
    assert bind(E,"eglBindAPI",U,U)(0x30a0)
    spec=(I*15)(0x3033,1,0x3040,4,0x3024,8,0x3023,8,0x3022,8,0x3025,16,0x3021,8,0x3038)
    cfg=V()
    count=I()
    assert bind(E,"eglChooseConfig",U,V,P(I),P(V),I,P(I))(disp,spec,byref(cfg),1,byref(count)) and count.value==1
    dim=(I*5)(0x3057,width,0x3056,width,0x3038)
    pbuf=bind(E,"eglCreatePbufferSurface",V,V,V,P(I))(disp,cfg,dim)
    ctx=bind(E,"eglCreateContext",V,V,V,V,P(I))(disp,cfg,None,(I*3)(0x3098,2,0x3038))
    assert ctx and pbuf and bind(E,"eglMakeCurrent",U,V,V,V,V)(disp,pbuf,pbuf,ctx)
    return disp,ctx,pbuf

def create():
    text=(HERE/'GlbViewer.kt').read_text()
    handle=bind(G,"glCreateProgram",U)()
    shas={}
    for label,kind in [('vertex',0x8b31),('fragment',0x8b30)]:
        src=re.search('private val '+label+r' = """(.*?)"""',text,re.S)[1].encode()
        shas[label]=hashlib.sha256(src).hexdigest()
        shader=bind(G,"glCreateShader",U,U)(kind)
        bind(G,"glShaderSource",None,U,I,P(S),P(I))(shader,1,byref(S(src)),None)
        G.glCompileShader(shader)
        result=I()
        G.glGetShaderiv(shader,0x8b81,byref(result))
        if not result.value:
            log=create_string_buffer(8192)
            G.glGetShaderInfoLog(shader,8191,None,log)
            raise ValueError(log.value.decode())
        G.glAttachShader(handle,shader)
        G.glDeleteShader(shader)
    for i,name in enumerate((b'coord',b'norm',b'tint',b'occlusion')):
        G.glBindAttribLocation(handle,i,name)
    G.glLinkProgram(handle)
    status=I()
    G.glGetProgramiv(handle,0x8b82,byref(status))
    assert status.value
    G.glUseProgram(handle)
    return handle,shas

def render(args):
    side=args.side
    out=args.out
    out.mkdir(parents=True,exist_ok=True)
    disp,context,pbuf=init(side)
    program,hashes=create()
    get=bind(G,'glGetString',S,U)
    report=dict(loader=json.loads((args.mesh/'loader.json').read_text()),shaderSha256=hashes,
                renderer=get(0x1f01).decode(),api=get(0x1f02).decode(),channels=[],side=side)
    v=np.fromfile(args.mesh/'vertices.f32',dtype='<f4').reshape(-1,9)
    ao=np.fromfile(args.mesh/'ao.f32',dtype='<f4')
    assert len(v)==len(ao) and len(v)==report['loader']['triangles']*3
    assert np.isfinite(v).all()
    if args.chunk_test:
        # Same geometry, repeated, to exercise 16-bit mesh segmentation.
        copies=max(2,65535//len(v)+1)
        v=np.repeat(v.reshape(-1,3,9),copies,axis=0).reshape(-1,9)
        ao=np.repeat(ao.reshape(-1,3),copies,axis=0).reshape(-1)
    count=len(v)
    edges=(np.arange(0,65535,3,dtype='<u2')[:,None]+np.array([[0,1,1,2,2,0]],dtype='<u2')).reshape(-1)
    loc=bind(G,'glGetUniformLocation',I,U,S)
    orientation=loc(program,b'angles')
    channel=loc(program,b'channel')
    aspect=loc(program,b'aspect')
    assert min(orientation,channel,aspect)>=0
    bind(G,'glUniform2f',None,I,F,F)(aspect,1.,1.)
    rotate=bind(G,'glUniform3f',None,I,F,F,F)
    bind(G,'glClearColor',None,F,F,F,F)(.043,.082,.13,1.)
    G.glViewport(0,0,side,side)
    G.glEnable(0x0b71)
    G.glDepthFunc(0x0203)
    pointer=bind(G,'glVertexAttribPointer',None,U,I,U,B,I,V)
    draw=bind(G,'glDrawElements',None,U,I,U,V)
    read=bind(G,'glReadPixels',None,I,I,I,I,U,U,V)
    data=np.empty((side,side,4),dtype=np.uint8)
    def arrays(start=0):
        for i in range(3):
            G.glEnableVertexAttribArray(i)
            pointer(i,3,0x1406,0,36,v.ctypes.data+start*36+i*12)
    def frame(mode,yaw=.58,pitch=-.34,stop_first=False):
        G.glClear(0x4000|0x0100)
        rotate(orientation,yaw,pitch,1.)
        arrays()
        if mode==3:
            G.glEnableVertexAttribArray(3)
            pointer(3,1,0x1406,0,4,ao.ctypes.data)
        else:
            G.glDisableVertexAttribArray(3)
            bind(G,'glVertexAttrib1f',None,U,F)(3,1.)
        if mode==1:
            G.glUniform1i(channel,4)
            G.glEnable(0x8037)
            bind(G,'glPolygonOffset',None,F,F)(1.,1.)
            G.glDrawArrays(4,0,count)
            G.glDisable(0x8037)
            G.glUniform1i(channel,1)
            for offset in range(0,count,65535):
                arrays(offset)
                draw(1,min(65535,count-offset)*2,0x1403,edges.ctypes.data)
                if stop_first: break
        else:
            G.glUniform1i(channel,mode)
            G.glDrawArrays(4,0,count)
        read(0,0,side,side,0x1908,0x1401,data.ctypes.data)
        assert G.glGetError()==0
        return data[::-1,:,:3].copy()
    prev=None
    for mode,name in enumerate(('shaded','wire','normals','vertex-ao')):
        start=time.monotonic()
        pixels=frame(mode)
        ms=(time.monotonic()-start)*1000
        chosen=np.any(pixels!=pixels[0,0],axis=2)
        coverage=float(chosen.mean())
        assert .06<coverage<.9
        if mode==3: assert np.max(np.ptp(pixels[chosen],axis=1))<=1
        if prev is not None: assert np.mean(np.any(pixels!=prev,axis=2))>.03
        output=out/(name+'.png')
        Image.fromarray(pixels).save(output)
        report['channels'].append(dict(name=name,readbackMs=round(ms,3),objectFraction=round(coverage,4),
            sha256=hashlib.sha256(output.read_bytes()).hexdigest()))
        prev=pixels
    if args.chunk_test:
        reference=json.loads((out.parent/'result.json').read_text())
        same=[a['sha256']==b['sha256'] for a,b in zip(reference['channels'],report['channels'])]
        assert all(same)
        missing=frame(1,stop_first=True)
        actual=frame(1)
        delta=np.abs(missing.astype(np.int16)-actual.astype(np.int16))
        report['truncatedBatchPixelDelta']=int(np.any(delta>30,axis=2).sum())
        assert report['truncatedBatchPixelDelta']>500
        report['sameHashes']=same
    if args.turns:
        dest=out/'rotation'
        dest.mkdir(exist_ok=True)
        for i in range(args.turns):
            a=i*2*math.pi/args.turns
            image=frame(0,.58+a,-.34+.25*math.sin(a*2))
            Image.fromarray(image).save(dest/('%04d.jpg'%i),quality=96,subsampling=0)
    report.update(rotatingFrames=args.turns,wireBatches=math.ceil(count/65535),device="UNVERIFIED")
    G.glDeleteProgram(program)
    E.eglMakeCurrent(disp,None,None,None)
    bind(E,"eglDestroyContext",U,V,V)(disp,context)
    bind(E,"eglDestroySurface",U,V,V)(disp,pbuf)
    bind(E,"eglTerminate",U,V)(disp)
    (out/'result.json').write_text(json.dumps(report,indent=2)+'\n')
    print(json.dumps(report))

if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('--mesh',type=Path,required=True)
    ap.add_argument('--out',type=Path,required=True)
    ap.add_argument('--side',type=int,choices=range(128,1921),default=720,metavar='pixels')
    ap.add_argument('--turns',type=int,default=0)
    ap.add_argument('--chunk-test',action='store_true')
    render(ap.parse_args())
