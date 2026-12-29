# OpenHarness "Le Pont" monochrome icon generator.
# Encre (#0C0D11) rounded tile, white monochrome mark: two stems and the arch
# in a single colour (no gradient, no coloured tile). Pure Python (no
# dependency): writes RGBA PNGs into build/icon/ and the NSIS installer header
# bitmap build/installerHeader.bmp.

import math
import os
import struct
import zlib

INK = (12, 13, 17)
WHITE = (255, 255, 255)


def png_chunk(kind, data):
    return len(data).to_bytes(4, 'big') + kind + data + zlib.crc32(kind + data).to_bytes(4, 'big')


def write_png(path, size, rows):
    raw = b''.join(b'\x00' + b''.join(struct.pack('4B', *p) for p in row) for row in rows)
    png = b'\x89PNG\r\n\x1a\n'
    png += png_chunk(b'IHDR', struct.pack('>IIBBBBB', size, size, 8, 6, 0, 0, 0))
    png += png_chunk(b'IDAT', zlib.compress(raw, 9))
    png += png_chunk(b'IEND', b'')
    with open(path, 'wb') as f:
        f.write(png)


def in_tile(x, y, size, radius):
    if x < 0 or y < 0 or x >= size or y >= size:
        return False
    cx = radius if x < radius else (size - radius if x >= size - radius else x)
    cy = radius if y < radius else (size - radius if y >= size - radius else y)
    return (x - cx) ** 2 + (y - cy) ** 2 <= radius ** 2


def dist_segment(px, py, ax, ay, bx, by):
    vx, vy = bx - ax, by - ay
    wx, wy = px - ax, py - ay
    length2 = vx * vx + vy * vy
    t = 0.0 if length2 == 0 else max(0.0, min(1.0, (wx * vx + wy * vy) / length2))
    dx, dy = px - (ax + t * vx), py - (ay + t * vy)
    return math.hypot(dx, dy)


def arch_nearest(px, py):
    # Quadratic Bezier M180 288 Q256 196 332 288, sampled as short segments.
    if px < 150.0 or px > 362.0 or py < 196.0 or py > 314.0:
        return 1e9
    prev = (180.0, 288.0)
    best = 1e9
    steps = 20
    for i in range(1, steps + 1):
        t = i / steps
        mt = 1.0 - t
        qx = mt * mt * 180 + 2 * mt * t * 256 + t * t * 332
        qy = mt * mt * 288 + 2 * mt * t * 196 + t * t * 288
        d = dist_segment(px, py, prev[0], prev[1], qx, qy)
        if d < best:
            best = d
        prev = (qx, qy)
    return best


def mark_white(sx, sy, optical=False):
    """True when unit-square point (sx, sy) lies on the white monochrome mark."""
    x, y = sx * 512.0, sy * 512.0
    stem_half = 34.0 if optical else 28.0
    arch_half = 29.0 if optical else 24.0
    if 90.0 <= y <= 422.0:
        for cx in (180.0, 332.0):
            if abs(x - cx) <= stem_half and dist_segment(x, y, cx, 112.0, cx, 400.0) <= stem_half:
                return True
    return arch_nearest(x, y) <= arch_half


def tile_pixel(sx, sy, optical=False):
    """Colour at unit-square point (sx, sy), or None outside the rounded tile."""
    x, y = sx * 512.0, sy * 512.0
    if not in_tile(x, y, 512.0, 116.0):
        return None
    return WHITE if mark_white(sx, sy, optical) else INK


def render(size):
    ss = 4 if size <= 128 else 3
    optical = size <= 24
    inv = 1.0 / ss
    rows = []
    for py in range(size):
        row = []
        for px in range(size):
            rs = gs = bs = 0
            hits = 0
            for j in range(ss):
                for i in range(ss):
                    col = tile_pixel((px + (i + 0.5) * inv) / size, (py + (j + 0.5) * inv) / size, optical)
                    if col is not None:
                        rs += col[0]
                        gs += col[1]
                        bs += col[2]
                        hits += 1
            if hits == 0:
                row.append((0, 0, 0, 0))
            else:
                row.append((rs // hits, gs // hits, bs // hits, (255 * hits + ss * ss // 2) // (ss * ss)))
        rows.append(row)
    return rows


os.makedirs('build/icon', exist_ok=True)
for size in (16, 24, 32, 48, 64, 128, 256, 512):
    write_png(f'build/icon/{size}.png', size, render(size))
print('icons written:', sorted(os.listdir('build/icon')))


# --- Installer header bitmap (NSIS MUI_HEADERIMAGE_BITMAP, 150x57 BMP) ---
# 24-bit BMP on Encre: the white monochrome Le Pont mark, no coloured tile.
def write_bmp_150x57(path):
    w, h = 150, 57
    pixels = [[INK for _ in range(w)] for _ in range(h)]
    mark = 45
    ox, oy = 14, 6
    for py in range(mark):
        for px in range(mark):
            hits = 0
            for j in range(3):
                for i in range(3):
                    if mark_white((px + (i + 0.5) / 3.0) / mark, (py + (j + 0.5) / 3.0) / mark):
                        hits += 1
            if hits:
                v = 255
                level = v * hits // 9
                pixels[oy + py][ox + px] = (level, level, level)

    row_size = ((w * 3 + 3) // 4) * 4
    data = bytearray()
    for y in range(h - 1, -1, -1):  # BMP rows are stored bottom-up.
        row = bytearray()
        for x in range(w):
            r, g, b = pixels[y][x]
            row += bytes([b, g, r])
        data += bytes(row) + b'\x00' * (row_size - len(row))
    off = 14 + 40
    fh = struct.pack('<2sIHHI', b'BM', len(data) + off, 0, 0, off)
    ih = struct.pack('<IiiHHIIiiII', 40, w, -h, 1, 24, 0, len(data), 2835, 2835, 0, 0)
    with open(path, 'wb') as f:
        f.write(fh + ih + bytes(data))


write_bmp_150x57('build/installerHeader.bmp')
print('installer header written: build/installerHeader.bmp')
