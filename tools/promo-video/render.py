"""Render contiguous 60 fps frames into ffmpeg. Supports single-frame layout checks."""
import argparse,subprocess,time,os,sys
from paint import *
from cut import draw
from PIL import Image as PILImage

def produce(args):
    w,h=(1080,1920) if args.ratio=='9x16' else (1920,1080)
    b=Board(args.checks,args.ui,args.verification)
    bg=night(w,h)
    info=sk.ImageInfo.Make(w,h,sk.ColorType.kRGBA_8888_ColorType,sk.AlphaType.kOpaque_AlphaType)
    pixels=bytearray(w*h*4)
    surface=sk.Surface.MakeRasterDirect(info,pixels)
    c=surface.getCanvas()
    start=time.perf_counter()
    if args.stills:
        args.out.mkdir(parents=True,exist_ok=True)
        for sec in args.stills:
            draw(c,b,bg,sec,w,h)
            name=b.frame(sec)[2]['key']
            surface.makeImageSnapshot().save(str(args.out/f'{args.ratio}-{sec:05.2f}-{name}.png'),sk.kPNG)
        print('Layouts',args.ratio,len(args.stills),round(time.perf_counter()-start,3),flush=True)
        return
    if args.contacts:
        args.out.mkdir(parents=True,exist_ok=True)
        tw,th,cols=(270,480,5) if w<h else (480,270,3)
        contact=PILImage.new('RGB',(tw*cols,th*math.ceil(len(b.clips)/cols)),(8,13,21))
        for index,(_,_,shot) in enumerate(b.clips):
            sec=shot['start']*.29+shot['end']*.71
            draw(c,b,bg,sec,w,h)
            img=PILImage.frombuffer('RGBA',(w,h),pixels,'raw','RGBA',0,1)
            thumb=img.resize((tw,th),PILImage.Resampling.LANCZOS).convert('RGB')
            contact.paste(thumb,((index%cols)*tw,(index//cols)*th))
        contact.save(args.out/f'layout-{args.ratio}.jpg',quality=94)
        print('Contacts',args.ratio,len(b.clips),round(time.perf_counter()-start,3),flush=True)
        return
    fps=b.scene['fps']
    start_frame=round(args.start*fps)
    end_frame=round(min(args.end,b.scene['length'])*fps)
    assert 0<=start_frame<end_frame<=5760
    out=args.out
    out.parent.mkdir(parents=True,exist_ok=True)
    temp=out.with_suffix('.working.mp4')
    command=['ffmpeg','-nostdin','-v','error','-y','-threads','2','-filter_threads','2','-f','rawvideo',
             '-video_size',f'{w}x{h}','-framerate',str(fps),'-pixel_format','rgba','-i','pipe:0',
             '-ss',str(start_frame/fps),'-i',str(args.checks/'audio/master.m4a'),'-map','0:v','-map','1:a',
             '-vf','scale=in_range=pc:out_range=tv:out_color_matrix=bt709:flags=accurate_rnd+fast_bilinear,format=yuv420p',
             '-c:v','libx264','-preset',args.preset,'-threads',str(args.threads),'-crf','17','-profile:v','high','-level:v','4.2',
             '-maxrate','32M','-bufsize','42M','-pix_fmt','yuv420p','-colorspace','bt709','-color_primaries','bt709',
             '-color_trc','bt709','-color_range','tv','-g','120','-bf','3','-x264-params','ref=3:aq-mode=3:colorprim=bt709:transfer=bt709:colormatrix=bt709',
             '-c:a','copy','-t',str((end_frame-start_frame)/fps),'-movflags','+faststart',
             '-metadata','title=Hoshino Harness M4','-metadata','artist=Hoshino Harness',str(temp)]
    process=subprocess.Popen(command,stdin=subprocess.PIPE)
    try:
        for i in range(start_frame,end_frame):
            draw(c,b,bg,i/fps,w,h)
            process.stdin.write(pixels)
            if (i-start_frame+1)%240==0 or i==end_frame-1:
                print(f'{args.ratio} {i+1}/{end_frame} {(i+1-start_frame)/(time.perf_counter()-start):.2f} fps',flush=True)
        process.stdin.close()
        if process.wait()!=0:raise RuntimeError('ffmpeg export failed')
        temp.replace(out)
    except BaseException:
        process.kill()
        process.wait()
        raise

def parse():
    p=argparse.ArgumentParser()
    p.add_argument('--checks',type=Path,default=ROOT/'dist/checks')
    p.add_argument('--ui',type=Path,default=ROOT/'dist/checks/ui')
    p.add_argument('--verification',type=Path,default=ROOT/'dist/delivery/VERIFICATION.json')
    p.add_argument('--out',type=Path,required=True)
    p.add_argument('--ratio',choices=['9x16','16x9'],required=True)
    p.add_argument('--stills',nargs='+',type=float)
    p.add_argument('--contacts',action='store_true')
    p.add_argument('--start',type=float,default=0)
    p.add_argument('--end',type=float,default=96)
    p.add_argument('--threads',type=int,default=5)
    p.add_argument('--preset',default='veryfast')
    return p.parse_args()

if __name__=='__main__':produce(parse())
