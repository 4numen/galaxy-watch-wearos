from PIL import Image, ImageDraw
import math
import os

OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "res", "drawable")
os.makedirs(OUT, exist_ok=True)
WHITE = (255, 255, 255, 255)
SILVER = (214, 224, 234, 255)


def new_canvas(size=128):
    return Image.new("RGBA", (size, size), (0, 0, 0, 0))


def save(img, name):
    path = os.path.abspath(os.path.join(OUT, name))
    img.save(path, "PNG")
    print(path, os.path.getsize(path))


def footprints():
    img = new_canvas()

    def foot(cx, cy, angle):
        local = Image.new("RGBA", (128, 128), (0, 0, 0, 0))
        d = ImageDraw.Draw(local)
        # Sole and heel, matching the reference footprint badge.
        d.rounded_rectangle((cx - 10, cy - 24, cx + 10, cy + 14), radius=9, fill=WHITE)
        d.ellipse((cx - 8, cy + 16, cx + 8, cy + 30), fill=WHITE)
        rotated = local.rotate(angle, resample=Image.BICUBIC, center=(cx, cy))
        img.alpha_composite(rotated)

    foot(48, 62, -14)
    foot(80, 68, 12)
    save(img, "ic_footprints.png")


def cloud(draw, ox, oy, scale, fill):
    draw.ellipse((ox - 30 * scale, oy - 4 * scale, ox + 2 * scale, oy + 28 * scale), fill=fill)
    draw.ellipse((ox - 12 * scale, oy - 24 * scale, ox + 26 * scale, oy + 16 * scale), fill=fill)
    draw.ellipse((ox + 8 * scale, oy - 8 * scale, ox + 40 * scale, oy + 26 * scale), fill=fill)
    draw.rounded_rectangle(
        (ox - 28 * scale, oy + 8 * scale, ox + 38 * scale, oy + 28 * scale),
        radius=8 * scale,
        fill=fill,
    )


def sun(draw, cx, cy, r, fill):
    draw.ellipse((cx - r, cy - r, cx + r, cy + r), fill=fill)
    for i in range(8):
        a = math.radians(i * 45 - 90)
        x1 = cx + math.cos(a) * (r + 5)
        y1 = cy + math.sin(a) * (r + 5)
        x2 = cx + math.cos(a) * (r + 14)
        y2 = cy + math.sin(a) * (r + 14)
        draw.line((x1, y1, x2, y2), fill=fill, width=4)


def weather_sun():
    img = new_canvas()
    sun(ImageDraw.Draw(img), 64, 64, 18, WHITE)
    save(img, "ic_weather_sun.png")


def weather_cloud():
    img = new_canvas()
    cloud(ImageDraw.Draw(img), 46, 64, 1.15, WHITE)
    save(img, "ic_weather_cloud.png")


def weather_partly():
    img = new_canvas()
    draw = ImageDraw.Draw(img)
    sun(draw, 72, 40, 17, WHITE)
    cloud(draw, 38, 76, 1.22, SILVER)
    save(img, "ic_weather_partly.png")


def weather_rain():
    img = new_canvas()
    draw = ImageDraw.Draw(img)
    cloud(draw, 42, 48, 1.20, WHITE)
    for x in (40, 64, 88):
        draw.polygon([(x, 96), (x - 6, 112), (x + 6, 112)], fill=SILVER)
        draw.ellipse((x - 6, 106, x + 6, 122), fill=SILVER)
    save(img, "ic_weather_rain.png")


def wind_arrow():
    img = new_canvas()
    draw = ImageDraw.Draw(img)
    # Light arrow pointing up; the renderer rotates it by wind bearing.
    draw.polygon(
        [(64, 14), (96, 54), (76, 48), (76, 114), (52, 114), (52, 48), (32, 54)],
        fill=SILVER,
    )
    save(img, "ic_wind_arrow.png")


if __name__ == "__main__":
    footprints()
    weather_sun()
    weather_cloud()
    weather_partly()
    weather_rain()
    wind_arrow()
