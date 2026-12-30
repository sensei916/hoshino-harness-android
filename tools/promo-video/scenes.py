"""Kinetic sequences. Coordinates are centered in a 920 × 960 safe stage."""
from paint import *

def handset(c,path,x=0,y=0,h=908,turn=0,focus=.5,a=1):
    w=h*390/844
    with local(c,x,y,1,turn):
        left=-w/2;top=-h/2
        for i in (21,13,7):
            box(c,left-9-i,top-8,w+18+2*i,h+30+i,h*.058+i,'#010407',.119*a)
        box(c,left-10,top-10,w+20,h+20,h*.059,'#90aaca',a)
        box(c,left-8,top-8,w+16,h+16,h*.057,'#08101a',a)
        box(c,left-13,top+h*.215,4,h*.09,2,'#7492a4',a)
        box(c,w/2+9,top+h*.303,4,h*.096,2,'#7492a4',a)
        picture(c,path,left,top,w,h,h*.048,a,'crop',focus)
        box(c,left,top,w,h,h*.048,'#587e98',.3*a,1.35)

def card(c,x,y,head,body,tint=AQUA,w=335,a=1):
    with local(c,x,y+16*(1-a)):
        glass(c,0,0,w,122,23,a*.98)
        dot(c,32,34,5,tint,a)
        text(c,head,49,42,23,tint,'zh',alpha=a,limit=w-62)
        text(c,body,26,92,32,IVORY,'zb',alpha=a,limit=w-48)

def track(c,x,y,w,k,tint=AQUA,h=9):
    box(c,x,y,w,h,h/2,WHITE,.10)
    box(c,x,y,w*clamp(k),h,h/2,tint,.98)

def touch(c,x,y,u):
    frac=u%1
    a=1-smooth(frac)
    dot(c,x,y,15,WHITE,.82*a);dot(c,x,y,22+frac*68,AQUA,a,3)

def upright(c,b,t,u,key):
    if key=='patch':
        for i in (2,1):
            handset(c,b.shot('!02c-chat-steps-live'),-166*i+63*i*i,-i*28,792,-12*i+7*u,.43,.55)
        handset(c,b.shot('!02f-chat-steps-diff'),43,22,828+u*47,6-4*u,.35)
        card(c,-411,71,'01   更改已写入','测试跑过了吗？',ROSE,347,enter(t-.31))
    elif key=='dashboard':
        handset(c,b.shot('dashboard','light'),-138-60*u,-7,791,-9+2*u)
        handset(c,b.shot('dashboard'),135+40*u,0,878,6-4*u)
    elif key=='core-select':
        handset(c,b.shot('!07-model-picker'),-139,-8,851,-5+4*u,.92)
        # Real chat → switcher captured against the extracted host, kept clear of the captions.
        if t>1.40:
            q=enter(t-1.40,.45)
            handset(c,b.ui/'entry/02-menu.png',-138+28*(1-q),-8+24*(1-q),851,-5+4*u,.5,q)
        card(c,56,-234,'模型连接','复用已配账号',BLUE,340,enter(t-.26))
        card(c,26,-72,'自动生成','config.toml',AQUA,332,enter(t-.78))
        card(c,72,90,'本机服务','127.0.0.1',LILAC,326,enter(t-1.29))
    elif key=='call':
        handset(c,b.shot('timeline'),74,-2,878,3-u*3)
        card(c,-399,-140,'内置 Codex','apply_patch',BLUE,312,enter(t-.25))
        card(c,-387,60,'原生工具','get_device_info',AQUA,335,enter(t-1.62))
    elif key=='phone':
        handset(c,b.shot('!06b-capsule-virtual-screen'),136,0,868,5-u*6)
        card(c,-410,-152,'会话设置','无审批',AQUA,322,enter(t-.23))
        card(c,-405,12,'紧急停止','音量下键',GOLD,304,enter(t-1.10))
        tag(c,-405,184,'受系统权限约束',ICE,22,'zh',enter(t-1.68))
    elif key=='gate':
        handset(c,b.shot('dashboard'),-108,2,875,-4+u*4)
        for i,(label,body,col) in enumerate([('已提供依据','网页触控',AQUA),('待修复','单元测试',ROSE),('等待设备','跨应用操作',GOLD)]):
            card(c,37,-230+163*i,label,body,col,340,enter(t-.42-i*.59))
    elif key=='quota':
        handset(c,b.shot('quota','light'),100,0,865,4-u*4)
        v=enter(t-1.44)
        card(c,-406,-146-v*40,'第一次请求','HTTP 429',ROSE,309,enter(t-.22))
        card(c,-394,2,'同模型重试','备用账号',AQUA,310,v)
        if t>1.45:track(c,-369,159,260,enter(t-1.45,1.1),AQUA)
    elif key=='micro':
        handset(c,b.shot('radar','light'),-196,-28,754,-9+2*u)
        handset(c,b.shot('micro'),135,4,889,5-u*5)
        card(c,-395,147,'Compose','32 种控件',AQUA,270,enter(t-.69))
    else:raise ValueError(key)

