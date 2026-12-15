# Goldenage Retro
# Copyright © 2026 Doug Trier
#
# Licensed under the Apache License, Version 2.0.
# See the LICENSE file in the project root for license information.
# SPDX-License-Identifier: Apache-2.0

"""Cut the GoldenAge Records turntable sprite sheet into the asset pack for The Hop.

The sheet is source artwork kept outside the repository. This tool is run by hand when the sheet or the
cutting rules change; the WebP files and the manifest it writes are what is committed and shipped. It is
not part of any build or gate, and needs Pillow, NumPy and OpenCV.

    python -B scripts/build_hop_assets.py --sheet "<path to the sprite sheet PNG>"

What it deliberately does not do: it never reads the sheet's bottom row of album covers. Only the two
blank paper sleeves and the crate are cut from that row, by fixed rectangles that exclude every cover.

Everything is written at two pixels per "deck unit" (one deck unit is one pixel of the sheet's own
turntable), so one scale places every sprite. Positions in the manifest are in deck units.
"""

from __future__ import annotations

import argparse
import json
import math
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont

SCALE = 2
OUT = Path(__file__).resolve().parents[1] / "app" / "src" / "main" / "assets" / "the-hop"

# The turntable in the sheet, and the parts of it that matter, in deck units (sheet pixels from DECK_ORIGIN).
DECK_ORIGIN = (14, 6)
DECK_SIZE = (586, 506)
SPINDLE = (218.8, 242.0)
PLATTER_RADIUS = 185.0
ARM_BASE = (471.0, 134.0)
ARM_BASE_RADIUS = 84.0
DIAL = (518.5, 220.0)
DIAL_RADIUS = 23.0
PLATE = [(434, 272.5), (553, 272.5), (553, 476), (32, 476), (32, 434), (389, 434), (434, 381)]
LP_RADIUS = 158.0
LP_LABEL_RADIUS = 53.0
SINGLE_RADIUS = 92.0
SINGLE_LABEL_RADIUS = 46.5
SINGLE_HOLE_RADIUS = 20.0
ARM_SCALE = 1.30


def premultiplied_resize(rgba: np.ndarray, size: tuple[int, int]) -> np.ndarray:
    """Lanczos resize that does not drag the colour of transparent pixels into the edges."""
    alpha = rgba[..., 3:4].astype(np.float32) / 255
    pre = np.dstack([rgba[..., :3].astype(np.float32) * alpha, alpha * 255])
    out = cv2.resize(pre, size, interpolation=cv2.INTER_LANCZOS4)
    a = np.clip(out[..., 3:4], 0, 255)
    rgb = np.where(a > 0.5, out[..., :3] * 255 / np.maximum(a, 0.5), 0)
    return np.dstack([np.clip(rgb, 0, 255), a]).astype(np.uint8)


def crisp(rgba: np.ndarray, amount: float = 0.45) -> np.ndarray:
    """A light unsharp mask on colour only, so an enlarged photograph does not read as soft."""
    rgb = rgba[..., :3].astype(np.float32)
    sharp = np.clip(rgb + (rgb - cv2.GaussianBlur(rgb, (0, 0), 1.2)) * amount, 0, 255)
    return np.dstack([sharp, rgba[..., 3:4]]).astype(np.uint8)


def enlarge(rgba: np.ndarray, factor: float = SCALE) -> np.ndarray:
    h, w = rgba.shape[:2]
    return crisp(premultiplied_resize(rgba, (round(w * factor), round(h * factor))))


def clean_alpha(rgba: np.ndarray, floor: int = 28) -> np.ndarray:
    """Drops the faint glow the sheet has around every sprite and makes solid pixels fully solid."""
    out = rgba.copy()
    a = out[..., 3].astype(np.float32)
    a = np.clip((a - floor) * 255 / (250 - floor), 0, 255)
    out[..., 3] = a.astype(np.uint8)
    return out


