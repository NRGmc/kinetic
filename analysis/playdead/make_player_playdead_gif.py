#!/usr/bin/env python3
"""离线渲染玩家装死/起身：三地形同步对比，叠加服务端受击盒与模型轮廓。

输入是 PlayDeadOfflineVisualFixture 用生产同一套 ServerRagdollWorld / 起身插值
步进导出的 poses.json。Java 的实体局部坐标与 Python 渲染空间同为 X 镜像轴，
按 1 格=16 模型单位换算即可；这是离线软件栅格化，不是 Minecraft 客户端录屏。
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import re
import sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "analysis"))
sys.path.insert(0, str(ROOT / "analysis" / "hitbox"))
import anim_render as ar  # noqa: E402
import tacz_textured_hitbox_render as tx  # noqa: E402

BODY_NAMES = [
    "UpBody", "UpperBody", "Head",
    "RightArm", "RightForeArm", "RightHand",
    "LeftArm", "LeftForeArm", "LeftHand",
    "RightLeg", "RightLowerLeg", "RightFoot",
    "LeftLeg", "LeftLowerLeg", "LeftFoot",
]
# 与 PlayerRagdollRig.BODIES 的 hx/hy/hz 一致（模型单位）。
BODY_HALF = [
    (4, 3, 2), (4, 3, 2), (4, 4, 4),
    (2, 3, 2), (2, 3, 2), (0.5, 0.5, 1),
    (2, 3, 2), (2, 3, 2), (0.5, 0.5, 1),
    (2, 3, 2), (2, 3, 2), (1, 1, 1),
    (2, 3, 2), (2, 3, 2), (1, 1, 1),
]
BODY_GROUP = ["torso", "torso", "head"] + ["arm"] * 6 + ["leg"] * 6
HITBOX_COLOR = {
    "head": (255, 148, 24),
    "torso": (0, 219, 236),
    "arm": (94, 196, 122),
    "leg": (190, 120, 255),
}
BODY_CENTER = (0.0, 15.0, 0.0)
CJK_FONT = "/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf"
LATIN_FONT = "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
BACKGROUND = (22, 24, 29)
TEXT = (232, 236, 242)
MUTED = (158, 166, 176)
STAGE_COLOR = {
    "standing": (94, 196, 122),
    "ragdoll": (255, 148, 24),
    "lying": (255, 148, 24),
    "recovery": (0, 219, 236),
    "recovered": (94, 196, 122),
}
CAPTION = {
    "standing": "站立 · 按 Alt+G 装死",
    "ragdoll": "装死 · 服务端 Jolt 15 刚体 20 Hz · t={t:.1f}s",
    "lying": "装死静止 · 再按 Alt+G（或撤权）起身",
    "recovery": "起身 · 服务端 12 tick 分肢错峰恢复",
    "recovered": "恢复站立",
}
HEADER = ("KINETIC 玩家布娃娃 · 装死/起身 · 真实皮肤离线渲染（非客户端录屏）"
          " · 叠加服务端受击盒与轮廓")
LEGEND = [("头", (255, 148, 24)), ("躯干", (0, 219, 236)),
          ("手臂", (94, 196, 122)), ("腿", (190, 120, 255)), ("轮廓", (255, 255, 255))]

# 渲染参数（固定，避免相机随角色跳动）
VIEW_YAW = 122.0
VIEW_PITCH = 26.0
VIEW_ZOOM = 1.5
BG_CHROMA = (255, 0, 255)
TERRAIN_COLOR = {
    "floor": (78, 84, 94),
    "wall": (104, 110, 122),
    "pit": (60, 64, 74),
}
GRID_COLOR = (100, 108, 122)
PIT_GRID_COLOR = (84, 92, 106)

# fork 后的 worker 共享这些只读全局量
_SCENE = None
_BOUNDS = None
_SIZE = 0
_TERRAINS = []
_TILE_DIR = None
_EYE = (0.0, 0.0, 0.0)


def font(size: int, cjk: bool = False):
    path = CJK_FONT if cjk else LATIN_FONT
    try:
        return ImageFont.truetype(path, size)
    except OSError:
        return ImageFont.load_default()


def draw_mixed(draw: ImageDraw.ImageDraw, position, text: str, fill, size: int) -> None:
    """混排中文（Droid）与拉丁（DejaVu），因为 Droid fallback 缺拉丁字形。"""
    x, y = position
    for part in re.findall(r"[ -~]+|[^\x00-\x7f]+", text):
        cjk = ord(part[0]) > 0x7F
        face = font(size, cjk)
        draw.text((x, y), part, fill=fill, font=face)
        x += draw.textlength(part, font=face)


def pose_for(scene, frame):
    return {name: {"rotation": [float(v) for v in frame["pose"][i]]}
            for i, name in enumerate(BODY_NAMES)}


def to_render_block(p):
    """服务端实体局部坐标与 Python 原生模型空间同一套轴（X 已镜像），单位格。"""
    return (p[0], p[1], p[2])


def offset_for(scene, pose, frame):
    world_of = ar.world_resolver(scene.bones, pose)
    up = next(b for b in scene.bones if b.name == "UpBody")
    centre = ar.mat_apply(world_of(up), BODY_CENTER)
    tx_, ty_, tz_ = to_render_block(frame["positions"][0:3])
    target = tx_ * 16.0, ty_ * 16.0, tz_ * 16.0
    return target[0] - centre[0], target[1] - centre[1], target[2] - centre[2]


def quat_matrix(q):
    x, y, z, w = q
    n = math.sqrt(x * x + y * y + z * z + w * w) or 1.0
    x, y, z, w = x / n, y / n, z / n, w / n
    return (
        1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
        2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
        2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
    )


def rotate(r, v):
    x, y, z = v
    return (r[0] * x + r[1] * y + r[2] * z,
            r[3] * x + r[4] * y + r[5] * z,
            r[6] * x + r[7] * y + r[8] * z)


def hitbox_edges(frame, shift=(0.0, 0.0, 0.0), eye=(0.0, 0.0, 0.0)):
    """15 个服务端刚体 OBB 的线框；只画朝向相机一侧的棱，避免 180 条线糊成一团。"""
    edges = []
    pos = frame["positions"]
    rot = frame["rotations"]
    for i in range(len(BODY_NAMES)):
        cx, cy, cz = to_render_block(pos[i * 3:i * 3 + 3])
        center = (cx * 16.0 + shift[0], cy * 16.0 + shift[1], cz * 16.0 + shift[2])
        q = (rot[i * 4], rot[i * 4 + 1], rot[i * 4 + 2], rot[i * 4 + 3])
        m = quat_matrix(q)
        hx, hy, hz = BODY_HALF[i]
        # 8 个角 + 它们的符号 (sx,sy,sz)
        corner_sign = []
        corners = []
        for sx in (-1, 1):
            for sy in (-1, 1):
                for sz in (-1, 1):
                    v = rotate(m, (sx * hx, sy * hy, sz * hz))
                    corners.append((center[0] + v[0], center[1] + v[1], center[2] + v[2]))
                    corner_sign.append((sx, sy, sz))

        def face_visible(axis, sign, c):
            # 该面法线（世界）= R * (axis 方向 * sign)；只看是否朝向相机。
            n = rotate(m, tuple(sign * (1.0 if k == axis else 0.0) for k in range(3)))
            fx, fy, fz = c
            return n[0] * (eye[0] - fx) + n[1] * (eye[1] - fy) + n[2] * (eye[2] - fz) > 0.0

        for a in range(8):
            for b in range(a + 1, 8):
                diff = a ^ b
                if diff not in (1, 2, 4):
                    continue
                # diff bit 0/1/2 对应 sz/sy/sx 变化；棱的相邻面是另外两个轴。
                if diff == 1:
                    axes = (0, 1)
                elif diff == 2:
                    axes = (0, 2)
                else:
                    axes = (1, 2)
                sa = corner_sign[a]
                face1 = face_visible(axes[0], sa[axes[0]], corners[a])
                face2 = face_visible(axes[1], sa[axes[1]], corners[a])
                if face1 or face2:
                    edges.append((corners[a], corners[b],
                                  HITBOX_COLOR[BODY_GROUP[i]], 1))
    return edges

def terrain_box_specs(terrain, shift=(0.0, 0.0, 0.0)):
    boxes = []
    for box in terrain["boxes"]:
        bcx, bcy, bcz = to_render_block(box["center"])
        bhx, bhy, bhz = box["half"]
        color = TERRAIN_COLOR.get(box["kind"], TERRAIN_COLOR["floor"])
        # 大盒子的三角面可能有顶点落到相机后面被整片裁掉（渲染器不做近平面裁剪），
        # 所以渲染时按 1 格拆成小盒；物理仍是同一个大静态盒。
        x0, x1 = bcx - bhx, bcx + bhx
        y0, y1 = bcy - bhy, bcy + bhy
        z0, z1 = bcz - bhz, bcz + bhz
        nx = max(1, math.ceil((x1 - x0) / 1.0 - 1e-6))
        ny = max(1, math.ceil((y1 - y0) / 1.0 - 1e-6))
        nz = max(1, math.ceil((z1 - z0) / 1.0 - 1e-6))
        dx, dy, dz = (x1 - x0) / nx, (y1 - y0) / ny, (z1 - z0) / nz
        for ix in range(nx):
            for iy in range(ny):
                for iz in range(nz):
                    cx = x0 + (ix + 0.5) * dx
                    cy = y0 + (iy + 0.5) * dy
                    cz = z0 + (iz + 0.5) * dz
                    matrix = ar.mat_translate(cx * 16.0 + shift[0],
                                              cy * 16.0 + shift[1],
                                              cz * 16.0 + shift[2])
                    boxes.append((matrix, [-dx * 8.0, -dy * 8.0, -dz * 8.0,
                                           dx * 16.0, dy * 16.0, dz * 16.0], color))
    return boxes


def terrain_grid_edges(terrain, shift=(0.0, 0.0, 0.0)):
    """地表网格：只画在实心地面/坑底顶面，不跨过坑口。"""
    edges = []
    for box in terrain["boxes"]:
        if box["kind"] not in ("floor", "pit"):
            continue
        cx, cy, cz = to_render_block(box["center"])
        hx, hy, hz = box["half"]
        top = (cy + hy) * 16.0 + 0.05 + shift[1]
        x0, x1 = (cx - hx) * 16.0 + shift[0], (cx + hx) * 16.0 + shift[0]
        z0, z1 = (cz - hz) * 16.0 + shift[2], (cz + hz) * 16.0 + shift[2]
        color = PIT_GRID_COLOR if box["kind"] == "pit" else GRID_COLOR
        step = 16.0
        x = math.ceil(x0 / step) * step
        while x <= x1 + 1e-6:
            edges.append(((x, top, z0), (x, top, z1), color, 0))
            x += step
        z = math.ceil(z0 / step) * step
        while z <= z1 + 1e-6:
            edges.append(((x0, top, z), (x1, top, z), color, 0))
            z += step
    return edges


def tile_cache_path(terrain_index, frame):
    if _TILE_DIR is None:
        return None
    digest = hashlib.sha1(repr((
        terrain_index, tuple(frame["positions"]), tuple(frame["rotations"]),
    )).encode()).hexdigest()[:12]
    return _TILE_DIR / f"t_{terrain_index}_{digest}.rgb"


def worker(task):
    terrain_index, frame_index, frame = task
    scene = _SCENE
    terrain = _TERRAINS[terrain_index]
    cache_path = tile_cache_path(terrain_index, frame)
    if cache_path is not None and cache_path.exists():
        return terrain_index, frame_index, cache_path.read_bytes()
    pose = pose_for(scene, frame)
    offset = offset_for(scene, pose, frame)
    # render_pose 会给模型和附加几何统一加 world_offset；地形/受击盒已经在目标世界
    # 坐标里，先减去 offset，渲染时就回到固定位置（不跟着模型偏移）。
    shift = (-offset[0], -offset[1], -offset[2])
    base, w, h = ar.render_pose(
        scene.bones, pose, size=_SIZE, yaw=VIEW_YAW, pitch=VIEW_PITCH,
        zoom=VIEW_ZOOM, bg=BACKGROUND, show_ground=False,
        texture=scene.texture, bounds=_BOUNDS,
        extra_boxes=terrain_box_specs(terrain, shift),
        extra_edges=terrain_grid_edges(terrain, shift) + hitbox_edges(frame, shift, _EYE),
        world_offset=offset)
    model_only, _, _ = ar.render_pose(
        scene.bones, pose, size=_SIZE, yaw=VIEW_YAW, pitch=VIEW_PITCH,
        zoom=VIEW_ZOOM, bg=BG_CHROMA, show_ground=False,
        texture=scene.texture, bounds=_BOUNDS, world_offset=offset)
    model_img = Image.frombytes("RGB", (w, h), model_only)
    image = Image.frombytes("RGB", (w, h), base)
    model_mask = ImageChops.difference(
        model_img, Image.new("RGB", model_img.size, BG_CHROMA)
    ).convert("L").point(lambda v: 255 if v > 24 else 0)
    visible = model_mask
    if terrain["id"] == "pit":
        # 只画地形与受击盒（不画模型）：与完整帧的差异就是「真正可见的模型像素」，
        # 避免被坑沿遮住的模型部位在轮廓层里透出来。平地/靠墙没有地形遮挡，省掉这趟渲染。
        without_model, _, _ = ar.render_pose(
            [], {}, size=_SIZE, yaw=VIEW_YAW, pitch=VIEW_PITCH,
            zoom=VIEW_ZOOM, bg=BACKGROUND, show_ground=False,
            bounds=_BOUNDS,
            extra_boxes=terrain_box_specs(terrain, shift),
            extra_edges=terrain_grid_edges(terrain, shift) + hitbox_edges(frame, shift, _EYE),
            world_offset=offset)
        environment = Image.frombytes("RGB", (w, h), without_model)
        visible = ImageChops.multiply(
            model_mask,
            ImageChops.difference(image, environment).convert("L").point(
                lambda v: 255 if v > 8 else 0))
    outline = ImageChops.subtract(visible.filter(ImageFilter.MaxFilter(5)), visible)
    image.paste((255, 255, 255), mask=outline)
    data = image.tobytes()
    if cache_path is not None:
        cache_path.parent.mkdir(parents=True, exist_ok=True)
        tmp = cache_path.with_suffix(".tmp")
        tmp.write_bytes(data)
        tmp.replace(cache_path)
    return terrain_index, frame_index, data


def camera_eye(bounds):
    """与 render_pose 相同的相机位置，用于受击盒棱的朝向剔除。"""
    center, extent = bounds
    dist = extent * 1.9 / VIEW_ZOOM
    ry, rp = math.radians(VIEW_YAW), math.radians(VIEW_PITCH)
    return (center[0] + dist * math.sin(ry) * math.cos(rp),
            center[1] + dist * math.sin(rp),
            center[2] + dist * math.cos(ry) * math.cos(rp))


def build_bounds(scene, terrains):
    bounds_list = []
    for terrain in terrains:
        for frame in terrain["frames"]:
            pose = pose_for(scene, frame)
            offset = offset_for(scene, pose, frame)
            center, extent = ar.pose_bounds(scene.bones, pose)
            bounds_list.append(((center[0] + offset[0], center[1] + offset[1],
                                 center[2] + offset[2]), extent))
    center, extent = ar.union_bounds(bounds_list)
    # 留出地形（墙顶/坑底）的余量，仍保持固定取景。
    return (center[0], center[1] - 1.0, center[2]), max(extent, 56.0)


def column_label(index: int, terrain: dict) -> str:
    return f"{terrain['label']} · {terrain['id'].upper()}"


def compose_frame(tiles, frame, terrains, stage_caption, size):
    width = size * len(terrains)
    header_h = 30
    title_h = 24
    footer_h = 32
    height = header_h + title_h + size + footer_h
    image = Image.new("RGB", (width, height), BACKGROUND)
    draw = ImageDraw.Draw(image)
    draw_mixed(draw, (10, 6), HEADER, MUTED, 13)
    # 图例
    x = width - 10
    for label, color in reversed(LEGEND):
        tw = draw.textlength(label, font=font(13, True))
        draw.rectangle([x - tw - 16, 8, x - tw - 8, 20], fill=color)
        draw_mixed(draw, (x - tw, 7), label, MUTED, 13)
        x -= tw + 26
    for i, tile in enumerate(tiles):
        ox = i * size
        draw_mixed(draw, (ox + 10, header_h + 4), column_label(i, terrains[i]), TEXT, 15)
        image.paste(Image.frombytes("RGB", (size, size), tile),
                    (ox, header_h + title_h))
        draw.line([(ox, header_h), (ox, height)], fill=(44, 48, 56))
    if stage_caption:
        color = STAGE_COLOR.get(frame["stage"], MUTED)
        draw.rectangle([0, height - footer_h, 4, height], fill=color)
        draw_mixed(draw, (12, height - footer_h + 8), stage_caption, TEXT, 14)
    return image


def stage_caption_for(frame):
    template = CAPTION.get(frame["stage"], frame["stage"])
    return template.format(t=frame["tick"] / 20.0)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--poses", type=Path,
                        default=ROOT / "build/figures/playdead/poses.json")
    parser.add_argument("--skin", type=Path, default=tx.DEFAULT_SKIN)
    parser.add_argument("--out-dir", type=Path, default=ROOT / "docs/status/figures")
    parser.add_argument("--frames-dir", type=Path,
                        default=ROOT / "build/figures/playdead/frames")
    parser.add_argument("--tiles-dir", type=Path,
                        default=ROOT / "build/figures/playdead/tiles")
    parser.add_argument("--size", type=int, default=340)
    parser.add_argument("--workers", type=int, default=min(12, os.cpu_count() or 1))
    args = parser.parse_args()

    data = json.loads(args.poses.read_text())
    terrains = data["terrains"]
    for terrain in terrains:
        assert len(terrain["frames"]) == len(terrains[0]["frames"]), \
            "三列地形必须逐帧同步"
    scene = tx.Scene(args.skin)

    global _SCENE, _BOUNDS, _SIZE, _TERRAINS, _EYE, _TILE_DIR
    _TILE_DIR = args.tiles_dir
    _TILE_DIR.mkdir(parents=True, exist_ok=True)
    _SCENE = scene
    _BOUNDS = build_bounds(scene, terrains)
    _SIZE = args.size
    _TERRAINS = terrains
    _EYE = camera_eye(_BOUNDS)
    print(f"bounds={_BOUNDS}, tile={args.size}, terrains={[t['id'] for t in terrains]}")

    frames_count = len(terrains[0]["frames"])
    tasks = []
    keys = []
    tile_key = {}
    seen = set()
    for terrain_index, terrain in enumerate(terrains):
        for frame_index, frame in enumerate(terrain["frames"]):
            key = (terrain_index, tuple(frame["positions"]), tuple(frame["rotations"]))
            tile_key[(terrain_index, frame_index)] = key
            if key not in seen:
                seen.add(key)
                tasks.append((terrain_index, frame_index, frame))
                keys.append(key)
    print(f"unique tiles={len(tasks)}/{sum(len(t['frames']) for t in terrains)}", flush=True)
    tiles = {}
    workers = max(1, args.workers)
    with ProcessPoolExecutor(max_workers=workers) as pool:
        done = 0
        for task_key, result in zip(keys, pool.map(worker, tasks, chunksize=1)):
            tiles[task_key] = result[2]
            done += 1
            if done % 60 == 0 or done == len(tasks):
                print(f"  rendered {done}/{len(tasks)}", flush=True)

    args.frames_dir.mkdir(parents=True, exist_ok=True)
    for old in args.frames_dir.glob("frame_*.png"):
        old.unlink()
    images = []
    for frame_index in range(frames_count):
        frame = terrains[0]["frames"][frame_index]
        tiles_for_frame = [tiles[tile_key[(i, frame_index)]] for i in range(len(terrains))]
        image = compose_frame(tiles_for_frame, frame, terrains,
                              stage_caption_for(frame), args.size)
        if frame_index in (0, 60, 120, 200, frames_count - 1):
            image.save(args.frames_dir / f"frame_{frame_index:04d}.png")
        images.append(image)
    print(f"composed {len(images)} frames", flush=True)

    args.out_dir.mkdir(parents=True, exist_ok=True)
    # 共享调色板：从几张代表帧拼一张调色板源图。
    sample_idx = sorted({0, frames_count // 4, frames_count // 2,
                         3 * frames_count // 4, frames_count - 1})
    palette_src = Image.new("RGB", (images[0].width,
                                    images[0].height * len(sample_idx)))
    for j, idx in enumerate(sample_idx):
        palette_src.paste(images[idx], (0, j * images[0].height))
    palette = palette_src.quantize(colors=256, method=Image.Quantize.MEDIANCUT)
    final = [im.quantize(palette=palette, dither=Image.Dither.NONE) for im in images]
    target = args.out_dir / "kinetic-player-playdead.gif"
    final[0].save(target, save_all=True, append_images=final[1:], duration=50, loop=0,
                  disposal=2, optimize=True)
    print(f"{target}: {len(final)} frames, 50 ms/frame, {target.stat().st_size} B, "
          f"{final[0].width}x{final[0].height}")

    # 分镜：3 地形 × 6 时刻，用同一批带受击盒/轮廓的瓦片。
    picks = []
    for stage, occurrence, label in (
            ("standing", 0, "站立"),
            ("ragdoll", 19, "装死 t=1.0s"),
            ("ragdoll", 49, "装死 t=2.5s"),
            ("lying", 0, "装死静止"),
            ("recovery", 5, "起身中"),
            ("recovered", 0, "恢复站立")):
        picks.append((stage, occurrence, label))
    stage_index = {}
    for terrain in terrains:
        for i, frame in enumerate(terrain["frames"]):
            stage_index.setdefault(frame["stage"], []).append(i)
    cell_w, cell_h = args.size, args.size + 26
    header_h, col_h = 30, 26
    sheet = Image.new("RGB", (cell_w * len(picks),
                              header_h + col_h + cell_h * len(terrains)), BACKGROUND)
    draw = ImageDraw.Draw(sheet)
    draw_mixed(draw, (10, 6), HEADER, MUTED, 13)
    for c, (_stage, _occ, label) in enumerate(picks):
        draw_mixed(draw, (c * cell_w + 10, header_h + 4), label, TEXT, 15)
    for r, terrain in enumerate(terrains):
        frames = terrain["frames"]
        for c, (stage, occurrence, _label) in enumerate(picks):
            indexes = stage_index.get(stage, [])
            frame_index = indexes[min(occurrence, len(indexes) - 1)]
            tile = Image.frombytes("RGB", (args.size, args.size),
                                   tiles[tile_key[(r, frame_index)]])
            x, y = c * cell_w, header_h + col_h + r * cell_h + 26
            sheet.paste(tile, (x, y))
            draw_mixed(draw, (x + 10, y - 22),
                       f"{terrain['label']}", TEXT, 14)
    story = args.out_dir / "kinetic-player-playdead-storyboard.png"
    sheet.save(story)
    print(f"{story}: {sheet.width}x{sheet.height}, {story.stat().st_size} B")


if __name__ == "__main__":
    main()
