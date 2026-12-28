# OpenHarness "Le Pont" icon generator.
# Tile #F6F3FF -> #E6EBFF, two white stems, iris -> coral arch (#5A4BDB -> #E45873).
# Pure Python (no dependency): writes RGBA PNGs into build/icon/ and the NSIS
# installer header bitmap build/installerHeader.bmp.

import math
import os
import struct
import zlib

TILE_A = (246, 243, 255)
TILE_B = (230, 235, 255)
ARCH_A = (90, 75, 219)
ARCH_B = (228, 88, 115)
WHITE = (255, 255, 255)
INK = (12, 13, 17)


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


def lerp(a, b, t):
    return tuple(int(a[i] + (b[i] - a[i]) * t) for i in range(3))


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
    # Skip points outside the stroke's bounding box.
    if px < 150.0 or px > 362.0 or py < 196.0 or py > 314.0:
        return (1e9, 0.0, 0.0)
    prev = (180.0, 288.0)
    best = (1e9, 180.0, 288.0)
    steps = 20
    for i in range(1, steps + 1):
        t = i / steps
        mt = 1.0 - t
        qx = mt * mt * 180 + 2 * mt * t * 256 + t * t * 332
        qy = mt * mt * 288 + 2 * mt * t * 196 + t * t * 288
        d = dist_segment(px, py, prev[0], prev[1], qx, qy)
        if d < best[0]:
            best = (d, qx, qy)
        prev = (qx, qy)
    return best


def shade(sx, sy):
    """Colour at unit-square point (sx, sy), both in [0, 1]."""
    x, y = sx * 512.0, sy * 512.0
    r = 116.0
    if not in_tile(x, y, 512.0, r):
        return None
    # Tile gradient (top-left to bottom-right).
    col = lerp(TILE_A, TILE_B, max(0.0, min(1.0, (sx + sy) / 2.0)))
    # Stems: M180 112 V400 and M332 112 V400, width 56, round caps.
    stem_half = 28.0
    if 96.0 <= y <= 416.0:
        for cx in (180.0, 332.0):
            if abs(x - cx) <= stem_half:
                d = dist_segment(x, y, cx, 112.0, cx, 400.0)
                if d <= stem_half:
                    col = WHITE
    # Arch drawn over the stems.
    d, qx, qy = arch_nearest(x, y)
    if d <= 24.0:
        t = ((qx - 152.0) / 208.0 + (qy - 202.0) / 110.0) / 2.0
        col = lerp(ARCH_A, ARCH_B, max(0.0, min(1.0, t)))
    return col


def render(size):
    ss = 4 if size <= 64 else (3 if size <= 256 else 2)
    inv = 1.0 / ss
    rows = []
    for py in range(size):
        row = []
        for px in range(size):
            rs = gs = bs = 0
            hits = 0
            for j in range(ss):
                for i in range(ss):
                    col = shade((px + (i + 0.5) * inv) / size, (py + (j + 0.5) * inv) / size)
                    if col is not None:
                        rs += col[0]
                        gs += col[1]
                        bs += col[2]
                        hits += 1
            if hits == 0:
                row.append((0, 0, 0, 0))
            else:
                n = ss * ss
                row.append((rs // hits, gs // hits, bs // hits, (255 * hits + n // 2) // n))
        rows.append(row)
    return rows


os.makedirs('build/icon', exist_ok=True)
for size in (16, 24, 32, 48, 64, 128, 256, 512):
    write_png(f'build/icon/{size}.png', size, render(size))
print('icons written:', sorted(os.listdir('build/icon')))


# --- Installer header bitmap (NSIS MUI_HEADERIMAGE_BITMAP, 150x57 BMP) ---
# 24-bit BMP on Encre: Le Pont tile on the left and the iris -> coral arch
# motif on the right, matching the application icon.
def write_bmp_150x57(path):
    w, h = 150, 57
    pixels = [[INK for _ in range(w)] for _ in range(h)]

    # Le Pont tile, 45 x 45, at x=14, y=6.
    tile = 45
    ox, oy = 14, 6
    for py in range(tile):
        for px in range(tile):
            rs = gs = bs = 0
            hits = 0
            for j in range(3):
                for i in range(3):
                    col = shade((px + (i + 0.5) / 3.0) / tile, (py + (j + 0.5) / 3.0) / tile)
                    if col is not None:
                        rs += col[0]
                        gs += col[1]
                        bs += col[2]
                        hits += 1
            if hits:
                pixels[oy + py][ox + px] = (rs // hits, gs // hits, bs // hits)

    # Decorative arch line to the right, iris -> coral.
    for px in range(74, 136):
        t = (px - 74) / 61.0
        qy = 228.0 + 60.0 * (1.0 - (2.0 * t - 1.0) ** 2)
        cy = int(7 + qy / 512.0 * 45)
        for dy in (-1, 0, 1):
            if 0 <= cy + dy < h:
                pixels[cy + dy][px] = lerp(ARCH_A, ARCH_B, t)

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
