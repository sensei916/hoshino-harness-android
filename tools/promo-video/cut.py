"""Two layouts with common cuts. No UI placeholders and no unmeasured benchmark numbers."""
from paint import *
from captions import cue_lines
from scenes import stage,track
# Each headline fits a distinct mobile and desktop text box.
COPY={
    'patch':('改完了，','谁来验收？','提交修改之前'),
    'quota-stop':('额度用完，','还得重来？','限额中断示意'),
    'intro':('从手机开始','做完整的项目','原生安卓工作台'),
    'cores':('两个引擎','一个安装包','内置工具链'),
    'dashboard':('交付进度','一屏掌握','深浅两套主题'),
    'core-select':('选好模型','自动写配置','本机统一网关'),
    'call':('写代码','也能调手机工具','同一场对话'),
    'phone':('选用无审批','减少逐步确认','虚拟屏工作流'),
    'macro':('跑通一次','下次本机回放','可复用的操作'),
    'turntable':('三维建模','看清每个角度','01   /   3D'),
    'frames':('视频剪辑','九帧一起看','02   /   MEDIA'),
    'browser':('三种视口','逐一点按验证','03   /   WEB'),
    'backend':('后端接口','用数据来验收','04   /   API'),
    'diff':('修改前后','拖一下就能比','双视图对照'),
    'gate':('八类任务','按证据验收','待验项保留'),
    'quota':('同一模型','切换备用账号','本地限额测试'),
    'lens':('长日志和代码','先看关键内容','上下文显微镜'),
    'mesh':('自己的电脑','也能接进来','离线安装节点包'),
    'render':('渲染交给电脑','只传变化的块','本机配对测试'),
    'micro':('常用小工具','留在手边','原生微工具'),
    'capsule':('整理好进度','换台设备接手','一键导出'),
    'outro':('从一句话','到一份交付','HOSHINO')
}
COMBINE={
    'intro':'用手机做完整的项目','call':'写代码，也能调手机工具','phone':'无审批模式，减少确认',
    'turntable':'三维建模，逐面检查','frames':'九帧一起看','backend':'用数据验收接口',
    'render':'只传变化的文件块','lens':'长日志先看关键内容','micro':'常用小工具，留在手边',
    'macro':'跑通一次，本机回放','browser':'三种视口，逐一实测','diff':'拖一下，看清改动',
}
NOTES={
 'turntable':'GLB  ·  Blender 实际渲染','render':'GLB  ·  Blender 实际渲染',
 'backend':'本机接口实测','browser':'桌面 Chromium 实测','lens':'云端文本基准',
 'mesh':'配对界面为示例','cores':'版本取自打包内核','intro':'本次构建','outro':'本次构建',
 'quota-stop':'故障情景示意','macro':'本机宏流程示意','capsule':'接手包结构示意',
 'frames':'实渲画面  ·  帧轴示例','diff':'界面对比演示',
}
def label_for(key,b):
    stat=b.stats
    if key=='turntable':return f"{stat['mesh']['faces']:,} 个三角面  ·  {stat['mesh']['nonmanifoldEdges']} 条非流形边"
    if key=='frames':return 'FFmpeg   /   BT.709'
    if key=='browser':return '390 × 844    /    844 × 390    /    1280 × 800'
    if key=='backend':return '3 组种子  ·  正常、异常与边界输入'
    if key=='call':return 'Codex  +  hoshino_native'
    if key=='mesh':return '电脑端须先安装离线节点包'
    if key=='phone':return '系统授权仍然有效'
    if key=='lens':return '实测范围为 o200k_base 文本输入'
    if key=='render':return '本次测试使用桌面 Blender '+stat['blender']
    if key=='outro':return 'Hoshino Harness     /     '+stat['version']
    if key=='cores':return 'ARM64   ·   本地 Responses 网关'
    if key=='quota':return '模型输出前重试，避免重复执行'
    if key=='micro':return '工作台  ·  桌面组件'
    if key=='capsule':return '随附 SHA-256 校验清单'
    return COPY[key][2]

