"""A tap-responsive synthetic canvas. No desktop, window, image or input APIs."""
import math
import struct
import zlib

W, H = 768, 432
INK = (14, 22, 37)
CARD = (20, 34, 51)
LIGHT = (232, 241, 241)
MUTED = (154, 180, 191)

# Small, self-drawn 5x7 bitmap alphabet: independent of fonts, rendering backends and OS.
FONT = {
'A':(14,17,17,31,17,17,17),'B':(30,17,17,30,17,17,30),'C':(14,17,16,16,16,17,14),
'D':(30,17,17,17,17,17,30),'E':(31,16,16,30,16,16,31),'F':(31,16,16,30,16,16,16),
'G':(14,17,16,23,17,17,15),'H':(17,17,17,31,17,17,17),'I':(14,4,4,4,4,4,14),
'J':(7,2,2,2,18,18,12),'K':(17,18,20,24,20,18,17),'L':(16,16,16,16,16,16,31),
'M':(17,27,21,21,17,17,17),'N':(17,25,21,21,19,17,17),'O':(14,17,17,17,17,17,14),
'P':(30,17,17,30,16,16,16),'Q':(14,17,17,17,21,18,13),'R':(30,17,17,30,20,18,17),
'S':(15,16,16,14,1,1,30),'T':(31,4,4,4,4,4,4),'U':(17,17,17,17,17,17,14),
'V':(17,17,17,17,17,10,4),'W':(17,17,17,21,21,21,10),'X':(17,17,10,4,10,17,17),
'Y':(17,17,10,4,4,4,4),'Z':(31,1,2,4,8,16,31),'0':(14,17,19,21,25,17,14),
'1':(4,12,4,4,4,4,14),'2':(14,17,1,2,4,8,31),'3':(30,1,1,14,1,1,30),
'4':(2,6,10,18,31,2,2),'5':(31,16,16,30,1,1,30),'6':(14,16,16,30,17,17,14),
'7':(31,1,2,4,8,8,8),'8':(14,17,17,14,17,17,14),'9':(14,17,17,15,1,1,14),
'/':(1,1,2,4,8,16,16),'-':(0,0,0,14,0,0,0),' ': (0,)*7
}