class Deck:
    """The turntable with its baked-in tonearm taken out, so a separate arm can swing over it."""

    def __init__(self, sheet: Image.Image):
        ox, oy = DECK_ORIGIN
        self.a = np.array(sheet.crop((ox, oy, ox + DECK_SIZE[0], oy + DECK_SIZE[1])))
        self.h, self.w = self.a.shape[:2]
        self.yy, self.xx = np.mgrid[0:self.h, 0:self.w]

    def circle(self, centre, radius):
        return (self.xx - centre[0]) ** 2 + (self.yy - centre[1]) ** 2 <= radius * radius

    def polygon(self, points, oversample: int = 1) -> np.ndarray:
        big = Image.new("L", (self.w * oversample, self.h * oversample), 0)
        ImageDraw.Draw(big).polygon([(x * oversample, y * oversample) for x, y in points], fill=255)
        return np.array(big.resize((self.w, self.h), Image.BOX)).astype(np.float32) / 255

    def arm_mask(self) -> np.ndarray:
        def z(x, y):  # measured on a 2.5x enlargement of the sheet
            return (x / 2.5 + 10 - DECK_ORIGIN[0], y / 2.5 - DECK_ORIGIN[1])
        mask = Image.new("L", (self.w, self.h), 0)
        draw = ImageDraw.Draw(mask)
        tube = [(1195, 330), (1180, 400), (1165, 480), (1150, 560), (1135, 640), (1115, 700), (1085, 760),
                (1050, 810), (1010, 850), (960, 900)]
        draw.line([z(*p) for p in tube], fill=255, width=36, joint="curve")
        shell = [(985, 800), (1065, 860), (1048, 950), (1052, 992), (900, 1050), (835, 990), (950, 830)]
        draw.polygon([z(*p) for p in shell], fill=255)
        draw.line([z(1225, 375), z(1375, 535)], fill=255, width=22)
        return cv2.dilate((np.array(mask) > 0).astype(np.uint8), np.ones((7, 7), np.uint8)) > 0

    @staticmethod
    def weighted_blur(img, weight, sigma):
        w = weight.astype(np.float32)
        num = cv2.GaussianBlur(img.astype(np.float32) * w[..., None], (0, 0), sigma)
        den = cv2.GaussianBlur(w, (0, 0), sigma)
        return num / np.maximum(den, 1e-4)[..., None]

    def wood(self, before, todo, source, seed: int = 1964):
        """Wood where the arm lay: broad shading from the wood around it, grain drawn as left-to-right streaks."""
        lum = before.astype(np.float32).mean(axis=2)
        calm = source & (lum < np.percentile(lum[source], 85))
        near = np.clip(cv2.GaussianBlur(calm.astype(np.float32), (0, 0), 10) / 0.08, 0, 1)[..., None]
        low = self.weighted_blur(before, calm, 10) * near + self.weighted_blur(before, calm, 40) * (1 - near)
        smooth = self.weighted_blur(before, source, 4).mean(axis=2)
        fine = np.std(np.log(np.maximum(lum, 1))[source] - np.log(np.maximum(smooth, 1))[source])
        rng = np.random.default_rng(seed)

        def streaks(sx, sy):
            n = cv2.GaussianBlur(rng.standard_normal((self.h, self.w)).astype(np.float32), (0, 0), sigmaX=sx, sigmaY=sy)
            return n / n.std()
        grain = 0.8 * streaks(5, 0.5) + 0.45 * streaks(13, 0.8) + 0.35 * streaks(1.5, 0.45)
        grain = grain / grain.std() * fine * 0.7
        out = before.copy()
        out[todo] = np.clip(low * np.exp(grain)[..., None], 0, 255).astype(np.uint8)[todo]
        return out

    def metal(self, rgb, todo, source, patch: int = 3, reach=(40, 60)):
        """Brushed metal where the arm lay, copied patch by patch from the plate beside it."""
        rgb = rgb.copy()
        todo = todo.copy()
        size = 2 * patch + 1
        src = rgb.copy()
        srcmask = cv2.erode(source.astype(np.uint8), np.ones((size, size), np.uint8)) > 0
        usable = source | todo
        while todo.any():
            have = (~todo) & usable
            conf = cv2.boxFilter(have.astype(np.float32), -1, (size, size), normalize=False)
            conf[~todo] = -1
            y, x = np.unravel_index(np.argmax(conf), conf.shape)
            window = rgb[y - patch:y + patch + 1, x - patch:x + patch + 1]
            known = have[y - patch:y + patch + 1, x - patch:x + patch + 1]
            y0, y1 = max(y - reach[0], 0), min(y + reach[0], self.h)
            x0, x1 = max(x - reach[1], 0), min(x + reach[1], self.w)
            region = src[y0:y1, x0:x1]
            score = cv2.matchTemplate(region, window, cv2.TM_SQDIFF,
                                      mask=np.repeat(known[..., None], 3, 2).astype(np.uint8))
            score = np.where(srcmask[y0 + patch:y1 - patch, x0 + patch:x1 - patch], score, np.inf)
            by, bx = np.unravel_index(np.argmin(score), score.shape)
            hole = todo[y - patch:y + patch + 1, x - patch:x + patch + 1]
            window[hole] = region[by:by + size, bx:bx + size][hole]
            todo[y - patch:y + patch + 1, x - patch:x + patch + 1] = False
        return rgb

    def base_disc(self, rgb, original, hidden):
        """The arm's base redrawn as one ring profile: the arm hid too much of it to keep its screws."""
        ys, xs = np.nonzero(self.circle(ARM_BASE, ARM_BASE_RADIUS))
        r = np.hypot(xs - ARM_BASE[0], ys - ARM_BASE[1])
        keep = ~hidden[ys, xs]
        profile = np.zeros((int(ARM_BASE_RADIUS * 2) + 3, 3))
        for k in range(len(profile)):
            ring = (np.abs(r * 2 - k) < 0.75) & keep
            if ring.sum() >= 3:
                profile[k] = np.median(original[ys[ring], xs[ring]], axis=0)
        good = [k for k in range(len(profile)) if profile[k].any()]
        for k in range(len(profile)):
            if not profile[k].any():
                profile[k] = profile[min(good, key=lambda g: abs(g - k))]
        f = r * 2
        i0 = np.floor(f).astype(int)
        t = (f - i0)[:, None]
        disc = profile[i0] * (1 - t) + profile[np.minimum(i0 + 1, len(profile) - 1)] * t
        edge = np.clip((ARM_BASE_RADIUS - r) / 1.5, 0, 1)[:, None]
        rgb[ys, xs] = (disc * edge + rgb[ys, xs] * (1 - edge)).astype(np.uint8)

    def build(self) -> np.ndarray:
        a, h, w, xx, yy = self.a, self.h, self.w, self.xx, self.yy
        original = a[..., :3]
        rgb = original.copy()
        arm = self.arm_mask()
        on_platter = self.circle(SPINDLE, PLATTER_RADIUS)
        on_dial = self.circle(DIAL, DIAL_RADIUS)
        plate = self.polygon(PLATE) > 0.5
        # The counterweight hid the right-hand lid hinge and the frame under it; the left hinge is the same part.
        x0, y0, x1, y1 = 447, 18, 516, 104
        hinge = np.zeros((h, w), bool)
        hinge[y0:y1, x0:x1] = True
        found = cv2.matchTemplate(rgb[0:40, 40:260], rgb[0:34, x0:x1], cv2.TM_SQDIFF_NORMED)
        sx = 40 + cv2.minMaxLoc(found)[2][0]
        rgb[y0:y1, x0:x1] = rgb[y0:y1, sx:sx + (x1 - x0)]
        # The platter is the same above and below its centre; the dial left and right of its own.
        ys, xs = np.nonzero(arm & on_platter)
        rgb[ys, xs] = rgb[np.clip(np.round(2 * SPINDLE[1] - ys).astype(int), 0, h - 1), xs]
        ys, xs = np.nonzero(arm & on_dial)
        rgb[ys, xs] = rgb[ys, np.round(2 * DIAL[0] - xs).astype(int)]
        panel = np.zeros((h, w), bool)
        panel[52:432, 26:556] = True
        inner = np.zeros((h, w), bool)
        inner[62:426, 36:546] = True
        screws = np.zeros((h, w), bool)
        for centre in [(51, 77.5), (536.5, 75), (442.5, 67.5), (50, 419)]:
            screws |= self.circle(centre, 11)
        clean_wood = (inner & ~self.circle(SPINDLE, PLATTER_RADIUS + 5) & ~self.circle(ARM_BASE, ARM_BASE_RADIUS + 18)
                      & ~plate & ~self.circle(DIAL, DIAL_RADIUS + 6) & ~screws & ~arm & ~hinge)
        todo = arm & panel & ~on_platter & ~self.circle(ARM_BASE, ARM_BASE_RADIUS - 2) & ~on_dial
        wood = self.wood(rgb, todo, clean_wood)
        lettering = np.zeros((h, w), bool)
        for x, y, bw, bh in [(455, 295, 95, 50), (440, 385, 115, 55)]:
            lettering[y:y + bh, x:x + bw] = True
        plate_source = cv2.erode((plate & ~arm & ~lettering & (yy < 432) & (xx > 392)).astype(np.uint8),
                                 np.ones((5, 5), np.uint8)) > 0
        near_plate = cv2.dilate(plate.astype(np.uint8), np.ones((3, 3), np.uint8)).astype(bool)
        metal = self.metal(rgb, todo & near_plate, plate_source)
        cover = self.polygon(PLATE, oversample=4)[..., None]
        rgb[todo] = (metal * cover + wood * (1 - cover)).astype(np.uint8)[todo]
        self.base_disc(rgb, original, arm | hinge)
        out = np.dstack([rgb, a[..., 3]])
        out[..., 3][DECK_SIZE[1] - 1:, :] = 0
        return clean_alpha(out)


