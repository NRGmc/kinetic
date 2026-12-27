#!/usr/bin/env python3
"""离线渲染装死头部相机：第一人称画面 + 外部视角相机位置示意 + HUD 提示。

输入是 PlayDeadOfflineVisualFixture 导出的 poses.json。相机按客户端 PlayDeadCameraPose
的同一公式从服务端头部刚体（body index 2）求出：
  - 眼位 = 头部中心 + 头部朝向 × (0, -1, -4) 模型单位（模型面朝 -Z）
  - forward = 头部朝向 × (0, 0, -1)，up = 头部朝向 × (0, 1, 0)
主画面用 analysis/anim_render.py 的固定相机分支渲染并开启背面裁剪，模拟客户端相机
进入头部范围时的强制裁剪。左上角插入用发光线段标出相机眼位、视轴（橙）和头部 up（青）
的外部视角。HUD 字幕按客户端 overlay 的文案模拟。这是离线软件栅格化，不是客户端截图。
"""
from __future__ import annotations

import json
import math
import sys
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "analysis"))
sys.path.insert(0, str(ROOT / "analysis" / "hitbox"))
sys.path.insert(0, str(ROOT / "analysis" / "playdead"))
import anim_render as ar  # noqa: E402
import tacz_textured_hitbox_render as tx  # noqa: E402
import make_player_playdead_gif as gif  # noqa: E402

SIZE = 420
INSET = 150
BACKGROUND = gif.BACKGROUND
TEXT = gif.TEXT
MUTED = gif.MUTED
HEADER = ("KINETIC 装死相机 · 离线第一人称渲染（非客户端截图）"
          " · 相机绑定服务端头部刚体 · 模拟 HUD 字幕")
HOTKEY = "Alt + G"
EYE_COLOR = (255, 214, 64)
FORWARD_COLOR = (255, 130, 40)
UP_COLOR = (60, 220, 255)


def quat_rotate(q, v):
    x, y, z, w = q
    n = math.sqrt(x * x + y * y + z * z + w * w) or 1.0
    x, y, z, w = x / n, y / n, z / n, w / n
    tx_ = 2 * (y * v[2] - z * v[1])
    ty_ = 2 * (z * v[0] - x * v[2])
    tz_ = 2 * (x * v[1] - y * v[0])
    return (v[0] + w * tx_ + (y * tz_ - z * ty_),
            v[1] + w * ty_ + (z * tx_ - x * tz_),
            v[2] + w * tz_ + (x * ty_ - y * tx_))


def camera_for(frame):
    q = frame["rotations"][8:12]   # body index 2 = Head
    eye_off = quat_rotate(q, (0.0, -1.0 / 16.0, -4.0 / 16.0))
    head = frame["positions"][6:9]
    eye = ((head[0] + eye_off[0]) * 16.0,
           (head[1] + eye_off[1]) * 16.0,
           (head[2] + eye_off[2]) * 16.0)
    forward = quat_rotate(q, (0.0, 0.0, -1.0))
    up = quat_rotate(q, (0.0, 1.0, 0.0))
    return eye, forward, up


def first_person(terrain, frame, scene):
    pose = gif.pose_for(scene, frame)
    offset = gif.offset_for(scene, pose, frame)
    shift = (-offset[0], -offset[1], -offset[2])
    eye, forward, up = camera_for(frame)
    base, w, h = ar.render_pose(
        scene.bones, pose, size=SIZE, bg=BACKGROUND, show_ground=False,
        texture=scene.texture,
        extra_boxes=gif.terrain_box_specs(terrain, shift),
        extra_edges=gif.terrain_grid_edges(terrain, shift),
        world_offset=offset, camera=(eye, forward, up), cull_backfaces=True)
    return Image.frombytes("RGB", (w, h), base)


def external_view(terrain, frame, scene):
    pose = gif.pose_for(scene, frame)
    offset = gif.offset_for(scene, pose, frame)
    shift = (-offset[0], -offset[1], -offset[2])
    eye, forward, up = camera_for(frame)
    root = frame["positions"][0:3]
    center = (root[0] * 16.0, root[1] * 16.0 + 20.0, root[2] * 16.0)
    bounds = (center, 78.0)
    marker = [(eye, tuple(eye[i] + forward[i] * 26.0 for i in range(3)), FORWARD_COLOR, 2),
              (eye, tuple(eye[i] + up[i] * 14.0 for i in range(3)), UP_COLOR, 2)]
    base, w, h = ar.render_pose(
        scene.bones, pose, size=INSET, yaw=gif.VIEW_YAW, pitch=gif.VIEW_PITCH,
        zoom=1.0, bg=BACKGROUND, show_ground=False,
        texture=scene.texture, bounds=bounds,
        extra_boxes=gif.terrain_box_specs(terrain, shift),
        extra_edges=gif.terrain_grid_edges(terrain, shift) + marker,
        world_offset=offset)
    image = Image.frombytes("RGB", (w, h), base)
    draw = ImageDraw.Draw(image)
    # 把眼位投影回插图画面，画一个醒目的圆点；投影公式与 render_pose 相同的轨道相机。
    c, extent = bounds
    dist = extent * 1.9
    ry, rp = math.radians(gif.VIEW_YAW), math.radians(gif.VIEW_PITCH)
    cam = (c[0] + dist * math.sin(ry) * math.cos(rp),
           c[1] + dist * math.sin(rp),
           c[2] + dist * math.cos(ry) * math.cos(rp))
    fwd = ar.normalize(ar.sub(c, cam))
    right = ar.normalize(ar.cross(fwd, (0, 1, 0)))
    upv = ar.cross(right, fwd)
    focal = (h / 2) / math.tan(math.radians(24))
    d = ar.sub(eye, cam)
    cx, cy, cz = ar.dot(d, right), ar.dot(d, upv), ar.dot(d, fwd)
    if cz > 0.05:
        px = w / 2 + cx * focal / cz
        py = h / 2 - cy * focal / cz
        r = 4
        draw.ellipse([px - r, py - r, px + r, py + r], fill=EYE_COLOR, outline=(20, 20, 20))
    return image


