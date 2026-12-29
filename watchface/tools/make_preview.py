from PIL import Image, ImageDraw, ImageFont
import math
import os

size = 360
img = Image.new("RGBA", (size, size), (0, 0, 0, 255))
cx = cy = size / 2.0

for y in range(size):
    for x in range(size):
        dx, dy = x - cx, y - cy
        r = math.hypot(dx, dy) / (size * 0.5)
        if r > 1:
            continue
        t = min(1.0, r)
        c1 = (18, 56, 99)
        c2 = (10, 34, 66)
        col = tuple(int(c1[i] + (c2[i] - c1[i]) * t) for i in range(3))
        img.putpixel((x, y), col + (255,))

draw = ImageDraw.Draw(img)


def polar(radius, deg):
    angle = math.radians(deg - 90)
    return cx + radius * math.cos(angle), cy + radius * math.sin(angle)


for radius, col, width in (
    (172, (183, 194, 206), 2),
    (168, (230, 236, 242), 1),
    (157, (230, 236, 242), 1),
):
    draw.ellipse((cx - radius, cy - radius, cx + radius, cy + radius), outline=col, width=width)

for second in range(60):
    ang = second * 6
    major = second % 5 == 0
    r0 = 154 if major else 157
    x0, y0 = polar(r0, ang)
    x1, y1 = polar(168, ang)
    draw.line((x0, y0, x1, y1), fill=(255, 255, 255) if major else (230, 236, 242), width=2 if major else 1)
    if major:
        xd, yd = polar(174, ang)
        draw.ellipse((xd - 2.2, yd - 2.2, xd + 2.2, yd + 2.2), fill=(255, 255, 255))


def baton(deg, offset=0):
    length_outer, length_inner = 150, 122
    half_w = 6
    angle = math.radians(deg - 90)
    tx, ty = -math.sin(angle), math.cos(angle)
    nx, ny = math.cos(angle), math.sin(angle)
    ox, oy = cx + tx * offset, cy + ty * offset
    pts = []
    for radius, side in (
        (length_outer, -1),
        (length_outer, 1),
        (length_inner, 1),
        (length_inner, -1),
    ):
        pts.append((ox + nx * radius + tx * half_w * side, oy + ny * radius + ty * half_w * side))
    draw.polygon(pts, fill=(230, 236, 242), outline=(110, 124, 138))


for hour in range(12):
    if hour == 0:
        baton(0, -6)
        baton(0, 6)
    else:
        baton(hour * 30)


def recessed(x, y, radius):
    draw.ellipse((x - radius - 1, y - radius + 1, x + radius + 1, y + radius + 3), fill=(4, 16, 31))
    draw.ellipse((x - radius, y - radius, x + radius, y + radius), fill=(7, 26, 49), outline=(183, 194, 206), width=2)


recessed(cx, cy - 74, 39)
recessed(cx - 81, cy, 42)
recessed(cx, cy + 128, 28)

draw.rounded_rectangle((218, 163, 308, 197), radius=4, fill=(183, 194, 206))
draw.rounded_rectangle((222, 167, 268, 193), radius=2, fill=(7, 26, 49))
draw.rounded_rectangle((272, 167, 304, 193), radius=2, fill=(7, 26, 49))
draw.rounded_rectangle((78, 214, 282, 300), radius=28, fill=(7, 26, 49), outline=(110, 124, 138), width=2)

try:
    font_lg = ImageFont.truetype("arialbd.ttf", 22)
    font_md = ImageFont.truetype("arialbd.ttf", 16)
    font_sm = ImageFont.truetype("arial.ttf", 12)
except OSError:
    font_lg = font_md = font_sm = ImageFont.load_default()


def center_text(text, x, y, font, fill=(255, 255, 255)):
    bbox = draw.textbbox((0, 0), text, font=font)
    width, height = bbox[2] - bbox[0], bbox[3] - bbox[1]
    draw.text((x - width / 2, y - height / 2), text, font=font, fill=fill)


hx, hy = cx, cy - 86
draw.polygon(
    [(hx, hy + 8), (hx - 10, hy - 2), (hx - 6, hy - 10), (hx, hy - 5), (hx + 6, hy - 10), (hx + 10, hy - 2)],
    fill=(255, 255, 255),
)
center_text("72", cx, cy - 62, font_lg)

sx, sy = cx - 81, cy - 14
draw.polygon(
    [(sx - 14, sy + 2), (sx - 10, sy - 8), (sx + 2, sy - 10), (sx + 10, sy - 2), (sx + 16, sy + 4), (sx - 14, sy + 8)],
    fill=(255, 255, 255),
)
center_text("8,420", cx - 81, cy + 14, font_md)

center_text("MON", 245, 180, font_md)
center_text("28", 288, 180, font_md)

draw.text((168, 226), "18°C", font=font_md, fill=(255, 255, 255))
draw.text((176, 248), "H: 21° L: 14°", font=font_sm, fill=(230, 236, 242))
draw.text((176, 268), "5 m/s (8)", font=font_md, fill=(255, 255, 255))
draw.ellipse((108, 232, 136, 258), fill=(230, 236, 242))
draw.ellipse((124, 224, 158, 256), fill=(230, 236, 242))
draw.ellipse((146, 234, 172, 258), fill=(230, 236, 242))
draw.rectangle((112, 244, 168, 260), fill=(230, 236, 242))
draw.ellipse((118, 220, 138, 240), outline=(255, 255, 255), width=2)

draw.arc((152, 300, 208, 356), start=-90, end=212, fill=(255, 255, 255), width=4)
center_text("84%", cx, cy + 136, font_md)


def hand(deg, length, width, fill):
    angle = math.radians(deg - 90)
    x = cx + math.cos(angle) * length
    y = cy + math.sin(angle) * length
    draw.line((cx, cy, x, y), fill=fill, width=width)


hand(305, 85, 8, (230, 236, 242))
hand(60, 125, 6, (230, 236, 242))
hand(210, 145, 2, (230, 236, 242))
draw.ellipse((cx - 7, cy - 7, cx + 7, cy + 7), fill=(255, 255, 255))
draw.ellipse((cx - 3, cy - 3, cx + 3, cy + 3), fill=(7, 26, 49))

out = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "drawable", "preview.png")
out = os.path.abspath(out)
img.convert("RGB").save(out, "PNG")
print("wrote", out, os.path.getsize(out))