class Canvas:
    def __init__(self):
        self.data = bytearray(bytes(INK) * (W*H))

    def rect(self, x, y, w, h, color):
        left, right = max(0, x), min(W, x+w)
        if left >= right:
            return
        line = bytes(color) * (right-left)
        for row in range(max(0, y), min(H, y+h)):
            i = (row*W+left)*3
            self.data[i:i+len(line)] = line

    def pill(self, x, y, w, h, r, color):
        r = min(r, w//2, h//2)
        for i in range(h):
            dy = max(r-i-.5, i+.5-(h-r), 0)
            inset = round(r - math.sqrt(max(0, r*r-dy*dy)))
            self.rect(x+inset, y+i, w-2*inset, 1, color)

    def dot(self, x, y, r, color):
        self.pill(x-r, y-r, 2*r+1, 2*r+1, r, color)

    def line(self, x0, y0, x1, y1, color):
        n = max(abs(x1-x0), abs(y1-y0), 1)
        for i in range(n+1):
            self.rect(round(x0+(x1-x0)*i/n), round(y0+(y1-y0)*i/n), 1, 1, color)

    def label(self, x, y, text, scale, color):
        for ch in text:
            for row, bits in enumerate(FONT[ch]):
                for col in range(5):
                    if bits & (16 >> col):
                        self.rect(x+scale*col, y+scale*row, scale, scale, color)
            x += scale*6

    def png(self, rect=(0, 0, W, H)):
        x, y, width, height = rect
        def chunk(kind, payload):
            return (struct.pack('!I', len(payload)) + kind + payload +
                    struct.pack('!I', zlib.crc32(kind+payload)))
        scanlines = b''.join(b'\0' + self.data[(row*W+x)*3:(row*W+x+width)*3]
                             for row in range(y, y+height))
        return (b'\x89PNG\r\n\x1a\n' +
                chunk(b'IHDR', struct.pack('!IIBBBBB', width, height, 8, 2, 0, 0, 0)) +
                chunk(b'IDAT', zlib.compress(scanlines, 4)) + chunk(b'IEND', b''))


class DemoSurface:
    """One local UI with two color controls, a tap pad and a visible event counter."""
    def __init__(self):
        self.warm = False
        self.last = None
        self.count = 0
        self.cached = None
        self._canvas = None

    def tap(self, x, y):
        px, py = round(x*(W-1)), round(y*(H-1))
        if 338 <= py < 385:
            if 46 <= px < 226:
                self.warm = False
            elif 236 <= px < 416:
                self.warm = True
        self.last = (px, py)
        self.count = (self.count + 1) % 1000000
        self.cached = None
        self._canvas = None

    def render(self, can_input):
        if self._canvas is not None:
            return self._canvas
        cv = Canvas()
        accent = (255, 185, 104) if self.warm else (110, 235, 204)
        dim = (174, 112, 65) if self.warm else (59, 153, 150)
        cv.dot(38, 35, 8, accent)
        cv.label(58, 27, 'HOSHINO / LOCAL STUDIO', 2, LIGHT)
        cv.pill(560, 18, 177, 33, 16, CARD)
        cv.dot(578, 34, 4, accent)
        cv.label(593, 29, 'PAIRED DEMO', 2, MUTED)
        cv.rect(30, 65, 708, 1, (48, 66, 82))
        cv.label(34, 84, 'SIGNAL PAD', 4, LIGHT)
        cv.label(36, 122, 'TAP TO MOVE THE CURSOR' if can_input else 'VIEW ONLY / TAP DISABLED', 2, MUTED)
        cv.pill(30, 162, 708, 154, 16, CARD)
        # A synthetic, plotted waveform gives the viewer an obvious point of reference.
        for x in range(54, 720, 24):
            for y in range(182, 297, 22):
                cv.rect(x, y, 2, 2, (52, 75, 88))
        last = None
        for x in range(50, 718):
            t = (x-50)/668
            y = int(239+42*math.sin(t*13)*math.sin(math.pi*t)**2+
                    8*math.sin(29*t)*math.sin(math.pi*t)**2)
            if last is not None:
                cv.line(x-1, last+1, x, y+1, dim)
                cv.line(x-1, last, x, y, accent)
            last = y
        cv.pill(46, 338, 180, 47, 20, accent if not self.warm else CARD)
        cv.pill(236, 338, 180, 47, 20, accent if self.warm else CARD)
        cv.label(111, 354, 'COOL', 2, INK if not self.warm else MUTED)
        cv.label(301, 354, 'GOLD', 2, INK if self.warm else MUTED)
        cv.label(496, 349, 'TAPS', 2, MUTED)
        cv.label(568, 344, f'{self.count:06d}', 3, LIGHT)
        cv.label(34, 405, 'TEST CANVAS ONLY / NO DESKTOP ACCESS', 1, MUTED)
        if self.last is not None:
            x, y = self.last
            cv.dot(x, y, 9, INK)
            cv.dot(x, y, 7, LIGHT)
            cv.dot(x, y, 4, accent)
        self._canvas = cv
        return cv

    def frame(self, can_input):
        if self.cached is None:
            self.cached = self.render(can_input).png()
        assert len(self.cached) <= 2*1024*1024
        return self.cached


def dirty_rectangle(before, after):
    """Exact bounding rectangle. Compare unchanged rows in the C bytearray fast path."""
    row_bytes = W*3
    xmin, ymin, xmax, ymax = W, H, -1, -1
    for y in range(H):
        i = y*row_bytes
        a, b = before[i:i+row_bytes], after[i:i+row_bytes]
        if a == b:
            continue
        left = next(x for x in range(0, row_bytes, 3) if a[x:x+3] != b[x:x+3])//3
        right = next(x for x in range(row_bytes-3, -1, -3) if a[x:x+3] != b[x:x+3])//3
        xmin, ymin, xmax, ymax = min(xmin, left), min(ymin, y), max(xmax, right), y
    return None if xmax < 0 else (xmin, ymin, xmax-xmin+1, ymax-ymin+1)
