#!/usr/bin/env python3
"""
Découpe les planches Gemini (fond vert, grille 4 x 2) en sprites PocketCat.

  python tools/cut_sheets.py

- retire le fond vert (chroma key + suppression du débordement de vert)
- enlève les petits débris et les traits de « mur » ou de « plafond » dessinés par Gemini
- sépare le collier magenta en calque `*_collar.png` (masque blanc, recoloré selon l'humeur dans l'app)
- met tout à l'échelle des sprites d'origine (279 x 287, chat assis ≈ 227 px de haut)
- recolore le pelage roux vers les 5 pelages (red, orange, grey, black, white)
- la souris va dans sprites/mouse/
"""
import colorsys
import os
import sys

import numpy as np
from PIL import Image
from scipy import ndimage

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SHEETS = os.path.join(ROOT, "tools", "sheets")
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "sprites")

# nom de planche -> (fichier, [(ligne, colonne, nom, ancrage)])  ancrage : floor | wall | ceiling
PLAN = {
    "wall": ("wall.jpg", [
        (0, 0, "cling_panic_0", "wall"), (0, 1, "cling_panic_1", "wall"),
        (0, 2, "cling_0", "wall"), (0, 3, "cling_1", "wall"),
        (1, 0, "climb_0", "wall"), (1, 1, "climb_1", "wall"),
        (1, 2, "climb_2", "wall"), (1, 3, "climb_3", "wall"),
    ]),
    "ceiling": ("ceiling.jpg", [
        (0, 0, "hang_0", "ceiling"), (0, 1, "hang_1", "ceiling"),
        (0, 2, "hang_2", "ceiling"), (0, 3, "hang_panic", "ceiling"),
        (1, 0, "hang_one_0", "ceiling"), (1, 2, "hang_one_1", "ceiling"),
    ]),
    "jump_shake": ("jump_shake.jpg", [
        (0, 0, "jump_crouch", "floor"), (0, 1, "jump_up", "floor"),
        (0, 2, "jump_air", "floor"), (0, 3, "jump_fall", "floor"),
        (1, 0, "puff", "floor"), (1, 1, "puff_dizzy", "floor"),
        (1, 2, "dizzy_stars", "floor"), (1, 3, "flat_claws", "floor"),
    ]),
    "hunt": ("hunt.jpg", [
        (0, 0, "hunt_0", "floor"), (0, 1, "hunt_1", "floor"),
        (0, 2, "pounce", "floor"), (0, 3, "pounce_land", "floor"),
        (1, 0, "caught", "floor"), (1, 1, "missed", "floor"),
        (1, 2, "sulk", "floor"), (1, 3, "dash", "floor"),
    ]),
    "mouse": ("mouse.png", [
        (0, 0, "run_0", "floor"), (0, 1, "run_1", "floor"), (0, 2, "run_2", "floor"), (0, 3, "run_3", "floor"),
        (1, 0, "look", "floor"), (1, 1, "tease", "floor"), (1, 2, "scared", "floor"), (1, 3, "dizzy", "floor"),
    ]),
}

SIT_HEIGHT = 227          # hauteur du chat assis dans les sprites d'origine
SCALE_REF = ("hunt", "sulk")   # frame assise servant d'étalon
MOUSE_HEIGHT = 140        # la souris est plus petite que le chat
PAD = 9                   # marge (identique au bas des sprites d'origine)


def cells(img, rows=2, cols=4, inset=14):
    w, h = img.size
    cw, ch = w / cols, h / rows
    for r in range(rows):
        for c in range(cols):
            box = (int(c * cw + inset), int(r * ch + inset), int((c + 1) * cw - inset), int((r + 1) * ch - inset))
            yield r, c, img.crop(box)


def key_green(cell):
    a = np.asarray(cell.convert("RGB")).astype(np.float32)
    r, g, b = a[..., 0], a[..., 1], a[..., 2]
    greenness = g - np.maximum(r, b)
    alpha = np.clip((95 - greenness) / 60.0, 0, 1)
    # débordement de vert sur les bords
    g2 = np.minimum(g, np.maximum(r, b) + 12)
    rgba = np.dstack([r, g2, b, alpha * 255]).astype(np.uint8)
    return rgba


def clean(rgba):
    alpha = rgba[..., 3] > 40
    lab, n = ndimage.label(alpha)
    if n == 0:
        return rgba
    sizes = ndimage.sum(alpha, lab, range(1, n + 1))
    biggest = sizes.max()
    keep = np.zeros(n + 1, bool)
    for i, s in enumerate(sizes, start=1):
        sl = ndimage.find_objects((lab == i).astype(int))[0]
        hgt = sl[0].stop - sl[0].start
        wid = sl[1].stop - sl[1].start
        thin_line = hgt <= 14 and wid > 60          # trait de plafond / de mur
        keep[i] = s > biggest * 0.004 and not thin_line
    mask = keep[lab]
    # garder l'antialiasing autour des parties conservées
    mask = ndimage.binary_dilation(mask, iterations=2)
    rgba = rgba.copy()
    rgba[..., 3] = np.where(mask, rgba[..., 3], 0)
    return rgba


