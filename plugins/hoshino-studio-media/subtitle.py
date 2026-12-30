"""Render SRT subtitles to an FFconcat file of transparent, shaped PNG overlays."""
from PIL import Image, ImageDraw, ImageFont
import sys, os, json, re
from pathlib import Path


def timestamp(s):
    h, m, s, ms = (int(x) for x in re.split('[:,.]', s))
    if m > 59 or s > 59 or ms > 999:
        raise ValueError('invalid cue time')
    return h * 3600 + m * 60 + s + ms / 1000


def parse(text, duration):
    prev = 0
    for block in re.split(r'\n\s*\n', text.strip().replace('\r', '')):
        lines = block.splitlines()
        if lines[0].strip().isdecimal():
            lines.pop(0)
        head = re.fullmatch(r'\s*(\d{1,3}:\d\d:\d\d[.,]\d{3})\s+-->\s+(\d{1,3}:\d\d:\d\d[.,]\d{3})\s*', lines[0])
        if not head or len(lines) < 2:
            raise ValueError('expected SRT')
        start, end = map(timestamp, head.groups())
        if end <= start or start < prev:
            raise ValueError('overlap or invalid range')
        if start >= duration:
            break
        if start > prev:
            yield start - prev, ''
        line = re.sub(r'</?[ibu]>', '', '\n'.join(lines[1:]))
        if len(line) > 300:
            raise ValueError('subtitle too long')
        yield min(duration, end) - start, line
        prev = end
    if prev < duration:
        yield duration - prev, ''


def main(config):
    w, h = config['width'], config['height']
    duration, fps = config['duration'], config['fps']
    path = Path(config['path'])
    if path.stat().st_size > 512 * 1024:
        raise ValueError('SRT too large')
    text = path.read_text('utf-8-sig')
    font_file = '/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc'
    font = ImageFont.truetype(font_file, max(13, round(min(w, h) * .049)), index=2)
    f = ['ffconcat version 1.0']
    bottom = round(h * .82)
    height = min(h, font.size * 6)
    count = 0
    for i, (dt, line) in enumerate(parse(text, duration)):
        if i >= 1600:
            raise ValueError('subtitle budget')
        image = Image.new('RGBA', (w, height))
        if line:
            draw = ImageDraw.Draw(image)
            lines, part = [], ''
            for ch in line:
                if ch == '\n' or draw.textlength(part + ch, font=font) > w * .87:
                    lines.append(part)
                    part = ''
                if ch != '\n':
                    part += ch
            lines.append(part)
            if len(lines) > 3:
                raise ValueError('more than three display lines')
            for j, segment in enumerate(reversed(lines)):
                y = height - font.size * (.8 + j * 1.35)
                draw.text((w / 2, y), segment, anchor='mm', font=font, fill='#ffffff',
                          stroke_width=max(1, font.size // 16), stroke_fill='#071020ed')
            count += 1
        name = 'overlay%04d.png' % i
        image.save(name, compress_level=1)
        f.extend(['file ' + name, 'option framerate %.8f' % fps, 'duration %.8f' % dt])
    if not count:
        raise ValueError('no visible subtitle')
    f.extend(['file ' + name, 'option framerate %.8f' % fps])
    Path('cues.ffconcat').write_text('\n'.join(f) + '\n', encoding='ascii')
    print(json.dumps({'y': bottom - height, 'cues': count}))


if __name__ == '__main__':
    main(json.load(sys.stdin))
