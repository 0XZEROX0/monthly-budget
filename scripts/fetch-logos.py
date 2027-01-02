#!/usr/bin/env python3
"""Download the store and company logos listed in src/data/brands.json.

Run from the repo root:  python3 scripts/fetch-logos.py [id ...]
Each logo is saved as public/logos/<id>.webp, a 96 px opaque square (transparent logos are
placed on white with a margin), so the app, the website and the watch show them offline.
Only ids given on the command line are fetched again; with none, missing logos are fetched.

Where a brand has a "logo" URL that is used; with an "appId", its App Store icon; otherwise the
largest of the site's icons that Google's favicon service and DuckDuckGo return.
Needs Pillow (pip install pillow). Check the results by eye: run with --sheet to write
logos-sheet.png, every logo with its id.
"""
import io
import json
import re
import sys
import urllib.request
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
BRANDS = json.loads((ROOT / 'src/data/brands.json').read_text(encoding='utf8'))
OUT = ROOT / 'public/logos'
SIZE = 96
UA = {'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36'}


def get(url: str) -> bytes | None:
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=20) as r:
            return r.read()
    except Exception:
        return None


def image(data: bytes | None) -> Image.Image | None:
    if not data:
        return None
    try:
        im = Image.open(io.BytesIO(data))
        if getattr(im, 'n_frames', 1) > 1 or im.format == 'ICO':
            # .ico files hold several sizes: take the largest.
            sizes = getattr(im, 'ico', None)
            if sizes:
                im = sizes.getimage(max(sizes.sizes()))
        return im.convert('RGBA')
    except Exception:
        return None


def candidates(b: dict):
    if b.get('logo'):
        yield b['logo']
        return
    if b.get('appId'):
        # Its App Store icon: sharp, square, and the logo people know from their phone.
        for country in ('eg', 'us'):
            data = get(f"https://itunes.apple.com/lookup?id={b['appId']}&country={country}")
            results = json.loads(data or b'{}').get('results') if data else None
            if results:
                yield results[0]['artworkUrl512']
                return
    d = b['domain']
    yield ('https://t0.gstatic.com/faviconV2?client=SOCIAL&type=FAVICON&fallback_opts=TYPE,SIZE,URL'
           f'&url=https://{d}&size=256')
    yield ('https://t0.gstatic.com/faviconV2?client=SOCIAL&type=FAVICON&fallback_opts=TYPE,SIZE,URL'
           f'&url=https://www.{d}&size=256')
    yield f'https://icons.duckduckgo.com/ip3/{d}.ico'


def best(b: dict) -> Image.Image | None:
    found = [im for im in (image(get(u)) for u in candidates(b)) if im]
    return max(found, key=lambda im: im.width * im.height, default=None)


def square(im: Image.Image) -> Image.Image:
    bbox = im.getchannel('A').getbbox()
    if bbox:
        im = im.crop(bbox)
    w, h = im.size
    corners = [im.getpixel(p)[3] for p in ((0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1))]
    full = min(corners) > 250 and abs(w - h) <= max(w, h) * 0.05
    canvas = Image.new('RGBA', (SIZE, SIZE), 'white')
    if full:
        # An app-style icon that fills its square: use it edge to edge.
        canvas.paste(im.resize((SIZE, SIZE), Image.LANCZOS), (0, 0))
    else:
        inner = int(SIZE * 0.76)
        scale = inner / max(w, h)
        im = im.resize((max(1, round(w * scale)), max(1, round(h * scale))), Image.LANCZOS)
        canvas.alpha_composite(im, ((SIZE - im.width) // 2, (SIZE - im.height) // 2))
    return canvas.convert('RGB')


def sheet():
    files = sorted(OUT.glob('*.webp'))
    cols, cell = 12, 110
    rows = (len(files) + cols - 1) // cols
    s = Image.new('RGB', (cols * cell, rows * (cell + 14)), (40, 40, 40))
    d = ImageDraw.Draw(s)
    for i, f in enumerate(files):
        x, y = (i % cols) * cell, (i // cols) * (cell + 14)
        s.paste(Image.open(f), (x + 7, y + 4))
        d.text((x + 4, y + SIZE + 6), f.stem[:16], fill='white')
    s.save(ROOT / 'logos-sheet.png')
    print('wrote logos-sheet.png')


def main():
    args = sys.argv[1:]
    if '--sheet' in args:
        return sheet()
    OUT.mkdir(parents=True, exist_ok=True)
    wanted = set(args)
    for b in BRANDS:
        path = OUT / f"{b['id']}.webp"
        if wanted and b['id'] not in wanted:
            continue
        if not wanted and path.exists():
            continue
        im = best(b)
        if not im:
            print('MISSING', b['id'])
            continue
        square(im).save(path, 'WEBP', quality=88)
        print(f"{b['id']}: {im.width}x{im.height}")
    known = {b['id'] for b in BRANDS}
    for f in OUT.glob('*.webp'):
        if f.stem not in known:
            print('unused logo', f.name)


if __name__ == '__main__':
    main()
