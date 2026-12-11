#!/usr/bin/env python3
"""Original small felt companions, rendered completely offline.

To rebuild the APK's 192 px WebP assets, run python3 tools/generate-squad-felt-avatars.py
from the checkout (Python 3, NumPy and Pillow with WebP support). The assets are committed;
an Android build never runs this script. No reference images, models, fonts or downloads
are used in the artwork. The look is made from softened implicit shapes, broad key and
bounce lighting, felt gradients, surface fibers and a handful of dimensional stitches.
"""
from pathlib import Path
import argparse
import math
import numpy as np
from PIL import Image, ImageDraw

EDGE = 256.0
N = 720
ratio = N / EDGE
axis = (np.arange(N, dtype=np.float32) + .5) / ratio
X, Y = np.meshgrid(axis, axis)
root = Path(__file__).resolve().parents[1]


def rgb(hex_value):
    return np.array(
        [int(hex_value[i:i + 2], 16) for i in (0, 2, 4)], dtype=np.float32
    )


def oval(cx, cy, a, b, tilt=0):
    theta = math.radians(tilt)
    co, si = math.cos(theta), math.sin(theta)
    dx, dy = X - cx, Y - cy
    return 1.0 - ((co * dx + si * dy) / a) ** 2 - ((-si * dx + co * dy) / b) ** 2


def puff(a, b, spread=.24):
    gap = np.maximum(spread - abs(a - b), 0)
    return np.maximum(a, b) + gap * gap / (4 * spread)


def cloud():
    phi = oval(119, 142, 84, 52, 1)
    phi = puff(phi, oval(71, 126, 34, 40, 7), .30)
    phi = puff(phi, oval(112, 96, 48, 49, -9), .32)
    phi = puff(phi, oval(169, 114, 47, 53, 18), .34)
    return puff(phi, oval(190, 139, 33, 44, -8), .28)


def bean():
    phi = puff(oval(106, 118, 55, 69, -16), oval(153, 139, 59, 56, -28), .4)
    nook = oval(170, 68, 55, 31, 12)
    return -puff(-phi, nook, .25)


def star():
    x, y = X - 128, Y - 125
    theta = np.arctan2(y, x) + 1.60
    # A rounded cushion, not five straight cone-shaped points.
    radius = 74 + 20 * np.cos(5 * (theta + .09)) + 3.25 * np.cos(10 * (theta + .09))
    return 1.0 - (np.hypot(x, y) / radius) ** 2


def drop():
    theta = -.24
    x, y = X - 127, Y - 125
    u, v = x * math.cos(theta) + y * math.sin(theta), -x * math.sin(theta) + y * math.cos(theta)
    spread = (1 + np.clip(v / 91.0, -1, 1) * .39) * 64.5
    return 1.0 - (u / spread) ** 2 - (v / 85) ** 2


def pillow():
    theta = -.21
    x, y = X - 127, Y - 125
    u, v = x * math.cos(theta) + y * math.sin(theta), -x * math.sin(theta) + y * math.cos(theta)
    return 1.0 - (abs(u + v * .02) / 73) ** 3.9 - (abs(v + u * .08) / 59) ** 3.2


def twilight():
    # Low, wide domed teacake. Central crease is only in the fabric, not a facial mark.
    return puff(oval(128, 136, 86, 55, 1), oval(118, 108, 66, 54, -15), .34)


def smooth_noise(rng, size):
    v = rng.normal(0, 1, (size, size)).astype(np.float32)
    return np.asarray(Image.fromarray(v).resize((N, N), Image.Resampling.BICUBIC))