def split_collar(rgba):
    rgb = rgba[..., :3].astype(np.float32) / 255
    mx, mn = rgb.max(-1), rgb.min(-1)
    v = mx
    s = np.where(mx > 0, (mx - mn) / np.maximum(mx, 1e-6), 0)
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    # magenta / violet : rouge et bleu nettement au-dessus du vert
    magenta = (np.minimum(r, b) - g > 0.18) & (s > 0.35) & (v > 0.25) & (rgba[..., 3] > 0)
    magenta = ndimage.binary_opening(magenta, iterations=1)
    collar = np.zeros_like(rgba)
    lum = (0.55 + 0.45 * v / max(v[magenta].max(), 1e-6) if magenta.any() else v)
    collar[..., 0] = collar[..., 1] = collar[..., 2] = 255
    collar[..., 3] = np.where(magenta, rgba[..., 3], 0)
    body = rgba.copy()
    grey = (np.clip(lum, 0, 1) * 225).astype(np.uint8) if magenta.any() else None
    if grey is not None:
        for k in range(3):
            body[..., k] = np.where(magenta, grey, body[..., k])
    return body, collar


def bbox(rgba):
    ys, xs = np.where(rgba[..., 3] > 20)
    return ys.min(), ys.max() + 1, xs.min(), xs.max() + 1


def tight(rgba, box=None):
    y0, y1, x0, x1 = box or bbox(rgba)
    return rgba[y0:y1, x0:x1]


def place(rgba, anchor, scale, box=None):
    """box : cadre commun au corps et au collier, pour qu'ils restent superposés."""
    im = Image.fromarray(np.ascontiguousarray(tight(rgba, box)))
    w, h = im.size
    im = im.resize((max(1, round(w * scale)), max(1, round(h * scale))), Image.LANCZOS)
    w, h = im.size
    # ancrage : on garde une marge PAD du côté du support (sol, mur à droite, plafond)
    if anchor == "floor":
        canvas = Image.new("RGBA", (w + 2 * PAD, h + PAD + 2), (0, 0, 0, 0))
        canvas.paste(im, (PAD, 2))
    elif anchor == "wall":
        canvas = Image.new("RGBA", (w + PAD + 2, h + 2 * PAD), (0, 0, 0, 0))
        canvas.paste(im, (2, PAD))
    else:  # ceiling
        canvas = Image.new("RGBA", (w + 2 * PAD, h + PAD + 2), (0, 0, 0, 0))
        canvas.paste(im, (PAD, PAD))
    return canvas


# --- recoloration du pelage roux vers les autres pelages ---------------------------------
def fur_mask(arr):
    rgb = arr[..., :3].astype(np.float32) / 255
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    mx, mn = rgb.max(-1), rgb.min(-1)
    s = np.where(mx > 0, (mx - mn) / np.maximum(mx, 1e-6), 0)
    # roux/brique : rouge dominant, vert > bleu, bien saturé (exclut rose des oreilles, blanc, contour noir)
    return (r >= g) & (g >= b - 0.02) & (s > 0.45) & (mx > 0.18) & (r - b > 0.25) & (arr[..., 3] > 0)


def skin_targets():
    targets = {}
    for skin in ["red", "orange", "grey", "black", "white"]:
        a = np.asarray(Image.open(os.path.join(OUT, skin, "sit.png")).convert("RGBA")).astype(np.float32)
        targets[skin] = a
    ref = targets["red"]
    m = fur_mask(ref.astype(np.uint8))
    ref_fur = ref[m][:, :3]
    out = {}
    for skin, a in targets.items():
        # même zone de pelage (les sprites d'origine partagent la même pose) -> couleur moyenne + luminosité
        fur = a[m][:, :3]
        out[skin] = (fur.mean(0), fur.std(0))
    return out, (ref_fur.mean(0), ref_fur.std(0))


def recolor(rgba, target, ref):
    arr = rgba.astype(np.float32)
    m = fur_mask(rgba)
    (tm, ts), (rm, rs) = target, ref
    rgb = arr[..., :3]
    # transfert de couleur simple (moyenne / écart-type par canal) sur le pelage seulement
    new = (rgb - rm) / np.maximum(rs, 1) * ts + tm
    arr[..., :3] = np.where(m[..., None], np.clip(new, 0, 255), rgb)
    return arr.astype(np.uint8)


def main():
    frames = {}   # (planche, nom) -> (rgba, ancrage)
    for sheet, (fname, items) in PLAN.items():
        img = Image.open(os.path.join(SHEETS, fname))
        wanted = {(r, c): (n, anc) for r, c, n, anc in items}
        for r, c, cell in cells(img):
            if (r, c) in wanted:
                n, anc = wanted[(r, c)]
                frames[(sheet, n)] = (clean(key_green(cell)), anc)

    ref = tight(frames[SCALE_REF][0])
    cat_scale = SIT_HEIGHT / ref.shape[0]
    mouse_ref = tight(frames[("mouse", "look")][0])
    mouse_scale = MOUSE_HEIGHT / mouse_ref.shape[0]
    print(f"échelle chat = {cat_scale:.3f}, souris = {mouse_scale:.3f}")

    targets, red_ref = skin_targets()
    for (sheet, name), (rgba, anchor) in frames.items():
        if sheet == "mouse":
            d = os.path.join(OUT, "mouse")
            os.makedirs(d, exist_ok=True)
            place(rgba, anchor, mouse_scale).save(os.path.join(d, f"{name}.png"), optimize=True)
            continue
        body, collar = split_collar(rgba)
        box = bbox(rgba)
        for skin, tgt in targets.items():
            d = os.path.join(OUT, skin)
            b = body if skin == "red" else recolor(body, tgt, red_ref)
            place(b, anchor, cat_scale, box).save(os.path.join(d, f"{name}.png"), optimize=True)
            place(collar, anchor, cat_scale, box).save(os.path.join(d, f"{name}_collar.png"), optimize=True)
    print(f"{len(frames)} frames écrites dans {OUT}")


if __name__ == "__main__":
    sys.exit(main())
