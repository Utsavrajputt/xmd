#!/usr/bin/env python3
"""Build docs/screenshot-carousel.webp: a 3D card carousel of the phone screenshots.

One phone sits in the middle with a soft glow, two more recede on each side, and
the next one slides in every few seconds. GitHub READMEs cannot run JS or CSS,
so the animation is pre-rendered. The swipeable version is gallery.html on the
project's Pages site.
"""
from math import ceil, floor
from pathlib import Path

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont

from screenshot_captions import SHOTS_DIR, caption, shot_files

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "docs/screenshot-carousel.webp"

WIDTH, HEIGHT = 720, 850   # layout size
OUTPUT = (648, 765)        # saved size, smaller so it plays smoothly on phones
SCREEN_H = 674             # screenshot height on the middle phone
BEZEL = 8
CENTER_Y = 362             # vertical middle of the phones
CAPTION_Y, DOTS_Y = 752, 814
HOLD_MS = 3000             # time each phone stays in the middle
STEPS, STEP_MS = 14, 38    # slide animation (about half a second)
SS = 2                     # supersampling, for smooth tilted edges
ACCENT = (110, 160, 255)


def rounded_mask(size, box, radius) -> Image.Image:
    mask = Image.new("L", size, 0)
    ImageDraw.Draw(mask).rounded_rectangle(box, radius, fill=255)
    return mask


