#!/usr/bin/env python3
"""Render real-skin player models plus their actual per-cube hitboxes.

The frames use the shipped 64x64 skin, the actual built-in elytra_fly and
ladder_up/ladder_stillness/ladder_down animations, and the same pose variables
the server hit-pose tracker reconstructs.  Each frame is rendered twice:
default inner-skin hitboxes (left) and PlayerHitboxOuterSkin=true (right).

This is an offline textured diagnostic renderer; it does not launch Minecraft
and is not an in-game GPU screenshot.
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
import tacz_textured_hitbox_render as render  # noqa: E402

ACTIONS = ("elytra", "ladder")
DELAY_MS = 50
WIDTH = 440
HEADER = 24
HEADER_TEXT = ("REAL SKIN MODEL + HITBOXES  |  orange = HEAD  |  cyan = BODY  |  "
               "left = inner default  |  right = outer config")


def caption(spec: dict, boxes, shown, layer: str) -> str:
    return f"{spec['label']}  |  {len(shown)}/{len(boxes)} vis  |  {layer}"


def header_strip(width: int, size: int = 12) -> Image.Image:
    strip = Image.new("RGB", (width, HEADER), render.BACKGROUND)
    draw = ImageDraw.Draw(strip)
    draw.text((10, 5), HEADER_TEXT, fill=render.MUTED, font=render.font(size))
    return strip


def fixed_bounds(scene: render.Scene, frames) -> tuple:
    bounds = [render.scene_bounds(
        scene.bones, scene.pose_for(spec),
        180.0 - spec.get("render_yaw", spec["body_yaw"])) for spec in frames]
    return render.union_bounds(bounds)


def render_frame(scene: render.Scene, spec: dict, bounds, size: int) -> Image.Image:
    inner, boxes, shown = scene.render(spec, outer=False, size=size, bounds=bounds)
    outer, outer_boxes, outer_shown = scene.render(spec, outer=True, size=size, bounds=bounds)
    inner = render.with_caption(inner, caption(spec, boxes, shown, "inner default"), 12)
    outer = render.with_caption(outer, caption(spec, outer_boxes, outer_shown, "outer config"), 12)
    pair = Image.new("RGB", (inner.width + outer.width, inner.height), render.BACKGROUND)
    pair.paste(inner, (0, 0))
    pair.paste(outer, (inner.width, 0))
    out = Image.new("RGB", (pair.width, pair.height + HEADER), render.BACKGROUND)
    out.paste(header_strip(pair.width), (0, 0))
    out.paste(pair, (0, HEADER))
    return out


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--skin", type=Path, default=render.DEFAULT_SKIN)
    parser.add_argument("--out-dir", type=Path, default=ROOT / "docs" / "status" / "figures")
    parser.add_argument("--frames-dir", type=Path, default=ROOT / "build" / "figures" / "hitbox_gif_frames")
    parser.add_argument("--actions", nargs="+", choices=ACTIONS, default=list(ACTIONS))
    parser.add_argument("--size", type=int, default=WIDTH)
    args = parser.parse_args()
    if not args.skin.exists():
        raise SystemExit(f"skin not found: {args.skin}")
    args.out_dir.mkdir(parents=True, exist_ok=True)
    scene = render.Scene(args.skin)

    for action in args.actions:
        frames = render.action_frames(action)
        bounds = fixed_bounds(scene, frames)
        folder = args.frames_dir / action
        folder.mkdir(parents=True, exist_ok=True)
        images = []
        for i, spec in enumerate(frames):
            image = render_frame(scene, spec, bounds, args.size)
            image.save(folder / f"frame_{i:04d}.png")
            images.append(image)
        # Use one shared palette built from sampled frames for a compact, clean GIF.
        sample = [images[i] for i in sorted({0, len(images) // 3, 2 * len(images) // 3, len(images) - 1})]
        palette_source = Image.new("RGB", (sample[0].width, sample[0].height * len(sample)))
        for j, im in enumerate(sample):
            palette_source.paste(im, (0, j * im.height))
        palette = palette_source.quantize(colors=256, method=Image.Quantize.MEDIANCUT)
        p_frames = [im.quantize(palette=palette, dither=Image.Dither.NONE) for im in images]
        target = args.out_dir / f"kinetic-hitbox-{action}.gif"
        p_frames[0].save(target, save_all=True, append_images=p_frames[1:],
                         duration=DELAY_MS, loop=0, disposal=2, optimize=False)
        print(f"{target}: {len(p_frames)} frames, {DELAY_MS} ms/frame, "
              f"{target.stat().st_size} B, {images[0].width}x{images[0].height}")


if __name__ == "__main__":
    main()
