from PIL import Image, ImageDraw

im = Image.new("RGB", (180, 180), (8, 24, 48))
draw = ImageDraw.Draw(im)
scale = 90
ox = oy = 90


def point(x, y):
    return (ox + x * scale, oy + y * scale)


upper = [
    (-0.40, -0.30),
    (-0.16, -0.30),
    (-0.12, -0.08),
    (0.08, -0.14),
    (0.28, -0.06),
    (0.46, 0.02),
    (0.50, 0.10),
    (0.38, 0.16),
    (-0.40, 0.16),
]
draw.polygon([point(x, y) for x, y in upper], fill=(255, 255, 255))
draw.rounded_rectangle([point(-0.46, 0.14), point(0.54, 0.28)], radius=7, fill=(214, 222, 230))
im.save("shoe-preview.png")
print("saved")