def header(c,t,w,i,ch,key):
    portrait=w==1080
    x=63 if portrait else 95
    y=89 if portrait else 77
    brand(c,x-7,y-28,59,AQUA)
    text(c,'HOSHINO',x+72,y+14,28,IVORY,'black')
    text(c,'M4',x+228,y+14,28,AQUA,'black')
    text(c,NOTES.get(key,'构建界面 · 示例数据'),w-(109 if portrait else 96),y+14,24,ICE,'zh','right')
    if portrait:
        y=200
        text(c,f'{i:02d}',x,y,28,AQUA,'mono')
        line(c,x+59,y-10,x+113,y-10,AQUA,.78,2)
        text(c,ch['title'],x+135,y,29,ICE,'zh')
    else:
        text(c,f'{i:02d}   /   07',x,230,23,AQUA,'mono')
        line(c,x+168,221,x+238,221,STEEL,.7,2)
        text(c,ch['title'],x+264,230,26,ICE,'zh')

def caption(c,s,portrait,x,y,accent):
    lines=cue_lines(s)
    if portrait:
        if len(lines)==1:y+=30
        for i,row in enumerate(lines):
            text(c,row,x,y+73*i,54,IVORY,'zb','center',limit=875)
    else:
        line(c,x,y-45,x,y+68,accent,1,4)
        if len(lines)==1:y+=21
        for i,row in enumerate(lines):
            text(c,row,x+33,y+59*i,40,IVORY,'zh',limit=744)

def footer(c,t,w,h,portrait):
    x=71 if portrait else 96
    y=h-(236 if portrait else 70)
    width=w-x-(120 if portrait else 94)
    k=t/96
    track(c,x,y,width,k,AQUA,4)
    for start in (5,15,33,53,72,86):
        dot(c,x+start/96*width,y+2,4,IVORY,.85)
    dot(c,x+k*width,y+2,7,IVORY)
    text(c,'%02d:%02d'%(int(t)//60,int(t)%60),x,y-25,22,ICE,'mono')
    text(c,'01:36',x+width,y-25,22,ICE,'mono','right')

def draw(c,b,bg,t,w,h):
    number,ch,shot=b.frame(t)
    key=shot['key']
    st=t-shot['start']
    elapsed=t-ch['start']
    span=shot['end']-shot['start']
    u=st/span
    portrait=w==1080
    cx,cy=(510,873) if portrait else (1353,518)
    background(c,bg,t,w,h,(cx,cy))
    accent=[ROSE,AQUA,BLUE,GOLD,AQUA,LILAC,AQUA][number-1]
    a,z,_=COPY[key]
    header(c,t,w,number,ch,key)
    inc=enter(st,.52)
    out=smooth((u-.949)/.051)
    if portrait:
        title=COMBINE.get(key,a+z)
        text(c,title,62,310+19*(1-inc),73,IVORY,'zb',alpha=.76+.24*inc,limit=915)
        line(c,65,355,65+(73+u*126),355,accent,.97,4)
        tag(c,cx,1354,label_for(key,b),accent,24,'zh',.96,True)
        caption(c,shot['subtitle'],True,cx,1495,accent)
    else:
        text(c,a,91-27*(1-inc),398,94,IVORY,'zb',alpha=.76+.24*inc,limit=765)
        text(c,z,91-40*(1-inc),531,99,accent,'zb',alpha=.8+.2*inc,limit=774)
        tag(c,95,611,label_for(key,b),accent,28,'zh')
        caption(c,shot['subtitle'],False,101,834,accent)
    push=62*(1-inc)-39*out
    zoom=(.963+.037*inc+.018*u-.023*out)*(.925 if portrait else .95)
    with local(c,cx+push,cy+3.8*sin(t*2.43),zoom):
        stage(c,b,key,st,u)
    footer(c,t,w,h,portrait)
    # Quick, transparent sweep at major chapter boundaries; never fade to black.
    if elapsed<.34 and number!=1:
        x=w*(elapsed/.34)
        for j in range(11):
            v=(1-j/11)**2
            line(c,x-13*j+260,0,x-13*j-260,h,AQUA,.2*v*(1-elapsed/.34),14)
    if t>=95.42:
        box(c,0,0,w,h,0,NAVY,smooth((t-95.42)/.58)*.065)