def cut(sheet: np.ndarray, box) -> np.ndarray:
    """One sprite by its rectangle in the sheet, without the corners of any neighbour that reach into it."""
    x0, y0, x1, y1 = box
    out = sheet[y0:y1, x0:x1].copy()
    count, labels, stats, _ = cv2.connectedComponentsWithStats((out[..., 3] > 128).astype(np.uint8), connectivity=8)
    if count > 2:
        main = 1 + int(np.argmax(stats[1:, cv2.CC_STAT_AREA]))
        # Small separate pieces close to the main one belong to it (the adapter is drawn as loose arcs).
        near = cv2.dilate((labels == main).astype(np.uint8), np.ones((15, 15), np.uint8)) > 0
        keep = np.zeros(labels.shape, bool)
        for k in range(1, count):
            if k == main or near[labels == k].any():
                keep |= labels == k
        keep = cv2.dilate(keep.astype(np.uint8), np.ones((5, 5), np.uint8)) > 0
        out[..., 3] = np.where(keep, out[..., 3], 0)
    return clean_alpha(out)


def vinyl(radius: float, label_radius: float, gaps: list[float], seed: int) -> np.ndarray:
    """A record's playing surface, drawn rather than enlarged so its grooves stay sharp at any size.

    Only the vinyl is here: the label, the centre hole and the moving sheen are drawn by the app, so the same
    disc serves every record and nothing lit is baked into something that turns.
    """
    n = int(math.ceil(radius * SCALE)) * 2
    c = (n - 1) / 2
    yy, xx = np.mgrid[0:n, 0:n].astype(np.float32)
    r = np.hypot(xx - c, yy - c) / SCALE
    rng = np.random.default_rng(seed)
    steps = int(radius * 8)
    groove = cv2.GaussianBlur(rng.standard_normal((1, steps)).astype(np.float32), (0, 0), 1.1).ravel()
    groove = groove / groove.std()
    slow = cv2.GaussianBlur(rng.standard_normal((1, steps)).astype(np.float32), (0, 0), 24).ravel()
    slow = slow / slow.std()
    idx = np.clip((r * 8).astype(int), 0, steps - 1)
    tone = 17 + 5.0 * groove[idx] + 2.5 * slow[idx]
    lead_in = radius - 4.5
    dead_wax = label_radius + 8
    smooth = (r > lead_in) | (r < dead_wax)
    for gap in gaps:
        smooth |= np.abs(r - gap) < 0.9
    tone = np.where(smooth, 9.0, tone)
    tone = tone + 26 * np.exp(-((r - (radius - 0.9)) / 0.7) ** 2)        # the rounded outer edge catches light
    tone = tone + 9 * np.exp(-((r - (label_radius + 4.5)) / 0.5) ** 2)   # the run-out groove
    rgb = np.clip(np.dstack([tone, tone, tone * 1.06 + 1]), 0, 255)
    alpha = np.clip((radius - r) * SCALE + 0.5, 0, 1) * np.clip((r - label_radius) * SCALE + 0.5, 0, 1)
    return np.dstack([rgb, alpha * 255]).astype(np.uint8)


