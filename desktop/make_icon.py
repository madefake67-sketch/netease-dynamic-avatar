from PIL import Image, ImageDraw

SIZE = 1024
img = Image.new('RGBA', (SIZE, SIZE), (0, 0, 0, 0))
grad = Image.new('RGBA', (SIZE, SIZE))
gd = ImageDraw.Draw(grad)
for y in range(SIZE):
    t = y / (SIZE - 1)
    r = int(0xD9 * (1 - t) + 0x7A * t)
    g = int(0x16 * (1 - t) + 0x04 * t)
    b = int(0x16 * (1 - t) + 0x04 * t)
    gd.line([(0, y), (SIZE, y)], fill=(r, g, b, 255))

mask = Image.new('L', (SIZE, SIZE), 0)
md = ImageDraw.Draw(mask)
md.rounded_rectangle((40, 40, SIZE - 40, SIZE - 40), radius=230, fill=255)
img.paste(grad, (0, 0), mask)

d = ImageDraw.Draw(img)
# white ring
d.ellipse((150, 150, 874, 874), outline=(255, 255, 255, 242), width=46)

# beamed music note
white = (255, 255, 255, 255)
d.rounded_rectangle((386, 300, 430, 690), radius=22, fill=white)
d.rounded_rectangle((614, 244, 658, 630), radius=22, fill=white)
d.polygon([(386, 300), (658, 244), (658, 322), (386, 378)], fill=white)

# note heads, slightly rotated for a natural look
head1 = Image.new('RGBA', (220, 160), (0, 0, 0, 0))
hd = ImageDraw.Draw(head1)
hd.ellipse((20, 30, 200, 140), fill=white)
head1 = head1.rotate(20, expand=True, resample=Image.Resampling.BICUBIC)
img.alpha_composite(head1, (270, 585))

head2 = Image.new('RGBA', (220, 160), (0, 0, 0, 0))
hd = ImageDraw.Draw(head2)
hd.ellipse((20, 30, 200, 140), fill=white)
head2 = head2.rotate(20, expand=True, resample=Image.Resampling.BICUBIC)
img.alpha_composite(head2, (498, 525))

img.save('icon.png')
img.save('icon.ico', format='ICO', sizes=[(16, 16), (24, 24), (32, 32), (48, 48), (64, 64), (128, 128), (256, 256)])
print('saved icon.png and icon.ico')