def surface(phi, colour, shade, rim, light, tint, seed, floor=196):
    rng = np.random.default_rng(seed)
    big = smooth_noise(rng, 21)
    lumps = smooth_noise(rng, 73)
    grain = smooth_noise(rng, 238)
    lint = rng.normal(0, 1, (N, N)).astype(np.float32)
    phi = phi + .0068 * big + .0052 * lumps + .0023 * grain
    lift = 62 * np.sqrt(np.maximum(phi, .000001))
    dy, dx = np.gradient(lift, 1 / ratio)
    normaliser = np.sqrt(1 + dx * dx + dy * dy)
    nx, ny, nz = -dx / normaliser, -dy / normaliser, 1 / normaliser
    # Broad upper-left key, dim warm right bounce, and thickness/fuzz at the terminator.
    key = np.clip(-.52 * nx - .60 * ny + .61 * nz, -.17, 1.0)
    scatter = .33 + .67 * np.power(np.clip((key + .17) / 1.17, 0, 1), .80)
    bounce = np.maximum(.64 * nx + .34 * ny + .62 * nz, 0)
    grazing = np.power(1.0 - nz, 2.1)
    fuzz = np.clip(.031 * big + .027 * lumps + .046 * grain + .016 * lint, -.17, .19)
    lit = np.clip(scatter + fuzz, 0, 1)
    vel = rgb(shade) + (rgb(colour) - rgb(shade)) * lit[..., None]
    vel += ((rgb(rim) - rgb(colour)) * (.28 * grazing * bounce)[..., None])
    vel = np.clip(vel + 15 * (np.maximum(key, 0) ** 4)[..., None], 0, 255)
    # Colored bounce fills the shadow side without making the coat look metallic.
    d = np.clip(np.hypot((X - 102) * .91, (Y - 62) * .70) / 189, 0, 1)
    bg = rgb(light) + (rgb(tint) - rgb(light)) * (d ** 1.23)[..., None]
    sh = np.exp(-(((X - 132) / 61) ** 2 + ((Y - (floor + 2)) / 7.5) ** 2) / 2)
    sh2 = np.exp(-(((X - 130) / 45) ** 2 + ((Y - floor) / 3.3) ** 2) / 2)
    bg = bg - (21 * sh + 15 * sh2)[..., None]
    dy2, dx2 = np.gradient(phi, 1 / ratio)
    dist = phi / (np.hypot(dx2, dy2) + .0001)
    alpha = np.clip(.5 + dist * .92 + .06 * grain, 0, 1)
    under = np.clip(bg * (1 - alpha[..., None]) + vel * alpha[..., None], 0, 255).astype(np.uint8)
    # Short filaments follow the surface, and a few catch light beyond the edge.
    im = Image.fromarray(under)
    rgba = ImageDraw.Draw(im, "RGBA")
    for j, i in zip(rng.integers(6, N - 6, N * 27), rng.integers(6, N - 6, N * 27)):
        depth = float(dist[j, i])
        if depth < -.69:
            continue
        near = depth < 1.42
        if depth < 0 and rng.random() < .58:
            continue
        edge_angle = math.atan2(float(dy2[j, i]), float(dx2[j, i]))
        turn = edge_angle + (math.pi if near else math.pi / 2) + rng.normal(0, .65)
        length = rng.uniform(.45, 2.7) * ratio * (1.08 if near else .59)
        sx, sy = math.cos(turn) * length, math.sin(turn) * length
        ex = rng.choice((-16, 6, 17, 40), p=(.24, .17, .43, .16))
        hue = tuple(np.clip(vel[j, i] + ex, 0, 255).astype(int))
        rgba.line([(int(i),int(j)), (round(i + .5 * sx + .29 * sy),round(j + .46 * sy)),
                   (round(i + sx), round(j + sy))], (*hue, 142 if near else 110), width=1)
    return im


def layer(im, mask, col, opacity=1):
    # Antialias thin rounded accessories at our high rendering resolution.
    a = Image.fromarray(np.round(np.clip(mask * opacity, 0, 1) * 255).astype(np.uint8))
    im.paste(tuple(int(x) for x in rgb(col)), (0, 0, N, N), a)


def patch(im, cx, cy, a, b, angle, colour, glint, shade):
    ellipse = oval(cx, cy, a, b, angle)
    shadow = np.clip((oval(cx + .5, cy + 1.45, a + 1.1, b + 1.3, angle) + .05) * 2.1, 0, 1)
    layer(im, shadow, shade, .22)
    layer(im, (ellipse + .025) * (min(a,b) * 1.7), colour)
    hi = oval(cx - a * .14, cy - b * .27, a * .62, b * .67, angle)
    layer(im, np.clip(hi, 0, 1) ** .7, glint, .53)


def doteye(im, cx, cy, a, b, angle, ink, spark, seat):
    # Very small satin embroidery with a little thread sheen, no white eyeball.
    patch(im, cx, cy, a, b, angle, ink, spark, seat)
    glimmer = oval(cx - a * .25, cy - b * .33, max(1.0,a * .24), max(.70,b * .14), angle)
    layer(im, np.clip(glimmer, 0, 1), spark, .66)