def interruption(c,t,u):
    with local(c,0,-6,1+u*.045,-2.2+2.2*u):
        glass(c,-383,-245,766,490,40)
        text(c,'REQUEST   /   01',-318,-160,26,ROSE,'mono')
        text(c,'429',-326,37,194,IVORY,'black')
        text(c,'请求受限',317,30,39,ROSE,'zb','right')
        track(c,-316,99,632,1-smooth((t-.25)/.8)*.86,ROSE,13)
        text(c,'如何保住刚才的进度？',-316,185,34,ICE,'zh')
    a=enter(t-1.1)
    with local(c,-5,258+55*(1-a),.97+.03*a):
        tag(c,0,0,'换个账号，接着做',AQUA,29,'zb',a,True)

def hero(c,b,t,u,end=False):
    if end:
        with local(c,0,-20,1+.025*u):
            ring(c,0,-53,360,t)
            brand(c,-134,-303,268,AQUA)
            text(c,'Harness M4',0,94,103,IVORY,'black','center')
            text(c,'星 野 工 作 台',0,180,46,ICE,'zb','center')
            tag(c,0,270,'ARM64     /     '+b.stats['version'],AQUA,24,'mono',1,True)
    else:
        ring(c,0,-53,361,t)
        picture(c,b.spin_image(6+t*.89),-353,-410,706,706)
        glass(c,-355,179,710,196,38,.97)
        brand(c,-309,217,104,AQUA)
        text(c,'Harness M4',-174,275,66,IVORY,'black')
        text(c,'ANDROID     /     BUILD '+str(b.stats['build']),-167,328,25,AQUA,'mono')

def cores(c,b,t,u):
    for i,(name,ver,tint,direction) in enumerate([('DeepSeek Harness',b.stats['dsh'],BLUE,-1),('OpenAI Codex',b.stats['codex'],AQUA,1)]):
        f=enter(t-.14*i,.66)
        y=direction*(153+125*(1-f))
        with local(c,0,y,.89+.11*f):
            glass(c,-359,-106,718,212,36)
            dot(c,-285,1,39,tint,.16)
            dot(c,-285,1,21,tint,.72,4)
            dot(c,-285,1,7,tint)
            text(c,name,-211,-1,47,IVORY,'bold',limit=521)
            text(c,ver,-207,57,31,tint,'mono')
    line(c,0,-49,0,49,ICE,.65,2)
    dot(c,0,0,27,AQUA)
    brand(c,-20,-20,40,NAVY)
    tag(c,0,333,'共享工作区和工具',ICE,26,'zh',enter(t-.95),True)

def macro(c,t,u):
    rows=[('01','打开示例应用','open_app'),('02','点击搜索按钮','tap'),('03','回放本机宏','macro_replay')]
    for i,(num,label,method) in enumerate(rows):
        f=enter(t-i*.45)
        y=-286+i*195
        line(c,-349,y,-349,y+115 if i<2 else y+41,STEEL,.59,3)
        line(c,-349,y,-349,y+116*f if i<2 else y+41*f,AQUA,.9,4)
        dot(c,-349,y+52,26,AQUA,.95)
        text(c,num,-349,y+60,21,NAVY,'bold','center')
        with local(c,52+80*(1-f),y+52):
            glass(c,-320,-73,640,146,26,.73+.24*f)
            text(c,label,-275,-2,36,IVORY,'zb')
            text(c,method,-273,39,25,ICE,'mono')
            dot(c,247,0,17+sin(t*6)*4,AQUA,.19*f)
            dot(c,247,0,8,AQUA,.85*f)
    tag(c,0,315,'回放步骤间无需调用模型',AQUA,25,'zb',enter(t-1.93),True)

