#!/usr/bin/env python3
"""
Monde du dragon (fond d'écran animé) : découpe les planches et prépare le décor.

  python tools/cut_dragon.py   ->  app/src/main/assets/dragon/

Tout est dessiné pour un écran de 1080 x 2400, sol à y = GROUND ; l'app met à l'échelle.
"""
import os

import cv2
import numpy as np
from PIL import Image

from cut_costume import key_green, split
from cut_sheets import ROOT, SHEETS, bbox

OUT = os.path.join(ROOT, "app", "src", "main", "assets", "dragon")
W, H = 1080, 2400
UP = 235              # décor remonté pour que le sol passe entre les icônes et la barre du bas
CREATURE, FIRE = 0.68, 0.62
LIFE = [["sit", "blink", "yawn", "stretch"], ["walk_0", "walk_1", "walk_2", "walk_3"],
        ["lie", "sleep_0", "sleep_1", "peek"], ["happy", "worried", "surprised", "ear"]]
ACTION = [["fly_0", None, "fly_2", "fly_1"], ["salute", "crouch", "leap", "away"],      # la case 2 du vol double la 1
          ["growl", "puff", "flame", "proud"], ["land", "scroll", "give", "sad"]]
FX = [["fire_0", "fire_1", "fire_low", "embers"], [None] * 4]


def crop(im, scale, rows=None):
    """Centré sur le corps (médiane), recadré au plus juste ; rows impose la hauteur commune."""
    y0, y1, x0, x1 = bbox(im)
    if rows:
        y0, y1 = rows
    mid = int(np.median(np.where(im[..., 3] > 128)[1]))
    h = max(mid - x0, x1 - mid) + 2
    im = np.pad(im, ((0, 0), (h, h), (0, 0)))[y0:y1, mid:mid + 2 * h].astype(np.float32)
    a = im[..., 3:] / 255
    pre = cv2.resize(np.dstack([im[..., :3] * a, a]), None, fx=scale, fy=scale, interpolation=cv2.INTER_AREA)
    a = pre[..., 3:]
    rgb = np.where(a > 0.004, pre[..., :3] / np.maximum(a, 0.004), 0)
    return np.clip(np.dstack([rgb, a * 255]), 0, 255).astype(np.uint8)


def save(im, name):
    Image.fromarray(im).save(os.path.join(OUT, f"{name}.webp"), quality=92, method=6)


def grey_smoke(im):
    """La fumée translucide garde un reflet du fond vert : on la rend neutre."""
    rgb = im[..., :3].astype(np.float32)
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    m = (np.abs(r - b) < 60) & (g >= np.maximum(r, b) - 2) & (rgb.mean(-1) > 90)
    im = im.copy()
    im[..., 1] = np.where(m, (r + b) / 2, g).astype(np.uint8)
    return im


def creatures():
    for sheet, names in (("dragon_vie.jpg", LIFE), ("dragon_action.jpg", ACTION)):
        cells = {k: im for k, im, _ in split(key_green(os.path.join(SHEETS, sheet)), 4, 4)}
        assert len(cells) == 16, (sheet, len(cells))
        fly = [bbox(cells[(0, c)]) for c in range(4)]
        for (r, c), im in cells.items():
            n = names[r][c]
            if not n:
                continue
            # en vol, l'aile baissée descend sous les pattes : hauteur commune pour que le corps ne saute pas
            rows = (min(b[0] for b in fly), max(b[1] for b in fly)) if n.startswith("fly") else None
            save(crop(grey_smoke(im) if n in ("puff", "proud") else im, CREATURE, rows), n)
    for (r, c), im, _ in split(key_green(os.path.join(SHEETS, "dragon_effets.jpg")), 2, 4):
        n = FX[r][c]
        if not n:
            continue
        im = crop(im, FIRE)
        if n == "embers":
            q = int(im.shape[0] * 0.62)
            z = im[:q].astype(np.float32)
            z[..., 1] = np.minimum(z[..., 1], (z[..., 0] + z[..., 2]) / 2 * 1.02)
            im[:q] = z.astype(np.uint8)
        save(im, n)


def scenery():
    bg = cv2.cvtColor(cv2.imread(os.path.join(SHEETS, "dragon_decor.jpg")), cv2.COLOR_BGR2RGB)
    s = H / bg.shape[0]
    bg = cv2.resize(bg, None, fx=s, fy=s, interpolation=cv2.INTER_AREA)
    x = (bg.shape[1] - W) // 2
    bg = bg[:, x:x + W]
    tail = cv2.GaussianBlur(bg[H - UP:][::-1], (0, 0), 16).astype(np.float32)
    k = np.clip(np.linspace(1, -1.2, UP), 0, 1)[:, None, None]
    f = np.vstack([bg[UP:].astype(np.float32), tail * k + np.array([44, 32, 44]) * (1 - k)])
    r, g, b = f[..., 0], f[..., 1], f[..., 2]
    lava = np.clip((r - b - 60) / 80, 0, 1) * np.clip((r - 190) / 40, 0, 1)
    lava[:1200] = 0
    crystal = np.clip((np.minimum(r, b) - g - 55) / 40, 0, 1)
    crystal[:1400] = 0
    keep = cv2.GaussianBlur(np.maximum(lava, crystal * 0.6), (0, 0), 3)[..., None]
    glow = cv2.GaussianBlur(cv2.resize(lava.astype(np.float32), (W // 4, H // 4)), (0, 0), 14)
    big = cv2.resize(glow, (W, H))[..., None]
    night = f * np.array([0.33, 0.38, 0.62]) * (1 - keep) + f * keep + big * np.array([150, 60, 10])
    hot = glow[..., None] * np.array([90, 38, 8]) + cv2.resize(lava.astype(np.float32), (W // 4, H // 4))[..., None] * 25
    for n, im in (("dusk", f), ("night", night), ("glow", hot)):
        Image.fromarray(np.clip(im, 0, 255).astype(np.uint8)).save(os.path.join(OUT, f"{n}.webp"), quality=93, method=6)


if __name__ == "__main__":
    os.makedirs(OUT, exist_ok=True)
    creatures()
    scenery()
    print(len(os.listdir(OUT)), "fichiers dans", OUT)
