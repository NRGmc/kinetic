#!/usr/bin/env python3
"""Assemble the real-skin review frames into looping GIFs.

The animated-frame renderer writes a caption bar into every PNG.  Older frames
could contain a tofu caption because the fallback font in this environment has
no usable Latin glyphs; this script crops that bar and redraws it with DejaVu,
then assembles the GIF.  It also keeps the frame PNGs themselves up to date.
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(Path(__file__).resolve().parent))
import tacz_textured_hitbox_render as render  # noqa: E402

FRAMES = ROOT / "build" / "figures" / "skin_gif_frames"
OUT = ROOT / "build" / "figures"
SPECS = {
    "walk": 50,
    "run": 40,
    "stand-turn": 50,
    "prone-bend": 50,
    "prone-crawl": 50,
    "four-directions": 50,
}


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--skin", type=Path, default=render.DEFAULT_SKIN)
    parser.add_argument("--out-dir", type=Path, default=OUT)
    args = parser.parse_args()
    if not args.skin.exists():
        raise SystemExit(f"skin not found: {args.skin}")
    scene = render.Scene(args.skin)
    for name, delay in SPECS.items():
        folder = FRAMES / name
        files = sorted(folder.glob("frame_*.png"))
        if not files:
            raise SystemExit(f"missing frames for {name}: {folder}")
        specs = render.action_frames(name)
        if len(files) != len(specs):
            raise SystemExit(f"{name}: {len(files)} frames, expected {len(specs)}")
        images = []
        for path, spec in zip(files, specs):
            image = Image.open(path).convert("RGB")
            body = image.crop((0, 0, image.width, image.height - 32))
            pose = scene.pose_for(spec)
            boxes = render.build_boxes(scene.bones, pose, False)
            shown = render.visible_boxes(boxes)
            image = render.with_caption(body, render.short_label(spec, boxes, shown))
            image.save(path)
            images.append(image)
        target = args.out_dir / f"tacz-skin-{name}.gif"
        images[0].save(target, save_all=True, append_images=images[1:], duration=delay,
                       loop=0, disposal=2, optimize=False)
        print(f"{target.name}: {len(images)} frames, {delay} ms/frame, {target.stat().st_size} B")


if __name__ == "__main__":
    main()