def fallback_sleeve(design: int, size: int = 512) -> np.ndarray:
    """An original GoldenAge Records sleeve for a record with no artwork of its own. No lettering is baked in."""
    palettes = [((24, 22, 20), (214, 170, 78)), ((20, 52, 60), (232, 208, 150)), ((92, 26, 30), (236, 196, 120))]
    ground, ink = palettes[design % len(palettes)]
    big = size * 2
    img = Image.new("RGB", (big, big), ground)
    draw = ImageDraw.Draw(img)
    cx = cy = big / 2
    if design % 3 == 0:
        for k in range(14):
            rad = big * (0.08 + 0.028 * k)
            draw.ellipse([cx - rad, cy - rad, cx + rad, cy + rad], outline=ink, width=3 if k % 4 else 7)
    elif design % 3 == 1:
        for k in range(48):
            ang = math.tau * k / 48
            inner, outer = big * 0.14, big * (0.46 if k % 2 else 0.40)
            draw.line([cx + inner * math.cos(ang), cy + inner * math.sin(ang),
                       cx + outer * math.cos(ang), cy + outer * math.sin(ang)], fill=ink, width=5)
        draw.ellipse([cx - big * 0.12, cy - big * 0.12, cx + big * 0.12, cy + big * 0.12], outline=ink, width=8)
    else:
        step = big // 8
        for gx in range(-1, 9):
            for gy in range(-1, 9):
                px, py = gx * step + (step // 2 if gy % 2 else 0), gy * step
                half = step * 0.36
                draw.polygon([(px, py - half), (px + half, py), (px, py + half), (px - half, py)], outline=ink, width=4)
    draw.rectangle([big * 0.03, big * 0.03, big * 0.97, big * 0.97], outline=ink, width=6)
    rgb = np.array(img.resize((size, size), Image.LANCZOS)).astype(np.float32)
    rng = np.random.default_rng(1957 + design)
    paper = cv2.GaussianBlur(rng.standard_normal((size, size)).astype(np.float32), (0, 0), 0.8)
    yy, xx = np.mgrid[0:size, 0:size]
    edge_wear = np.clip(np.minimum.reduce([xx, yy, size - 1 - xx, size - 1 - yy]) / 26, 0.82, 1)
    rgb = np.clip(rgb * (1 + 0.035 * paper)[..., None] * edge_wear[..., None], 0, 255)
    return np.dstack([rgb, np.full((size, size), 255)]).astype(np.uint8)


def blank_meter_faces(housing: np.ndarray, faces) -> np.ndarray:
    """Wipes the baked scales and needles off the meter faces: the app draws both, sharp, and moves the needles."""
    out = housing.copy()
    for x0, y0, x1, y1 in faces:
        face = out[y0:y1, x0:x1, :3].astype(np.float32)
        h, w = face.shape[:2]
        yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
        u, v = xx / w * 2 - 1, yy / h * 2 - 1
        terms = np.stack([np.ones_like(u), u, v, u * u, v * v, u * v], axis=-1).reshape(-1, 6)
        lum = face.mean(axis=2).ravel()
        # The glowing paper is the bright part; the scale, needle and hub are darker or redder than it.
        redness = (face[..., 0] - face[..., 2]).ravel()
        paper = (lum > np.percentile(lum, 45)) & (redness < np.percentile(redness, 80))
        coeffs = np.linalg.lstsq(terms[paper], face.reshape(-1, 3)[paper], rcond=None)[0]
        fitted = (terms @ coeffs).reshape(h, w, 3)
        feather = np.clip(np.minimum.reduce([xx, yy, w - 1 - xx, h - 1 - yy]) / 2.0, 0, 1)[..., None]
        out[y0:y1, x0:x1, :3] = np.clip(fitted * feather + face * (1 - feather), 0, 255).astype(np.uint8)
    return out


def fix_anti_skate(panel: np.ndarray) -> np.ndarray:
    """The sheet's scale reads "0 1 ? 2 3" over five ticks. It is redrawn as 0 1 2 3 over four."""
    big = enlarge(panel)
    x0, x1, y0, y1 = 8, 204, 172, 222                       # the numerals and their ticks, at output scale
    strip = big[y0:y1, x0:x1, :3].astype(np.float32)
    above, below = big[y0 - 6:y0 - 1, x0:x1, :3].mean(axis=0), big[y1 + 1:y1 + 4, x0:x1, :3].mean(axis=0)
    t = np.linspace(0, 1, y1 - y0)[:, None, None]
    brushed = strip - cv2.GaussianBlur(strip, (0, 0), sigmaX=6, sigmaY=0.1)
    brushed = np.clip(brushed, -5, 5)
    big[y0:y1, x0:x1, :3] = np.clip(above[None] * (1 - t) + below[None] * t + brushed * 0.5, 0, 255).astype(np.uint8)
    layer = Image.fromarray(big)
    draw = ImageDraw.Draw(layer)
    font = ImageFont.load_default(size=22)
    for k, digit in enumerate("0123"):
        x = 30 + k * (182 - 30) / 3
        draw.text((x, 184), digit, font=font, fill=(24, 22, 20, 255), anchor="mm", stroke_width=1,
                  stroke_fill=(24, 22, 20, 255))
        draw.line([(x, 200), (x, 216)], fill=(24, 22, 20, 255), width=3)
    return np.array(layer)


def lens(sheet: np.ndarray, centre, radius: float) -> np.ndarray:
    """One lit button lens as a round sprite with a soft edge."""
    x0, y0 = int(centre[0] - radius - 2), int(centre[1] - radius - 2)
    size = int(radius * 2 + 4)
    out = sheet[y0:y0 + size, x0:x0 + size].copy()
    yy, xx = np.mgrid[0:size, 0:size]
    r = np.hypot(xx + x0 - centre[0], yy + y0 - centre[1])
    out[..., 3] = (np.clip(radius - r + 0.5, 0, 1) * 255).astype(np.uint8)
    return enlarge(out)


def recolour(rgba: np.ndarray, hue: int) -> np.ndarray:
    hsv = cv2.cvtColor(rgba[..., :3], cv2.COLOR_RGB2HSV)
    hsv[..., 0] = hue
    return np.dstack([cv2.cvtColor(hsv, cv2.COLOR_HSV2RGB), rgba[..., 3]])


def save(name: str, rgba: np.ndarray, sprites: dict, quality: int = 90) -> None:
    path = OUT / name
    Image.fromarray(rgba, "RGBA").save(path, "WEBP", quality=quality, method=6, exact=False)
    sprites[name] = {"w": int(rgba.shape[1]), "h": int(rgba.shape[0]), "bytes": path.stat().st_size}


def build(sheet_path: Path) -> dict:
    image = Image.open(sheet_path).convert("RGBA")
    if image.size != (1536, 1024):
        raise SystemExit(f"Unexpected sheet size {image.size}; the cutting rectangles are for 1536x1024")
    sheet = np.array(image)
    OUT.mkdir(parents=True, exist_ok=True)
    for stale in OUT.glob("*.webp"):
        stale.unlink()
    sprites: dict = {}
    save("deck.webp", enlarge(Deck(image).build()), sprites, quality=92)
    sheet[10:200, 1075:1099, 3] = 0                          # the lid's corner reaches into the arm's rectangle
    arm = cut(sheet, (1075, 10, 1189, 301))
    save("tonearm.webp", enlarge(arm, SCALE * ARM_SCALE), sprites, quality=92)
    save("record-lp.webp", vinyl(LP_RADIUS, LP_LABEL_RADIUS, [136, 117, 99, 83], 33), sprites, quality=95)
    save("record-single.webp", vinyl(SINGLE_RADIUS, SINGLE_LABEL_RADIUS, [], 45), sprites, quality=95)
    adapter = cut(sheet, (514, 758, 575, 819))
    save("adapter-45.webp", enlarge(adapter, SCALE * 2 * SINGLE_HOLE_RADIUS / 55.0), sprites)
    housing = blank_meter_faces(cut(sheet, (1174, 671, 1525, 796)), [(21, 21, 163, 90), (190, 21, 331, 90)])
    save("vu-housing.webp", enlarge(housing), sprites, quality=92)
    save("panel-speed.webp", enlarge(cut(sheet, (649, 695, 773, 815))), sprites)
    save("panel-lift.webp", enlarge(cut(sheet, (1072, 692, 1167, 839))), sprites)
    save("panel-anti-skate.webp", fix_anti_skate(cut(sheet, (954, 693, 1064, 837))), sprites)
    start = lens(sheet, (863.3, 760.3), 21)
    save("lens-start.webp", start, sprites)
    save("lens-stop.webp", lens(sheet, (918.0, 760.3), 21), sprites)
    save("lens-cue.webp", recolour(start, 19), sprites)
    save("lamp-amber.webp", enlarge(cut(sheet, (1183, 801, 1294, 841))), sprites)
    save("lamp-off.webp", enlarge(cut(sheet, (1303, 802, 1408, 841))), sprites)
    save("lamp-red.webp", enlarge(cut(sheet, (1418, 801, 1516, 841))), sprites)
    # The bottom row: only the two blank paper sleeves and the crate. Every rectangle between them is a cover.
    save("sleeve-kraft.webp", enlarge(cut(sheet, (11, 845, 199, 1014))), sprites)
    save("sleeve-black.webp", enlarge(cut(sheet, (205, 856, 410, 1012))), sprites)
    save("crate.webp", enlarge(cut(sheet, (1320, 847, 1531, 1021))), sprites)
    for design in range(3):
        save(f"sleeve-goldenage-{design + 1}.webp", fallback_sleeve(design), sprites, quality=88)
    return manifest(sprites)


def manifest(sprites: dict) -> dict:
    return {
        "version": 1,
        "pixelsPerUnit": SCALE,
        "deck": {
            "width": DECK_SIZE[0], "height": DECK_SIZE[1],
            "spindle": list(SPINDLE), "platterRadius": PLATTER_RADIUS,
            "tonearmPivot": list(ARM_BASE),
            "powerLamp": [328, 443.5, 398, 469.5],
            "controls": {
                "speed33": [474.0, 334.0, 17.0], "speed45": [520.5, 334.0, 17.0],
                "cue": [436.0, 422.5, 17.0], "start": [479.5, 422.5, 17.0], "stop": [523.5, 422.5, 17.0],
            },
        },
        "tonearm": {
            # In the sprite's own deck units: its bearing, and the point of the stylus under the headshell.
            "pivot": [round((1139.0 - 1075) * ARM_SCALE, 2), round((76.0 - 10) * ARM_SCALE, 2)],
            "stylus": [round((1093.0 - 1075) * ARM_SCALE, 2), round((290.0 - 10) * ARM_SCALE, 2)],
            "restRadius": 199.0,
        },
        "records": {
            "lp": {"sprite": "record-lp.webp", "radius": LP_RADIUS, "labelRadius": LP_LABEL_RADIUS,
                   "leadIn": LP_RADIUS - 6, "leadOut": LP_LABEL_RADIUS + 10, "holeRadius": 2.6},
            "single": {"sprite": "record-single.webp", "radius": SINGLE_RADIUS, "labelRadius": SINGLE_LABEL_RADIUS,
                       "leadIn": SINGLE_RADIUS - 5, "leadOut": SINGLE_LABEL_RADIUS + 8,
                       "holeRadius": SINGLE_HOLE_RADIUS},
            "labelColours": ["#E9DFC3", "#D8402F", "#E89A1C", "#6CB4D8", "#9A5FB0", "#6FA83A", "#E8C21C", "#2F7FC2"],
        },
        "vu": {
            "sprite": "vu-housing.webp",
            "faces": {"left": [21, 21, 163, 90], "right": [190, 21, 331, 90]},
            "needlePivots": {"left": [92.0, 99.0], "right": [260.5, 99.0]},
            "needleLength": 66.0, "sweepDegrees": 46.0,
        },
        "panels": {
            "speed": {"sprite": "panel-speed.webp", "knob": [64.3, 65.3, 19.0], "mark33": [42, 22], "mark45": [88, 22]},
            "lift": {"sprite": "panel-lift.webp", "slot": [47.5, 46, 55.5, 130], "up": [25, 65, 14], "down": [25, 111, 14]},
            "antiSkate": {"sprite": "panel-anti-skate.webp", "scale": ["0", "1", "2", "3"]},
        },
        "sprites": sprites,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--sheet", required=True, type=Path, help="the GoldenAge Records turntable sprite sheet PNG")
    args = parser.parse_args()
    data = build(args.sheet)
    (OUT / "manifest.json").write_text(json.dumps(data, indent=1) + "\n", encoding="utf-8", newline="\n")
    total = sum(entry["bytes"] for entry in data["sprites"].values())
    print(f"WROTE {len(data['sprites'])} sprites, {total} bytes, to {OUT}")


if __name__ == "__main__":
    main()
