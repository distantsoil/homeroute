#!/usr/bin/env python3
# Copyright 2026 distantsoil
# SPDX-License-Identifier: AGPL-3.0-only
"""Generate the HomeRoute README banner and GitHub social preview with Pillow."""
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont, ImageOps

ROOT = Path(__file__).resolve().parents[1]
BG = '#0E1417'
TEXT = '#E8EDF3'
MUTED = '#A0B8BE'
GOLD = '#E8A33D'
MINT = '#80E8BA'
REPO = 'github.com/distantsoil/homeroute'


def font(name, size):
    try:
        return ImageFont.truetype(str(Path('C:/Windows/Fonts') / f'{name}.ttf'), size)
    except OSError:
        return ImageFont.truetype('DejaVuSans-Bold.ttf' if name == 'segoeuib' else 'DejaVuSans.ttf', size)


def fitted_font(name, size, text, width):
    face = font(name, size)
    length = face.getlength(text)
    if length > width:
        return face.font_variant(size=int(size * width / length))
    return face


def wordmark(draw, x, y, size, width):
    title = fitted_font('segoeuib', size, 'HomeRoute', width)
    draw.text((x, y), 'Home', font=title, fill=TEXT, anchor='lm')
    draw.text((x + title.getlength('Home'), y), 'Route', font=title, fill=GOLD, anchor='lm')


def readme_banner(icon):
    # Place the lightest part of the backdrop behind the Home icon.
    shade = Image.radial_gradient('L').crop((100, 58, 256, 198))
    image = ImageOps.colorize(shade, '#244251', BG).resize((1600, 560))
    draw = ImageDraw.Draw(image, 'RGBA')
    for x in range(0, 2000, 16):
        draw.line((x, 0, x - 400, 560), fill=(160, 184, 190, 9), width=2)
    draw.rectangle((0, 0, 9, 559), fill=GOLD)

    mark = icon.resize((400, 400), Image.Resampling.LANCZOS)
    image.paste('#080D10', (81, 83, 481, 483), mark)
    draw.rounded_rectangle((72, 66, 475, 469), radius=77, fill='#416072')
    image.paste(mark, (74, 68), mark)

    left, right = 568, 1526
    wordmark(draw, left - 9, 153, 148, right - left)
    draw.rounded_rectangle((left, 250, left + 92, 256), radius=3, fill=GOLD)
    tagline = 'CarPlay maps on your Home screen.'
    draw.text((left, 330), tagline, anchor='ls', fill=TEXT,
              font=fitted_font('segoeuib', 51, tagline, right - left))
    draw.text((left, 393), 'Independent navigation for Gen5W with NEMESIS.',
              font=font('segoeui', 32), fill=MUTED, anchor='ls')
    draw.line((left, 440, right, 440), fill='#304650')
    draw.text((left, 489), REPO, font=font('consola', 24), fill=MUTED, anchor='ls')
    draw.text((right, 489), 'CarPlay · Gen5W · NEMESIS', font=font('segoeui', 23),
              fill=MINT, anchor='rs')
    output = ROOT / 'assets/social/homeroute-readme-banner.png'
    output.parent.mkdir(parents=True, exist_ok=True)
    image.save(output, optimize=True)


def map_card(size=(450, 350)):
    """A fictional map; no recorded routes, real labels, or OEM assets."""
    card = Image.new('RGB', (450, 350), '#16272E')
    draw = ImageDraw.Draw(card)
    draw.polygon([(0, 0), (123, 0), (84, 92), (111, 153), (0, 177)], fill='#193630')
    draw.polygon([(450, 214), (356, 258), (304, 350), (450, 350)], fill='#193630')
    roads = [((-8, 227), (139, 163), (290, 189), (463, 111)),
             ((-8, 283), (151, 216), (289, 243), (463, 165)),
             ((-8, 125), (119, 69), (244, 101), (460, 30)),
             ((62, 356), (157, 221), (132, 146), (179, -8)),
             ((151, 356), (220, 278), (206, 190), (250, 108), (273, -4)),
             ((258, 356), (309, 270), (297, 197), (352, 127), (393, -4))]
    for points in roads:
        draw.line(points, fill='#304650', width=9, joint='curve')
        draw.line(points, fill='#45606A', width=3, joint='curve')
    route = [(94, 350), (158, 258), (204, 196), (293, 208), (360, 120), (377, 72)]
    draw.line(route, fill='#0D4238', width=22, joint='curve')
    draw.line(route, fill=MINT, width=11, joint='curve')
    draw.polygon([(204, 171), (224, 212), (205, 204), (184, 212)], fill='#F0FFF9')
    draw.ellipse((368, 63, 386, 81), fill=GOLD, outline=TEXT, width=2)
    return card.resize(size, Image.Resampling.LANCZOS)


def social_preview(icon):
    image = Image.new('RGB', (1280, 640), BG)
    draw = ImageDraw.Draw(image)
    draw.rectangle((0, 0, 12, 639), fill=GOLD)
    mark = icon.resize((101, 101), Image.Resampling.LANCZOS)
    image.paste(mark, (72, 131), mark)
    wordmark(draw, 193, 172, 84, 480)
    lines = ('A CarPlay map for the stock Home screen.', 'A separate NEMESIS package for Gen5W.')
    body = fitted_font('segoeui', 30, lines[0], 595)
    for y, line in enumerate(lines):
        draw.text((72, 279 + y * 45), line, font=body, fill=TEXT)
    chip = font('segoeuib', 19)
    x = 72
    for label in ('CarPlay', 'Stock Home', 'Gen5W'):
        right = x + int(draw.textlength(label, font=chip)) + 36
        draw.rounded_rectangle((x, 404, right, 448), radius=22, fill='#14322A')
        draw.text((x + 18, 426), label, font=chip, fill=MINT, anchor='lm')
        x = right + 12
    draw.text((72, 493), REPO, font=font('segoeui', 24), fill=MUTED)

    draw.rounded_rectangle((689, 72, 1222, 563), radius=26, fill='#080D10', outline='#23313B', width=2)
    draw.rounded_rectangle((690, 73, 1221, 139), radius=25, fill='#16202A')
    draw.rectangle((690, 113, 1221, 139), fill='#16202A')
    for x, color in ((722, GOLD), (750, '#3EBD68'), (778, '#496474')):
        draw.ellipse((x, 99, x + 13, 112), fill=color)
    draw.text((816, 106), 'NEMESIS / Gen5W Home', font=font('segoeuib', 21), fill=TEXT, anchor='lm')
    image.paste(map_card(), (731, 156))
    draw.text((731, 529), 'Illustration · not a live capture', font=font('segoeui', 18), fill=MUTED, anchor='lm')
    image.save(ROOT / 'social-preview.png', optimize=True)


def main():
    with Image.open(ROOT / 'package/icon.png') as source:
        icon = source.convert('RGBA')
    social_preview(icon)
    readme_banner(icon)


if __name__ == '__main__':
    main()
