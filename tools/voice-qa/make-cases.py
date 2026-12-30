"""Produce only synthetic, non-personal utterances. Pin the completed WAVs by digest for comparison."""
from pathlib import Path
import argparse
import hashlib
import sys
import json
import numpy as np
from scipy.signal import resample_poly
from scipy.io import wavfile
import kaldi_native_fbank as kaldi

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT/'tools/promo-video'))
from voiceover import engine

def primary():
    commands = '返回上一级 向上滑动 向下滑动 向左滑动 向右滑动 向上滑三次 点击搜索 点击设置 点击中间 点击左上角 点击右上角 输入明天见 打开相机 切换到二号屏 切换到三号屏 切换到一号屏 放大一点 缩小一点 暂停操作 继续操作 退出接管 停止任务 取消操作'.split()
    for w in commands:
        yield w, w, 1.00
    for w in commands:
        yield '请'+w, w, .88
    for w in '天气怎么样 我想喝一杯咖啡 周末愉快 有一个通知 这个图怎么画 今天的日程是什么 现在几点了 如何返回上一级 不要向左滑 不要停止操作 我明天过去 等待一会 屏幕里是什么 你好星野 谢谢你'.split():
        yield w, None, .96
    seed = '返回 向上滑动 向下滑动 下一页 回到桌面 暂停 停止操作 点击搜索 点击设置 输入明天见 切换到二号屏 放大一点 继续 取消 向左滑 刷新 向上滑三次 点击右上角 一号屏 滚到底部 向右滑 打开相机 退出接管 今天天气怎么样'.split()
    for i,w in enumerate(seed):
        yield w, w if i not in (4,23) else None, .95

def extra():
    words = '退回上一级 返回上一页 向右滑两次 往左滑动 下拉刷新 向下滑一点 点击取消 长按文件 点击右下角 点击左下角 选择二号屏 三号虚拟屏 放大 缩小 打开地图 停止操作 暂停一下 继续操作 取消操作 返回上一级 向下滑动 点击搜索 切换到一号屏 切换竖屏'.split()
    for i,w in enumerate(words):
        for speed in (.91, 1.14):
            yield w, w, speed
    for w in '你好吗 明天出发 今天几度 下周回北京 点心好吃吗 星光灿烂 停车场在前面 停止是什么意思 请介绍图片 我不想返回 不要点搜索 不要取消 不用向右滑 不要放大 暂时不能继续 别打开地图 请别向下滑动 不要输入文字 请不要停止 不要返回上一级 你能打开相机吗 切换到四号屏 先别点右上角 点击搜索吗'.split():
        yield w, None, 1.06
    for i in range(12):
        yield '[noise-%02d]'%i, None, 1

def stress():
    for w in '点击收藏 点击相册 点击主页 点击应用 点击工具 点击文件 点击返回 点击确定 长按搜索 打开相册 打开日历 点击中心 往上滑动 向左滑两次 往右滑动 往下滑动 切换到三号屏 放大一点 缩小一点 回到顶部'.split():
        yield w,w,1.04
    for i,w in enumerate('不要向下滑动 不要向上滑动 不要点开 请不要打开相册 不要点按设置 别取消操作 请暂时别点 请你先别动 停止吗 应该选择谁 点击设置吗 点击取消吗 点击确定吗 打开日历吗 请问现在几点 点击搜索是什么意思 请不要返回 点击搜索可以吗 点击哪个按钮呢 这不是点击操作 怎样打开应用 你会打开地图吗 到底选什么 不必长按搜索 暂时别按 手机正在充电 我刚刚点了收藏 现在去吃早餐 上一页是什么 地图在哪里 明天去北京 今天几号 麦克风测试 下雨了 下午三点 扫码失败 搜索栏在上面 打开以后做什么 点击后会怎么样 不允许打电话 谁说要关闭了 说完了 取消不了 你能看到屏幕吗'.split()):
        yield w,None,[.9,1.11,1.0][i%3]

def ref(pcm, out):
    o = kaldi.FbankOptions()
    o.frame_opts.samp_freq = 16000
    o.frame_opts.dither = 0
    o.frame_opts.snip_edges = False
    o.mel_opts.num_bins = 80
    o.mel_opts.high_freq = -400
    f = kaldi.OnlineFbank(o)
    f.accept_waveform(16000, (pcm.astype(np.float32)/32768).tolist())
    f.input_finished()
    np.array([f.get_frame(i) for i in range(f.num_frames_ready)],np.float32).tofile(out/'fbank-test.float')

def main():
    p=argparse.ArgumentParser()
    p.add_argument('out',type=Path)
    p.add_argument('--model',required=True,type=Path)
    p.add_argument('--suite',choices=['dev','challenge','stress'],default='challenge')
    a=p.parse_args()
    root=a.out
    root.mkdir(exist_ok=True,parents=True)
    synth=engine(a.model,root)
    fixture,manifest=[],[]
    for n,(text,ideal,speed) in enumerate({'dev':primary,'challenge':extra,'stress':stress}[a.suite]()):
        name='%02d'%n
        path=root/(name+'.wav')
        scale=0
        if text.startswith('[noise-'):
            x=np.zeros(16000*(1+n%4),np.float32)
            scale=(0,55,300,800,1400,25)[n%6]
        else:
            res=synth.generate(text+'。',sid=0,speed=speed)
            x=resample_poly(np.asarray(res.samples),16000,res.sample_rate)*32767
            if a.suite=='challenge' and n%2:
                scale=np.std(x)/(10**(21/20))
        y=x+np.random.default_rng(n+713).standard_normal(len(x))*scale
        pcm=np.clip(y,-32767,32767).astype(np.int16)
        wavfile.write(path,16000,pcm)
        if n==0:
            ref(pcm,root)
        manifest.append(dict(id=name,utterance=text,goal=ideal,speed=speed,noiseRms=float(scale),samples=len(pcm),
                  peak=int(np.max(np.abs(pcm))),sha256=hashlib.sha256(path.read_bytes()).hexdigest()))
        fixture.append('\t'.join((name,text,ideal or '-')))
    (root/'eval.tsv').write_text('\n'.join(fixture)+'\n')
    (root/'manifest.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+'\n')
    print('合成测试音频',len(manifest),'正向',sum(bool(x['goal']) for x in manifest),
          '峰值小于 50 的正向样本',sum(bool(x['goal']) and x['peak']<50 for x in manifest))

if __name__=='__main__':
    main()
