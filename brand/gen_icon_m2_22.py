#!/usr/bin/env python3
"""m2.22 图标生成器：Hoshino 标志（两根竖杆 = H，中间四角星 = 横杠）用几何、圆角、分块留缝、两色蓝渐变重绘。

所有几何都在 48×48 标志坐标系里定义，一处改动同时生成：
  launcher 前景 / 单色层 / 网格背景、应用内彩色与单色标志、启动页静态与动画图标。
运行：python3 brand/gen_icon_m2_22.py（在仓库根目录）。Compose 端 HoshinoMark 使用同一组路径（见 Common.kt）。
"""
import os

RES = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res")

# ---- 几何（48 坐标系）----
BAR_W, BAR_TOP, BAR_BOTTOM, BAR_R = 7.0, 7.0, 41.0, 2.4
BARS = [8.5, 32.5]                       # 两根竖杆左边 x
CX = CY = 24.0
TIP_V = 12.5                             # 上/下尖距中心 12.5
TIP_H = 6.4                              # 左/右尖距中心 6.4（与竖杆留 2.1 的缝）
K = 3.0                                  # 内凹控制点离中心的偏移（越大星越饱满、越几何）
GAP = 0.55                               # 四块星片各自沿对角线外移 → 轴向缝宽 1.1

# 渐变：左上浅天蓝 → 右下系统蓝（整枚标志共用同一条渐变轴，各块颜色连续）
G_START, G_END = (8.0, 7.0), (40.0, 41.0)
C_START, C_END = "#FF6CC6FF", "#FF0A6CF0"
SHADOW = "#38000000"


def bar_path(x):
    r, t, b, w = BAR_R, BAR_TOP, BAR_BOTTOM, BAR_W
    return (f"M{x+r:.2f},{t} L{x+w-r:.2f},{t} Q{x+w:.2f},{t} {x+w:.2f},{t+r:.2f} L{x+w:.2f},{b-r:.2f} "
            f"Q{x+w:.2f},{b} {x+w-r:.2f},{b} L{x+r:.2f},{b} Q{x:.2f},{b} {x:.2f},{b-r:.2f} L{x:.2f},{t+r:.2f} Q{x:.2f},{t} {x+r:.2f},{t} Z")


def star_pieces():
    out = []
    for sx, sy in [(1, -1), (1, 1), (-1, 1), (-1, -1)]:
        dx, dy = sx * GAP, sy * GAP
        c = (CX + dx, CY + dy)
        tv = (CX + dx, CY + sy * TIP_V + dy)          # 竖向尖
        th = (CX + sx * TIP_H + dx, CY + dy)          # 横向尖
        q = (CX + sx * K + dx, CY + sy * K + dy)      # 内凹控制点
        out.append(f"M{c[0]:.2f},{c[1]:.2f} L{tv[0]:.2f},{tv[1]:.2f} Q{q[0]:.2f},{q[1]:.2f} {th[0]:.2f},{th[1]:.2f} Z")
    return out


PIECES = [bar_path(x) for x in BARS] + star_pieces()


def grad_fill(indent):
    p = " " * indent
    return (f"{p}<aapt:attr name=\"android:fillColor\">\n"
            f"{p}    <gradient android:type=\"linear\" android:startX=\"{G_START[0]}\" android:startY=\"{G_START[1]}\" "
            f"android:endX=\"{G_END[0]}\" android:endY=\"{G_END[1]}\" android:startColor=\"{C_START}\" android:endColor=\"{C_END}\" />\n"
            f"{p}</aapt:attr>\n")


def paths(indent, mode, pieces=PIECES):
    """mode: gradient（带轻投影）| mono（纯白）| flat:<color>"""
    p = " " * indent
    s = ""
    if mode == "gradient":
        s += f"{p}<group android:translateY=\"0.7\">\n"
        for d in pieces:
            s += f"{p}    <path android:fillColor=\"{SHADOW}\" android:pathData=\"{d}\" />\n"
        s += f"{p}</group>\n"
        for d in pieces:
            s += f"{p}<path android:pathData=\"{d}\">\n" + grad_fill(indent + 4) + f"{p}</path>\n"
    else:
        color = "#FFFFFFFF" if mode == "mono" else mode.split(":", 1)[1]
        for d in pieces:
            s += f"{p}<path android:fillColor=\"{color}\" android:pathData=\"{d}\" />\n"
    return s


HDR = '<?xml version="1.0" encoding="utf-8"?>\n'
NS = 'xmlns:android="http://schemas.android.com/apk/res/android"'
NS_AAPT = 'xmlns:aapt="http://schemas.android.com/aapt"'


def write(name, text):
    with open(os.path.join(RES, name), "w") as f:
        f.write(text)
    print("wrote", name)


def launcher_layer(mode, comment):
    # 108dp 画布；标志 48 单位 × 1.25 = 60dp 居中（translate 24），最远角离中心 ≈29dp < 33dp 安全半径
    return (HDR + f"<!-- {comment} -->\n"
            f"<vector {NS} {NS_AAPT}\n    android:width=\"108dp\"\n    android:height=\"108dp\"\n"
            f"    android:viewportWidth=\"108\"\n    android:viewportHeight=\"108\">\n"
            f"    <group android:scaleX=\"1.25\" android:scaleY=\"1.25\" android:translateX=\"24\" android:translateY=\"24\">\n"
            + paths(8, mode) + "    </group>\n</vector>\n")