def stitch(im, points, col, width, underlay=None):
    pixels = [(round(x * ratio), round(y * ratio)) for x,y in points]
    d = ImageDraw.Draw(im,"RGBA")
    if underlay:
        d.line([(x+1,y+2) for x,y in pixels],underlay,width=round((width+.95)*ratio),joint="curve")
    thick = round(width*ratio)
    d.line(pixels,col,width=thick,joint="curve")
    for x,y in (pixels[0],pixels[-1]):
        r = thick//2
        d.ellipse((x-r,y-r,x+r,y+r),fill=col)


def embroider(im, motif):
    if motif == "cloud":
        for x, y in ((108,130), (148,129)):
            doteye(im,x,y,5.2,6.7,-9,"192637","7797C0","284268")
        # Single honey-yellow button at the top of the head.
        patch(im,142,83,9,8,-12,"FFD780","FFF2BA","595B75")
        for x,y in ((140,82),(144,84)): patch(im,x,y,1.1,.96,0,"9E683A","CB965F","9E683A")
    elif motif == "bean":
        for x,y,b in ((110,118,6.5),(146,127,7.2)):
            doteye(im,x,y,5.0,b,7,"173C32","608C73","316F5D")
        # An unobtrusive stitched pair, pressed lightly into the lower cheek.
        stitch(im,[(153,151),(157,154),(162,154)],"#A5EDD0",1.85)
    elif motif == "star":
        doteye(im,106,127,5.2,7.3,-9,"4B3521","C2954C","A77124")
        stitch(im,[(140,133),(142,129),(145,128),(148,130),(150,134)],
               "#503620",3.1,(156,103,29,95))
    elif motif == "drop":
        for x,y in ((109,132),(139,127)):
            doteye(im,x,y,5.0,6.6,-13,"5E2E45","AD7084","A24561")
        patch(im,155,111,7,3.6,-50,"F798AF","FFDCE6","AC516B")
    elif motif == "pillow":
        for x,y in ((108,123),(146,121)):
            doteye(im,x,y,5.1,6.3,-3,"512E29","C3846B","B4674E")
        # Three softly raised linen stitches off the cheek; not around the rim.
        for n in range(3):
            stitch(im,[(159+3*n,147-3*n),(163+3*n,150-3*n)],"#FAD3A9",1.55,
                   (140,62,27,76))
    elif motif == "twilight":
        for x,y in ((108,119),(150,121)):
            doteye(im,x,y,5.1,6.65,2,"2C2244","906DB8","463568")
        # Slim embroidered frames in muted lavender, not modern glossy sunglasses.
        m = ImageDraw.Draw(im,"RGBA")
        for x,y in ((108,119),(150,121)):
            box = (int((x-14)*ratio),int((y-12.5)*ratio),int((x+14)*ratio),int((y+12.5)*ratio))
            m.rounded_rectangle(box, radius=round(8.5*ratio),outline="#A9A6E2",width=round(2.55*ratio))
        stitch(im,[(122,118),(126,116.5),(131,116.5),(136,119)],"#A9A6E2",2.4)


SPECS = [
    ("clouddot", "晴蓝", cloud, "cloud", "80BCFF","3563AD","ACD9FF","EDF5FF","CFDDF3", 33, 192),
    ("mintdot", "薄荷", bean, "bean", "87E7BA","337C64","B6F5D4","EAF5EF","D0EADC", 65, 194),
    ("stardot", "星糖", star, "star", "FFDA72","BA741F","FFF2AD","FFF9E6","F4E6BD", 145, 194),
    ("rosedot", "桃露", drop, "drop", "FFA2B6","BA4F75","FFC9D2","FFF1F5","F2D6E4", 5, 206),
    ("pillowdot", "暖橘", pillow, "pillow", "FBB17F","BB6045","FFD4A5","FFF2E8","F3D8CA", 94, 198),
    ("duskdot", "暮紫", twilight, "twilight", "A489DA","51427E","D5BAF6","F2ECFA","DDDAF3", 51, 194),
]


def save(output):
    output.mkdir(parents=True, exist_ok=True)
    for key, _, shape, motif, *rest in SPECS:
        im = surface(shape(), *rest)
        embroider(im, motif)
        im.resize((192,192),Image.Resampling.LANCZOS).save(
            output / f"squad_portrait_{key}.webp", lossless=False, quality=91, method=6
        )


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--output", type=Path, default=root/"app/src/main/res/drawable-nodpi")
    save(p.parse_args().output)