def turntable(c,b,t,u):
    k=1-.18*smooth((t-2.05)/1.28)
    y=-5-86*smooth((t-2.05)/1.09)
    with local(c,0,y,k):
        ring(c,0,0,408,t,1,AQUA)
        picture(c,b.spin_image(t*2),-413,-413,826,826)
    for i in range(4):
        f=enter(t-2.3-.105*i)
        x=-351+181*i
        if f==0:continue
        with local(c,x,254+125*(1-f)):
            glass(c,0,0,158,158,19,.96*f)
            picture(c,b.spin_image(i*2.5),4,2,150,150,15,alpha=f)

def film(c,b,t,u):
    handset(c,b.shot('video'),-150,-52,782,-6+2*u)
    with local(c,110,28,1+.025*sin(t*2.2),4-u*6):
        glass(c,-302,-306,604,638,38,.97)
        for i in range(9):
            x=-271+i%3*184;y=-272+i//3*184
            box(c,x,y,174,174,18,NIGHT)
            picture(c,b.spin_image(i*10/9),x+5,y+4,164,164)
            if i==int(t*3.6)%9:box(c,x,y,174,174,18,AQUA,1,4)
        track(c,-259,294,518,u,AQUA,7)
    tag(c,36,360,'9 帧抽检',AQUA,26,'zb',1,True)

def browser(c,b,t,u):
    for i,(w,height,left,top,width) in enumerate([(1280,800,-294,-354,708),(844,390,-195,83,618),(390,844,-425,-192,247)]):
        idx='after' if t>1.82+.35*i else str([0,400,900][min(2,int(t*2.02))])
        h=height/w*width
        f=enter(t-.12*i)
        with local(c,left+width/2,top+h/2+(1-f)*52,.95+.05*f):
            glass(c,-width/2-9,-h/2-9,width+18,h+18,24)
            picture(c,b.flight/f'vp-{w}-{idx}.jpg',-width/2,-h/2,width,h,17,1,'crop')
            if i==2 and t>2.19 and t<3.15:touch(c,-51,h*.4,t-2.19)
    tag(c,114,411,'3 / 3  触控通过',AQUA,26,'zb',enter(t-2.65),True)

def compare(c,b,t,u):
    handset(c,b.shot('gallery'),-175,0,837,-6)
    opening=sin(u*pi)**2
    with local(c,133,0,1+.055*opening):
        glass(c,-229,-385,458,770,33)
        w,h=424,735
        x,y=-w/2,-h/2
        v=.16+.65*opening
        for i,k in enumerate(('0','after')):
            c.save()
            if i:c.clipRect(RECT(x,y,w*v,h))
            picture(c,b.flight/f'vp-390-{k}.jpg',x,y,w,h,22,1,'crop',0)
            c.restore()
        line(c,x+w*v,y,x+w*v,-y,AQUA,1,5)
        dot(c,x+w*v,0,31,AQUA)
        text(c,'‹  ›',x+w*v,11,33,NAVY,'zb','center')

def backend(c,b,t,u):
    rows=b.stats['serviceBench']['results']
    glass(c,-390,-348,780,696,40)
    text(c,'SERVICE TEST',-321,-259,24,AQUA,'mono')
    text(c,'本机接口测试',-322,-180,54)
    total=sum(r['requests'] for r in rows)
    text(c,f'{total} 次请求',322,-178,28,ICE,'zh','right')
    line(c,-321,-128,321,-128,STEEL,.55)
    for i,r in enumerate(rows):
        f=enter(t-.28-i*.46,.84)
        y=-50+115*i
        text(c,'SEED  '+str(r['seed']),-321,y,25,ICE,'mono')
        text(c,str(round(r['requests']*f))+' 次',321,y,29,IVORY,'zb','right')
        for j in range(r['requests']):
            delta=622/r['requests']
            box(c,-318+delta*j,y+24,delta-5,25,4,
                AQUA if j<r['statuses'].get('200',0) else BLUE,1 if j<r['requests']*f else .1)
    for x,s,col in [(-310,'正常结果',AQUA),(58,'预期的参数错误',BLUE)]:
        dot(c,x,282,6,col);text(c,s,x+18,291,22,ICE,'zh')
    tag(c,0,391,'实测  ·  '+str(sum(r['errors'] for r in rows))+' 次非预期错误',AQUA,25,'zb',enter(t-2.34),True)