def camera_angles(frame):
    """与客户端 PlayDeadCameraPose 相同的 yaw/pitch 反解（度）。"""
    _eye, forward, up = camera_for(frame)
    yaw = math.degrees(math.atan2(-forward[0], forward[2]))
    pitch = -math.degrees(math.asin(max(-1.0, min(1.0, forward[1]))))
    return yaw, pitch


def draw_hud(tile, text):
    draw = ImageDraw.Draw(tile)
    font = gif.font(15, True)
    tw = draw.textlength(text, font=font)
    x = (SIZE - tw) / 2
    y = SIZE - 66
    draw.rectangle([x - 8, y - 5, x + tw + 8, y + 18], fill=(16, 16, 16))
    gif.draw_mixed(draw, (x, y), text, (255, 255, 255), 15)


def main():
    data = json.loads((ROOT / "build/figures/playdead/poses.json").read_text())
    scene = tx.Scene(tx.DEFAULT_SKIN)
    terrains = data["terrains"]

    # 每套地形取四个时刻，另加一列第一人称“站立对照”，证明相机不是固定抬头。
    # 起身列按客户端 overlay 文案显示“正在起身中”，躺姿列显示当前热键。
    picks = [
        ("standing", 0, "站立对照（玩家视角）"),
        ("lying", 0, "装死 · 躺姿"),
        ("recovery", 2, "起身 · 坐起前段"),
        ("recovery", 13, "起身 · 坐姿"),
        ("recovery", 25, "起身 · 站起"),
    ]

    cell_w, cell_h = SIZE, SIZE + 44
    header_h, col_h = 30, 26
    sheet = Image.new("RGB", (cell_w * len(picks),
                              header_h + col_h + cell_h * len(terrains)), BACKGROUND)
    draw = ImageDraw.Draw(sheet)
    gif.draw_mixed(draw, (10, 6), HEADER, MUTED, 13)
    for c, (_stage, _occ, label) in enumerate(picks):
        gif.draw_mixed(draw, (c * cell_w + 10, header_h + 4), label, TEXT, 15)
    for r, terrain in enumerate(terrains):
        stage_index = {}
        for i, frame in enumerate(terrain["frames"]):
            stage_index.setdefault(frame["stage"], []).append(i)
        for c, (stage, occurrence, _label) in enumerate(picks):
            indexes = stage_index.get(stage, [])
            frame_index = indexes[min(occurrence, len(indexes) - 1)]
            frame = terrain["frames"][frame_index]
            tile = first_person(terrain, frame, scene)
            inset = external_view(terrain, frame, scene)
            tile.paste(inset, (8, 8))
            ImageDraw.Draw(tile).rectangle([7, 7, 8 + INSET, 8 + INSET],
                                           outline=(120, 128, 140))
            if stage == "lying":
                draw_hud(tile, "按 Alt + G 站起")
            elif stage == "recovery":
                draw_hud(tile, "正在起身中")
            x = c * cell_w
            y = header_h + col_h + r * cell_h
            sheet.paste(tile, (x, y))
            # 插图说明与状态行。
            legend = f"{terrain['label']} · {terrain['id'].upper()}"
            gif.draw_mixed(draw, (x + 10, y + SIZE + 4), legend, MUTED, 13)
            yaw, pitch = camera_angles(frame)
            gif.draw_mixed(draw, (x + 10, y + SIZE + 24),
                           f"相机 yaw={yaw:.0f}° pitch={pitch:.0f}°", TEXT, 12)
            gif.draw_mixed(draw, (x + 168, y + 12), "插图：黄=眼位 橙=视轴 青=头部上",
                           MUTED, 11)

    out_dir = ROOT / "docs/status/figures"
    out_dir.mkdir(parents=True, exist_ok=True)
    target = out_dir / "kinetic-player-playdead-camera.png"
    sheet.save(target)
    print(f"{target}: {sheet.width}x{sheet.height}, {target.stat().st_size} B")


if __name__ == "__main__":
    main()
