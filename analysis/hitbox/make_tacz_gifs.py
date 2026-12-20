#!/usr/bin/env python3
"""Assemble the PNG frames written by TaczHitPoseGifFrames into looping GIFs.

Frames are rendered by the same HitPoseFactory used by the server, with a fixed
camera and reference cage so limbs/head hitboxes can be compared frame to frame.
"""
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
FRAMES = ROOT / "build" / "figures" / "gif_frames"
OUT = ROOT / "build" / "figures"

# milliseconds per frame; chosen so each loop matches its source cycle length.
SPECS = {
    "walk": 50,            # 20 frames, 1.0 s
    "run": 40,             # 16 frames, 0.64 s (~0.6667 s source)
    "stand-turn": 50,      # 40 frames, 2.0 s
    "prone-bend": 50,      # 40 frames, 2.0 s
    "prone-crawl": 50,     # 20 frames, 1.0 s
    "four-directions": 50, # 40 frames, 2.0 s
}


def main() -> None:
    for name, delay in SPECS.items():
        files = sorted((FRAMES / name).glob("frame_*.png"))
        if not files:
            raise SystemExit(f"missing frames for {name}: {FRAMES / name}")
        images = [Image.open(path).convert("RGB") for path in files]
        target = OUT / f"tacz-hit-{name}.gif"
        images[0].save(
            target,
            save_all=True,
            append_images=images[1:],
            duration=delay,
            loop=0,
            disposal=2,
            optimize=False,
        )
        print(f"{target.name}: {len(images)} frames, {delay} ms/frame, {target.stat().st_size} B")


if __name__ == "__main__":
    main()