def lens(c,b,t,u):
    handset(c,b.shot('context'),-172,0,855,-5+3*u)
    measured=b.stats['token']
    f=enter(t-.78,1.65)
    with local(c,124,11):
        glass(c,-264,-228,528,467,36,.985)
        text(c,'5 个固定任务 · 文本输入',-213,-153,26,ICE,'zh')
        text(c,'−'+format(measured['saved']*100*f,'.1f')+'%',-217,-38,86,AQUA,'black')
        for i,which in enumerate(['before','after']):
            value=measured[which]
            text(c,['完整','精简'][i],-211,42+i*96,26,ICE)
            text(c,f'{value:,}',211,42+i*96,26,IVORY,'mono','right')
            track(c,-211,70+i*96,422,1-(1-value/measured['before'])*f,[BLUE,AQUA][i],16)
    tag(c,135,290,'不含图片和模型输出',ICE,23,'zh',enter(t-1.43),True)

def mesh(c,b,t,u):
    handset(c,b.shot('mesh'),-242,17,739,-4+2*u)
    glass(c,-38,-194,480,356,24,.99)
    box(c,-22,-177,448,310,16,NIGHT)
    text(c,'WORKER    /    PC',15,-110,24,AQUA,'mono')
    text(c,'npx hoshino-worker up',15,-42,25,IVORY,'mono')
    text(c,'已配对' if t>1.5 else '连接中',14,44,33,AQUA if t>1.5 else ICE)
    box(c,158,162,88,42,2,STEEL,.7);box(c,72,197,260,9,4,ICE,.85)
    line(c,-154,76,42,76,AQUA,.48,2)
    for i in range(4):
        dot(c,-154+196*((i/4+t*.69)%1),76,5,AQUA)
    tag(c,189,267,'TLS  +  Noise IK',AQUA,24,'mono',enter(t-1.44),True)

def render(c,b,t,u):
    ring(c,0,-50,347,t)
    picture(c,b.spin_image(t+5),-369,-422,738,738)
    f=enter(t-.19,1.6)
    glass(c,-344,187,688,186,29,.98)
    text(c,'增量传输',-293,256,32,IVORY)
    text(c,'校验完成' if t>2.58 else '正在同步',295,256,25,AQUA,'zh','right')
    for i in range(26):
        box(c,-294+23*i,293,18,33,5,AQUA if i==25 else BLUE, .9 if i<26*f else .12)

def capsule(c,b,t,u):
    files=[('HANDOFF.md','接手说明'),('STATUS.md','工作进展'),('VERIFICATION.json','核验记录'),
        ('SHA256SUMS.txt','文件校验'),('source.zip','工程源码')]
    with local(c,0,0,.94+.04*u):
        for j in (2,1,0):
            with local(c,9*j,-14*j,1,-3*j*(1-u)):
                glass(c,-379,-366,758,744,42,.975)
        text(c,'接手包',-303,-239,58,IVORY)
        brand(c,245,-304,68,AQUA)
        for i,(f,title) in enumerate(files):
            y=-126+97*i
            v=enter(t-.18-i*.32)
            line(c,-306,y-59,306,y-59,STEEL,.24)
            text(c,f,-299+22*(1-v),y,29,IVORY,'mono',alpha=.22+.78*v)
            text(c,title,300,y,26,AQUA,'zh','right',v)
        track(c,-300,310,600,smooth(t/3.7),AQUA)

def stage(c,b,key,t,u):
    if key in ('patch','dashboard','core-select','call','phone','gate','quota','micro'):
        upright(c,b,t,u,key)
    elif key=='quota-stop':interruption(c,t,u)
    elif key in ('intro','outro'):hero(c,b,t,u,key=='outro')
    elif key=='macro':macro(c,t,u)
    else:
        {'turntable':turntable,'cores':cores,'frames':film,'browser':browser,'diff':compare,
         'backend':backend,'lens':lens,'mesh':mesh,'render':render,'capsule':capsule}[key](c,b,t,u)
