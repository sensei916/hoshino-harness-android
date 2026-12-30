#!/usr/bin/env python3
"""Render a contact sheet without modifying any of the original Compose test screenshots."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont
import json, re
from evidence import CHECKS, digest, save

ui=CHECKS/'ui/entry'
ev=CHECKS/'evidence'
fonts=Path('/usr/share/fonts/opentype/noto')
def font(size,bold=False):
    return ImageFont.truetype(str(fonts/('NotoSansCJK-'+('Bold' if bold else 'Regular')+'.ttc')),size,index=2)


def render():
    inputs=sorted(ui.glob('*.png'))
    assert len(inputs)==6
    log=json.loads((ev/'chat-app.json').read_text())
    assert log['summary']['status']=='PASS'
    trace=next(t for t in log['annotations'] if t.startswith('M4 UI → local DSH:'))
    assert all(f.stem in trace for f in inputs)
    labels=['输入草稿','打开双核菜单','切换至 DSH','打开交付控制台','查看额度池','返回聊天，草稿保留']
    page=Image.new('RGB',(1440,2236),'#080c14')
    d=ImageDraw.Draw(page)
    mint='#73ebd4'
    white='#f0f6ff'
    sub='#a7bdd3'
    def text(pos,s,f,color):
        d.text(pos,s,font=f,fill=color,anchor='lt')
    text((72,50),'H A R N E S S    /    M 4      +      2 9 7',font(24,True),mint)
    text((72,103),'从聊天切换内核，再回到同一条草稿',font(53,True),white)
    text((72,188),'Compose 触控测试  ·  Android API 36 模拟环境  ·  本地 DSH 进程  ·  390 × 844 dp',font(28),sub)
    d.line((72,252,1368,252),fill='#2c3849',width=2)
    rows=[]
    for i,(p,label) in enumerate(zip(inputs,labels)):
        x,y=76+i%3*447,296+i//3*927
        with Image.open(p) as im:
            pic=im.convert('RGB')
            size=pic.size
            pic.thumbnail((390,844),Image.Resampling.LANCZOS)
            xx=x+(390-pic.width)//2;yy=y+55+(844-pic.height)//2
            d.rounded_rectangle([x-8,y+48,x+397,y+906],radius=12,fill='#111823',outline='#263447',width=2)
            page.paste(pic,(xx,yy))
        text((x,y),str(i+1).zfill(2),font(26,True),mint)
        text((x+54,y),label,font(27,True),white)
        rows.append(dict(name=p.name,pixels=size,sha256=digest(p)))
    text((74,2175),'使用发布内核中的 JS 入口和宿主机依赖。未调用付费模型，未连接实体手机。',font(24),sub)
    target=CHECKS/'m4-chat-path.png'
    page.save(target,optimize=True)
    save(ev/'chat-images.json',dict(inputs=rows,contactDigest=digest(target),source=trace))
    print(target.name,digest(target))


if __name__=='__main__':render()