def card(path: Path):
    """A screenshot in a phone frame, with its shadow baked in (so it warps with it)."""
    shot = Image.open(path).convert("RGB")
    h = SCREEN_H * SS
    shot = shot.resize((round(shot.width * h / shot.height), h), Image.LANCZOS)
    bezel, pad = BEZEL * SS, 36 * SS
    w, h = shot.width + 2 * bezel, shot.height + 2 * bezel
    size = (w + 2 * pad, h + 2 * pad)
    body = (pad, pad, pad + w - 1, pad + h - 1)

    out = Image.new("RGBA", size, (0, 0, 0, 0))
    shadow = rounded_mask(size, (body[0], body[1] + 8 * SS, body[2], body[3] + 8 * SS), 40 * SS)
    out.putalpha(shadow.filter(ImageFilter.GaussianBlur(14 * SS)).point(lambda a: a * 55 // 100))

    phone = Image.new("RGBA", size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(phone)
    draw.rounded_rectangle(body, 40 * SS, fill=(9, 11, 17, 255), outline=(92, 108, 150, 255), width=2 * SS)
    phone.paste(shot, (pad + bezel, pad + bezel), rounded_mask(shot.size, (0, 0, shot.width - 1, shot.height - 1), 32 * SS))
    out.alpha_composite(phone)
    return out


def solve(matrix, vector):
    """Gaussian elimination, so NumPy is not needed."""
    n = len(vector)
    a = [row + [v] for row, v in zip(matrix, vector)]
    for col in range(n):
        pivot = max(range(col, n), key=lambda r: abs(a[r][col]))
        a[col], a[pivot] = a[pivot], a[col]
        for r in range(n):
            if r != col:
                f = a[r][col] / a[col][col]
                a[r] = [x - f * y for x, y in zip(a[r], a[col])]
    return [a[i][n] / a[i][i] for i in range(n)]


def draw_warped(canvas: Image.Image, im: Image.Image, quad, brightness: float, opacity: float) -> None:
    """Draws im so its corners (TL, TR, BR, BL) land on quad."""
    x0 = max(0, floor(min(x for x, _ in quad)))
    y0 = max(0, floor(min(y for _, y in quad)))
    x1 = min(canvas.width, ceil(max(x for x, _ in quad)))
    y1 = min(canvas.height, ceil(max(y for _, y in quad)))
    src = [(0, 0), (im.width, 0), (im.width, im.height), (0, im.height)]
    matrix, vector = [], []
    for (x, y), (u, v) in zip(quad, src):
        x, y = x - x0, y - y0
        matrix.append([x, y, 1, 0, 0, 0, -u * x, -u * y])
        matrix.append([0, 0, 0, x, y, 1, -v * x, -v * y])
        vector += [u, v]
    layer = im.transform((x1 - x0, y1 - y0), Image.PERSPECTIVE, solve(matrix, vector), Image.BICUBIC)
    alpha = layer.getchannel("A").point(lambda a: int(a * opacity))
    layer = ImageEnhance.Brightness(layer.convert("RGB")).enhance(brightness)
    layer.putalpha(alpha)
    canvas.alpha_composite(layer, (x0, y0))


def glow() -> Image.Image:
    """Soft accent light behind the middle phone."""
    size = (WIDTH * SS, HEIGHT * SS)
    mask = Image.new("L", size, 0)
    cx, cy = size[0] // 2, CENTER_Y * SS
    ImageDraw.Draw(mask).ellipse((cx - 215 * SS, cy - 320 * SS, cx + 215 * SS, cy + 320 * SS), fill=105)
    out = Image.new("RGBA", size, ACCENT + (0,))
    out.putalpha(mask.filter(ImageFilter.GaussianBlur(60 * SS)))
    return out


def font(size: int):
    try:
        return ImageFont.truetype("DejaVuSans-Bold.ttf", size)
    except OSError:
        return ImageFont.load_default(size)


def pill(canvas: Image.Image, text: str, opacity: float) -> None:
    layer = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    draw = ImageDraw.Draw(layer)
    f = font(23 * SS)
    half = draw.textlength(text, font=f) / 2 + 24 * SS
    cx, cy = canvas.width / 2, CAPTION_Y * SS
    draw.rounded_rectangle((cx - half, cy - 23 * SS, cx + half, cy + 23 * SS), 23 * SS,
                           fill=(22, 29, 48, 255), outline=ACCENT + (255,), width=2 * SS)
    draw.text((cx, cy), text, font=f, fill=(240, 244, 255, 255), anchor="mm")
    layer.putalpha(layer.getchannel("A").point(lambda a: int(a * opacity)))
    canvas.alpha_composite(layer)


def dots(canvas: Image.Image, position: float, n: int) -> None:
    """Page dots; the active one stretches and moves with the slide."""
    weights = [max(0.0, 1 - abs(((i - position + n / 2) % n) - n / 2)) for i in range(n)]
    widths = [(10 + 18 * k) * SS for k in weights]
    gap = 9 * SS
    x = (canvas.width - sum(widths) - gap * (n - 1)) / 2
    y = DOTS_Y * SS
    draw = ImageDraw.Draw(canvas)
    for k, width in zip(weights, widths):
        color = tuple(round(a + (b - a) * k) for a, b in zip((125, 133, 144), ACCENT))
        draw.rounded_rectangle((x, y - 5 * SS, x + width, y + 5 * SS), 5 * SS, fill=color + (255,))
        x += width + gap


def frame(background, cards, names, position: float) -> Image.Image:
    canvas = background.copy()
    n = len(cards)
    offsets = [(((i - position + n / 2) % n) - n / 2, i) for i in range(n)]
    for d, i in sorted(offsets, key=lambda o: -abs(o[0])):  # far phones first
        dist = abs(d)
        if dist >= 3:
            continue
        side = 1 if d > 0 else -1
        near = min(dist, 1)
        far = min(max(dist - 1, 0), 1)
        gone = max(dist - 2, 0)
        scale = 1 - 0.18 * near - 0.14 * far
        h = cards[i].height * scale
        w = cards[i].width * scale * (1 - 0.24 * near)
        cx = canvas.width / 2 + side * (215 * near + 68 * far + 30 * gone) * SS
        cy = CENTER_Y * SS
        inner = h * (1 - 0.13 * near)  # the edge next to the middle recedes
        left, right = (inner, h) if d > 0 else (h, inner)
        quad = [(cx - w / 2, cy - left / 2), (cx + w / 2, cy - right / 2),
                (cx + w / 2, cy + right / 2), (cx - w / 2, cy + left / 2)]
        draw_warped(canvas, cards[i], quad, 1 - 0.42 * near - 0.2 * far, (1 - 0.3 * far) * (1 - gone))

    # The caption crossfades: old name out in the first half, new one in after.
    base = int(position)
    t = position - base
    if t < 0.5:
        pill(canvas, names[base % n], 1 - 2 * t)
    else:
        pill(canvas, names[(base + 1) % n], 2 * t - 1)
    dots(canvas, position, n)
    return canvas.resize(OUTPUT, Image.LANCZOS)


def main() -> None:
    files = shot_files(ROOT / SHOTS_DIR)
    if not files:
        raise SystemExit(f"No screenshots found in {ROOT / SHOTS_DIR}")
    cards = [card(p) for p in files]
    names = [caption(p) for p in files]
    background = glow()
    frames, durations = [], []
    for index in range(len(cards)):
        frames.append(frame(background, cards, names, index))
        durations.append(HOLD_MS)
        if len(cards) > 1:
            for step in range(1, STEPS):
                t = step / STEPS
                eased = t * t * t * (t * (6 * t - 15) + 10)  # smooth start and stop
                frames.append(frame(background, cards, names, index + eased))
                durations.append(STEP_MS)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    frames[0].save(OUT, save_all=True, append_images=frames[1:], duration=durations,
                   loop=0, quality=70, alpha_quality=80, method=4)
    print(f"Wrote {OUT} ({OUT.stat().st_size / 1e6:.1f} MB, {len(cards)} screenshots)")


if __name__ == "__main__":
    main()
