#!/usr/bin/env python3
"""Makes every icon of Sonora from design/icon.png. Run it after changing that picture: python3 design/icons.py   (needs python3-cairo)"""
import io, math, os, re, struct, cairo
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__))); os.chdir(ROOT)
SRC = cairo.ImageSurface.create_from_png('design/icon.png')
# The tile inside the picture: its middle, half its size, and the radius of its corners.
CX, CY, HALF, BEND = 626.0, 619.0, 548.0, 264.0
# The middle of the coloured sign.
MX, MY = 650.0, 615.0

def tile(cr, h):
    """The outline of the tile around 0,0."""
    r = BEND * h / HALF
    for i, (x, y) in enumerate(((h - r, r - h), (h - r, h - r), (r - h, h - r), (r - h, r - h))): cr.arc(x, y, r, (i - 1) * math.pi / 2, i * math.pi / 2)
    cr.close_path()

def shrink(s, n):
    """In halves, because one large step leaves jagged edges."""
    while s.get_width() > n:
        m = max(n, s.get_width() // 2); d = cairo.ImageSurface(cairo.FORMAT_ARGB32, m, m); c = cairo.Context(d)
        c.scale(m / s.get_width(), m / s.get_width()); c.set_source_surface(s); c.get_source().set_filter(cairo.FILTER_BILINEAR); c.paint(); s = d
    return s

def icon(n, close=1.0):
    """The tile with empty corners. `close` brings the sign nearer, for sizes where little can be seen."""
    m = n * 8 if n < 128 else 1024; s = cairo.ImageSurface(cairo.FORMAT_ARGB32, m, m); c = cairo.Context(s); c.translate(m / 2, m / 2); f = m / 2 / HALF
    c.save(); c.scale(f, f); tile(c, HALF); c.clip(); t = min(1, (close - 1) * 5); c.translate((MX - CX) * (1 - t), (MY - CY) * (1 - t)); c.scale(close, close); c.set_source_surface(SRC, -MX, -MY); c.paint(); c.restore()
    return shrink(s, n)

def png(s): b = io.BytesIO(); s.write_to_png(b); return b.getvalue()

FIT = 33 / 524
def full(n):
    """For Android, which cuts the shape itself: the colours at the edge of the tile go on to all sides. 33 of 108 parts around the middle are always visible."""
    k = FIT; w = 108 / k; data, st = SRC.get_data(), SRC.get_stride(); m = n * 2; out = bytearray(m * m * 4); lim = HALF - 14
    for y in range(m):
        for x in range(m):
            u, v = (x + .5) / m * w - w / 2, (y + .5) / m * w - w / 2
            # How far out this point is, counted in tiles: 1 is the edge.
            e = (abs(u / lim) ** 4.6 + abs(v / lim) ** 4.6) ** (1 / 4.6)
            if e > 1: u, v = u / e, v / e
            X, Y = u + CX - .5, v + CY - .5; i, j = int(X), int(Y); a, b = X - i, Y - j; o = j * st + i * 4; p = (y * m + x) * 4
            for q in range(3): out[p + q] = int((data[o + q] * (1 - a) + data[o + 4 + q] * a) * (1 - b) + (data[o + st + q] * (1 - a) + data[o + st + 4 + q] * a) * b + .5)
            out[p + 3] = 255
    return shrink(cairo.ImageSurface.create_for_data(out, cairo.FORMAT_ARGB32, m, m), n)

# The sign as a path in the coordinates of the picture.
SIGN = """M905,211 C937,203 963,222 963,250 L963,338 C963,370 943,391 913,398 L592,478 C690,510 800,535 875,576 C935,610 971,660 971,712 C971,775 925,825 862,862
    C805,896 750,914 682,937 C765,893 845,845 845,785 C845,735 785,708 735,693 L648,672 L648,868 C648,950 565,1024 465,1024 C385,1024 330,980 330,910 C330,825 425,752 535,752 C562,752 585,757 605,765
    L605,661 C530,640 470,622 435,594 C400,566 378,525 378,487 C378,385 470,325 560,298 Z"""

def outline(k, mid):
    """The sign in one colour, for places that allow no more: notifications and themed icons."""
    d = re.sub(r'([\d.]+),([\d.]+)', lambda m: f'{(float(m[1]) - MX) * k + mid:.2f},{(float(m[2]) - MY) * k + mid:.2f}', ' '.join(SIGN.split()))
    return f'    <path android:fillColor="#FFFFFF" android:pathData="{d}" />\n'

def vector(path, dp, view, body):
    open(path, 'w').write(f'<!-- Made by design/icons.py -->\n<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{dp}dp" android:height="{dp}dp" android:viewportWidth="{view}" android:viewportHeight="{view}">\n{body}</vector>\n')

def save(s, path): os.makedirs(os.path.dirname(path), exist_ok=True); s.write_to_png(path)

def setup():
    """The picture beside the first and last page of the Windows setup, as the plain BMP that NSIS wants."""
    w, h = 328, 628; s = cairo.ImageSurface(cairo.FORMAT_RGB24, w, h); c = cairo.Context(s)
    g = cairo.LinearGradient(0, 0, w, h)
    for at, col in ((0, (.38, .06, .62)), (.3, (.10, .04, .20)), (.7, (.05, .02, .09)), (1, (.72, .16, .30))): g.add_color_stop_rgb(at, *col)
    c.set_source(g); c.paint(); i = icon(176); c.set_source_surface(i, (w - 176) / 2, 150); c.paint()
    c.select_font_face('Noto Sans', cairo.FONT_SLANT_NORMAL, cairo.FONT_WEIGHT_BOLD); c.set_font_size(44); c.set_source_rgb(1, 1, 1); e = c.text_extents('Sonora'); c.move_to((w - e.width) / 2 - e.x_bearing, 392); c.show_text('Sonora')
    s.flush(); d, st = s.get_data(), s.get_stride(); row = (w * 3 + 3) // 4 * 4; body = bytearray()
    for y in reversed(range(h)):
        line = bytearray(b for x in range(w) for b in d[y * st + x * 4:y * st + x * 4 + 3]); body += line + bytes(row - len(line))
    open('windows/setup.bmp', 'wb').write(b'BM' + struct.pack('<IHHI', 54 + len(body), 0, 0, 54) + struct.pack('<IiiHHIIiiII', 40, w, h, 1, 24, 0, len(body), 5669, 5669, 0, 0) + body)

def small(n): return icon(n, 1.2 if n <= 24 else 1.1 if n <= 48 else 1.0)

if __name__ == '__main__':
    save(icon(512), 'desktop/icon.png'); save(icon(512), 'desktop/res/icon.png'); save(icon(192), 'desktop/res/logo.png')
    for n in (16, 20, 22, 24, 32, 40, 48, 64): save(small(n), f'desktop/res/tray/{n}.png')
    sizes = (16, 20, 24, 32, 40, 48, 64, 128, 256); pics = [png(small(n)) for n in sizes]; at = 6 + 16 * len(sizes); head = struct.pack('<HHH', 0, 1, len(sizes))
    for n, p in zip(sizes, pics): head += struct.pack('<BBBBHHII', n % 256, n % 256, 0, 0, 1, 32, len(p), at); at += len(p)
    open('windows/launcher/sonora.ico', 'wb').write(head + b''.join(pics)); setup()
    R = 'android/app/src/main/res/'
    save(full(432), R + 'drawable-xxxhdpi/ic_bg.png'); save(icon(192), R + 'drawable-xxxhdpi/logo.png')
    vector(R + 'drawable/ic_mono.xml', 108, 108, outline(FIT, 54)); vector(R + 'drawable/ic_note.xml', 24, 24, outline(22 / 816, 12))
