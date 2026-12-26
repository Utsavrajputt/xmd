#!/usr/bin/env python3
"""Build docs/screenshot-carousel.webp: a 3D card carousel of the phone screenshots.

One card sits in the middle, its neighbours are tilted on both sides, and it
moves to the next one every few seconds. GitHub READMEs cannot run JS or CSS,
so the animation is pre-rendered. The swipeable version is gallery.html on the
project's Pages site.
"""
from pathlib import Path

from PIL import Image, ImageDraw, ImageEnhance

ROOT = Path(__file__).resolve().parent.parent
SHOTS = ROOT / "fastlane/metadata/android/en-US/images/phoneScreenshots"
OUT = ROOT / "docs/screenshot-carousel.webp"

WIDTH, HEIGHT = 720, 740   # output size
CARD_H = 720               # height of the middle card
HOLD_MS = 3000             # time each card stays in the middle
STEPS, STEP_MS = 10, 45    # slide animation
SS = 2                     # supersampling, for smooth tilted edges


def card(path: Path) -> Image.Image:
    im = Image.open(path).convert("RGB")
    h = CARD_H * SS
    im = im.resize((round(im.width * h / im.height), h), Image.LANCZOS).convert("RGBA")
    box, radius = (0, 0, im.width - 1, im.height - 1), 28 * SS
    mask = Image.new("L", im.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle(box, radius, fill=255)
    ImageDraw.Draw(im).rounded_rectangle(box, radius, outline=(90, 110, 160, 255), width=2 * SS)
    im.putalpha(mask)
    return im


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


def warp(im: Image.Image, quad, size) -> Image.Image:
    """Draws im so its corners (TL, TR, BR, BL) land on quad."""
    src = [(0, 0), (im.width, 0), (im.width, im.height), (0, im.height)]
    matrix, vector = [], []
    for (x, y), (u, v) in zip(quad, src):
        matrix.append([x, y, 1, 0, 0, 0, -u * x, -u * y])
        matrix.append([0, 0, 0, x, y, 1, -v * x, -v * y])
        vector += [u, v]
    return im.transform(size, Image.PERSPECTIVE, solve(matrix, vector), Image.BICUBIC)


def frame(cards, position: float) -> Image.Image:
    size = (WIDTH * SS, HEIGHT * SS)
    canvas = Image.new("RGBA", size, (0, 0, 0, 0))
    n = len(cards)
    offsets = [(((i - position + n / 2) % n) - n / 2, i) for i in range(n)]
    for d, i in sorted(offsets, key=lambda o: -abs(o[0])):  # far cards first
        dist = abs(d)
        if dist >= 2:
            continue
        side = 1 if d > 0 else -1
        near, far = min(dist, 1), max(dist - 1, 0)
        scale = 1 - 0.18 * near - 0.12 * far
        h = cards[i].height * scale
        w = cards[i].width * scale * (1 - 0.22 * near)
        cx = size[0] / 2 + side * (230 * near + 60 * far) * SS
        cy = size[1] / 2
        inner = h * (1 - 0.14 * near)  # the edge next to the middle recedes
        left, right = (inner, h) if d > 0 else (h, inner)
        quad = [(cx - w / 2, cy - left / 2), (cx + w / 2, cy - right / 2),
                (cx + w / 2, cy + right / 2), (cx - w / 2, cy + left / 2)]
        layer = warp(cards[i], quad, size)
        alpha = layer.getchannel("A").point(lambda a, k=1 - far: int(a * k))
        layer = ImageEnhance.Brightness(layer.convert("RGB")).enhance(1 - 0.45 * near)
        layer.putalpha(alpha)
        canvas.alpha_composite(layer)
    return canvas.resize((WIDTH, HEIGHT), Image.LANCZOS)


def main() -> None:
    files = sorted(p for p in SHOTS.iterdir() if p.suffix.lower() in (".png", ".jpg", ".jpeg"))
    if not files:
        raise SystemExit(f"No screenshots found in {SHOTS}")
    cards = [card(p) for p in files]
    frames, durations = [], []
    for index in range(len(cards)):
        frames.append(frame(cards, index))
        durations.append(HOLD_MS)
        if len(cards) > 1:
            for step in range(1, STEPS):
                t = step / STEPS
                frames.append(frame(cards, index + t * t * (3 - 2 * t)))  # ease in-out
                durations.append(STEP_MS)
    OUT.parent.mkdir(parents=True, exist_ok=True)
    frames[0].save(OUT, save_all=True, append_images=frames[1:], duration=durations,
                   loop=0, quality=80, method=4)
    print(f"Wrote {OUT} ({OUT.stat().st_size / 1e6:.1f} MB, {len(cards)} screenshots)")


if __name__ == "__main__":
    main()