def background():
    lines = []
    for c in range(-108, 109, 9):           # 两个方向的 45° 细线，间距 9
        lines.append(f"M{c},0 L{c+108},108")
        lines.append(f"M{c},108 L{c+108},0")
    grid = " ".join(lines)
    return (HDR + "<!-- Adaptive icon 背景：近黑 #121214 + 极淡的斜向细网格（参考 m2.22 图标方向） -->\n"
            f"<vector {NS}\n    android:width=\"108dp\"\n    android:height=\"108dp\"\n"
            "    android:viewportWidth=\"108\"\n    android:viewportHeight=\"108\">\n"
            "    <path android:fillColor=\"#FF121214\" android:pathData=\"M0,0 L108,0 L108,108 L0,108 Z\" />\n"
            f"    <path android:strokeColor=\"#0DFFFFFF\" android:strokeWidth=\"0.3\" android:pathData=\"{grid}\" />\n"
            "</vector>\n")


def mark(mode, comment, tint=False):
    t = '\n    android:tint="?android:attr/colorControlNormal"' if tint else ""
    return (HDR + f"<!-- {comment} -->\n<vector {NS} {NS_AAPT}\n    android:width=\"48dp\"\n    android:height=\"48dp\"\n"
            f"    android:viewportWidth=\"48\"\n    android:viewportHeight=\"48\"{t}>\n" + paths(4, mode) + "</vector>\n")


def splash_static():
    return (HDR + "<!-- 启动页图标（API < 31）：m2.22 几何标志，蓝色渐变 -->\n"
            f"<vector {NS} {NS_AAPT}\n    android:width=\"288dp\"\n    android:height=\"288dp\"\n"
            "    android:viewportWidth=\"288\"\n    android:viewportHeight=\"288\">\n"
            "    <group android:scaleX=\"3\" android:scaleY=\"3\" android:translateX=\"72\" android:translateY=\"72\">\n"
            + paths(8, "gradient") + "    </group>\n</vector>\n")


def splash_animated():
    bars, star = PIECES[:2], PIECES[2:]
    return (HDR + "<!-- 启动页动画图标（API 31+）：竖杆静止，四块星片旋转放大合拢（约 700ms） -->\n"
            f"<animated-vector {NS}\n    {NS_AAPT}>\n    <aapt:attr name=\"android:drawable\">\n"
            "        <vector\n            android:width=\"288dp\"\n            android:height=\"288dp\"\n"
            "            android:viewportWidth=\"288\"\n            android:viewportHeight=\"288\">\n"
            "            <group android:scaleX=\"3\" android:scaleY=\"3\" android:translateX=\"72\" android:translateY=\"72\">\n"
            + paths(16, "gradient", bars) +
            "                <group android:name=\"star\" android:pivotX=\"24\" android:pivotY=\"24\" android:scaleX=\"0\" android:scaleY=\"0\">\n"
            + paths(20, "gradient", star) +
            "                </group>\n            </group>\n        </vector>\n    </aapt:attr>\n"
            "    <target android:name=\"star\">\n        <aapt:attr name=\"android:animation\">\n"
            "            <set android:ordering=\"together\">\n"
            "                <objectAnimator android:duration=\"560\" android:startOffset=\"120\" android:interpolator=\"@android:interpolator/overshoot\" android:propertyName=\"scaleX\" android:valueFrom=\"0\" android:valueTo=\"1\" android:valueType=\"floatType\" />\n"
            "                <objectAnimator android:duration=\"560\" android:startOffset=\"120\" android:interpolator=\"@android:interpolator/overshoot\" android:propertyName=\"scaleY\" android:valueFrom=\"0\" android:valueTo=\"1\" android:valueType=\"floatType\" />\n"
            "                <objectAnimator android:duration=\"680\" android:interpolator=\"@android:interpolator/fast_out_slow_in\" android:propertyName=\"rotation\" android:valueFrom=\"-90\" android:valueTo=\"0\" android:valueType=\"floatType\" />\n"
            "            </set>\n        </aapt:attr>\n    </target>\n</animated-vector>\n")


if __name__ == "__main__":
    write("drawable/ic_launcher_foreground.xml", launcher_layer("gradient", "Adaptive icon 前景（m2.22）：H 竖杆 + 四分块星，圆角几何、块间留缝、浅天蓝→系统蓝渐变与轻投影；108dp 画布，60dp 标志居中，在 66dp 安全区内"))
    write("drawable/ic_launcher_monochrome.xml", launcher_layer("mono", "Android 13 主题图标（monochrome）：与前景同形的单色版"))
    write("drawable/ic_launcher_background.xml", background())
    write("drawable/ic_hoshino_mark.xml", mark("gradient", "Hoshino Harness 标志（彩色版，m2.22）：竖杆 + 四分块星，统一蓝色渐变"))
    write("drawable/ic_hoshino_mark_mono.xml", mark("mono", "单色版（currentColor 语义）：通过 android:tint 跟随主题", tint=True))
    write("drawable/ic_hoshino_splash.xml", splash_static())
    write("drawable/avd_hoshino_splash.xml", splash_animated())
    # 供 Compose HoshinoMark 复制的路径
    print("\nCompose paths:")
    for d in PIECES:
        print(' "' + d + '",')
