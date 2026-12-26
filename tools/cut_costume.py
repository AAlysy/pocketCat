#!/usr/bin/env python3
"""
Découpe une planche de costume (4 x 4, fond vert) et la planche de magie (fumée, monocle).

  python tools/cut_costume.py

Planche de costume : ligne 1 = arrivée, 2 = départ, 3 = retour réussi, 4 = retour bredouille.
Sorties : sprites/<pelage>/<costume>_<arrive|depart|succes|echec>_<0-3>.png (+ _collar)
          sprites/magic/<smoke|monocle>_<0-3>.png
Pour une nouvelle tenue : ajouter sa planche dans tools/sheets/ et son nom dans COSTUMES.
"""
import os

import numpy as np
from PIL import Image
from scipy import ndimage

from cut_sheets import OUT, SHEETS, bbox, place, skin_targets, split_collar

COSTUMES = {"detective": "detective.jpg"}
ROWS = ["arrive", "depart", "succes", "echec"]
CAT_HEIGHT = 275      # chat debout avec sa casquette (le chat assis fait 227 px)
SMOKE_WIDTH = 385     # le grand nuage cache tout le chat
MONOCLE_WIDTH = 105


def key_green(path):
    """Fond vert -> alpha, en retirant la part de vert des bords semi-transparents."""
    a = np.asarray(Image.open(path).convert("RGB")).astype(np.float32)
    ex = a[..., 1] - np.maximum(a[..., 0], a[..., 2])
    al = np.clip(1 - (ex - 12) / 188, 0, 1)
    al[al < 0.05] = 0
    col = np.clip((a - (1 - al[..., None]) * np.array([0, 255, 0])) / np.maximum(al, 0.05)[..., None], 0, 255)
    col[..., 1] = np.minimum(col[..., 1], np.maximum(col[..., 0], col[..., 2]) + 4)
    return np.dstack([col, al * 255]).astype(np.uint8)


def split(rgba, rows, cols):
    """Par composantes connexes : une queue qui dépasse de sa case n'est pas coupée."""
    h, w = rgba.shape[:2]
    solid = rgba[..., 3] > 40
    lab, n = ndimage.label(ndimage.binary_dilation(solid, iterations=3))
    size = ndimage.sum(solid, lab, range(1, n + 1))
    groups = {}
    for i, sl in enumerate(ndimage.find_objects(lab)):
        if size[i] < 25:
            continue
        cy, cx = (sl[0].start + sl[0].stop) / 2, (sl[1].start + sl[1].stop) / 2
        groups.setdefault((int(cy * rows / h), int(cx * cols / w)), []).append((i + 1, sl, size[i]))
    for cell, parts in sorted(groups.items()):
        out = rgba.copy()
        out[~np.isin(lab, [p[0] for p in parts])] = 0
        yield cell, out, max(parts, key=lambda p: p[2])[1]


def grey_fur(a):
    """Pelage gris-bleu : bleu dominant mais peu saturé (exclut yeux, tweed, blanc et contours)."""
    rgb = a[..., :3].astype(np.float32)
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    mx, mn = rgb.max(-1), rgb.min(-1)
    s = (mx - mn) / np.maximum(mx, 1)
    return (b > g) & (g >= r - 6) & (s > 0.14) & (s < 0.48) & (mx > 60) & (mx < 215) & (a[..., 3] > 0)


def main():
    targets, _ = skin_targets()
    for costume, sheet in COSTUMES.items():
        cells = list(split(key_green(os.path.join(SHEETS, sheet)), 4, 4))
        assert len(cells) == 16, len(cells)
        y0, y1, _, _ = bbox(cells[0][1])
        scale = CAT_HEIGHT / (y1 - y0)
        ref = cells[0][1][grey_fur(cells[0][1])][:, :3].astype(np.float32)
        for (r, c), rgba, _ in cells:
            y0, y1, x0, x1 = bbox(rgba)
            # centrage sur le corps, pas sur la queue ni la canne : le chat ne saute pas entre deux poses
            mid = int(np.median(np.where(rgba[..., 3] > 128)[1]))
            half = max(mid - x0, x1 - mid)
            pad = half + 4
            rgba = np.pad(rgba, ((0, 0), (pad, pad), (0, 0)))
            box = (y0, y1, mid + pad - half, mid + pad + half)
            body, collar = split_collar(rgba)
            mask = grey_fur(body)
            soft = ndimage.gaussian_filter(mask.astype(np.float32), 0.8)[..., None]
            for skin, (tm, ts) in targets.items():
                b = body
                if skin != "grey":
                    rgb = body[..., :3].astype(np.float32)
                    new = np.clip((rgb - ref.mean(0)) / np.maximum(ref.std(0), 1) * np.minimum(ts, 40) + tm, 0, 255)
                    b = body.copy()
                    b[..., :3] = rgb * (1 - soft) + new * soft
                name = os.path.join(OUT, skin, f"{costume}_{ROWS[r]}_{c}")
                place(b, "floor", scale, box).save(f"{name}.png", optimize=True)
                place(collar, "floor", scale, box).save(f"{name}_collar.png", optimize=True)

    d = os.path.join(OUT, "magic")
    os.makedirs(d, exist_ok=True)
    cells = {k: (im, big) for k, im, big in split(key_green(os.path.join(SHEETS, "magic.jpg")), 2, 4)}
    big = cells[(0, 2)][1][1]
    smoke = SMOKE_WIDTH / (big.stop - big.start)
    rings = {}
    for (r, c), (im, big) in cells.items():
        y0, y1, x0, x1 = bbox(im)
        if r == 0:
            cy, cx = ((big[0].start + big[0].stop) // 2, (big[1].start + big[1].stop) // 2) if c < 3 else ((y0 + y1) // 2, (x0 + x1) // 2)
            half, scale, name = 345, smoke, "smoke"
        else:                      # centre du verre, pas de la chaînette
            wide = np.where((im[..., 3] > 100).sum(1) > 60)[0]
            cy = (wide[0] + wide[-1]) // 2
            cols = np.where((im[cy - 60:cy + 60, :, 3] > 100).sum(0) > 40)[0]
            cx = (cols[0] + cols[-1]) // 2
            half, scale, name = 300, MONOCLE_WIDTH / 256, "monocle"
        im = np.pad(im, ((half, half), (half, half), (0, 0)))
        crop = im[cy:cy + 2 * half, cx:cx + 2 * half].copy()
        if r == 1:
            rings[c] = crop
            if c == 2:             # verre resté vert sur la planche : on reprend celui de la 1re case
                yy, xx = np.ogrid[:2 * half, :2 * half]
                glass = (yy - half) ** 2 + (xx - half) ** 2 < 99 ** 2
                crop[glass] = rings[0][glass]
        n = round(2 * half * scale)
        Image.fromarray(crop).resize((n, n), Image.LANCZOS).save(os.path.join(d, f"{name}_{c}.png"), optimize=True)
    print("costumes et magie écrits dans", OUT)


if __name__ == "__main__":
    main()
