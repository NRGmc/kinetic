#!/usr/bin/env python3
"""Render KINETIC's player hitboxes on a real player skin.

This is an offline diagnostic renderer.  It samples the same built-in main/tac
animations used by the server (the Python sampler is kept in step with
``HitPoseFactory``), applies the real 64x64 skin as a cutout texture, and draws
the *visible* per-cube hitbox outlines on top of the textured mesh.

The output is deliberately a diagnostic image, not a game screenshot:
  * textured grey/coloured mesh = the model wearing the supplied skin
  * orange thick lines = HEAD hit boxes
  * cyan thin lines = BODY hit boxes

No Minecraft client is started.
"""
from __future__ import annotations

import argparse
import copy
import math
import re
import sys
from pathlib import Path
from typing import Dict, Iterable, List, Sequence, Tuple

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "analysis"))
import anim_render as ar  # noqa: E402

MODEL_DIR = ROOT / "src/main/resources/assets/kinetic/builtin/misc/2_steve"
MAIN_ANIM = MODEL_DIR / "animations/main.animation.json"
TAC_ANIM = MODEL_DIR / "animations/tac.animation.json"
MODEL_JSON = MODEL_DIR / "models/main.json"
DEFAULT_SKIN = ROOT / "build/figures/skins/yin-yue-jun-2.0.png"
ORANGE = (255, 148, 24)
CYAN = (0, 219, 236)
BACKGROUND = (22, 24, 29)
TEXT = (228, 232, 238)
MUTED = (158, 166, 176)


# ---------------------------------------------------------------- animation pose

def anim_time(anim: dict, phase: float) -> float:
    length = anim.get("animation_length")
    if not isinstance(length, (int, float)) or not (length > 0.0):
        return 0.0
    value = phase % float(length)
    return value + float(length) if value < 0.0 else value


def _elytra_asset(main_anim: dict, yaw_spring: float, pitch_spring: float) -> dict:
    """把 elytra_fly 的两个二阶弹簧调用替换为服务端重建值。

    Python 动画采样器不实现完整的 second_order；这里只替换资产中精确的两个
    ``kinetic.second_order('鞘翅yaw'/'鞘翅pitch', ...)`` 调用，其余表达式与关键帧
    仍由原始内置动画数据求值。``kinetic.elytra_rot_z`` 由 ``_VARS`` 提供。
    """
    def replace(value):
        if isinstance(value, str):
            return (value
                    .replace("kinetic.second_order('鞘翅yaw', -kinetic.head_yaw, 1, 0.8, 0)",
                             f"({float(yaw_spring):.9f})")
                    .replace("kinetic.second_order('鞘翅pitch', -kinetic.head_pitch, 1, 0.8, 0)",
                             f"({float(pitch_spring):.9f})"))
        if isinstance(value, list):
            return [replace(v) for v in value]
        if isinstance(value, dict):
            return {k: replace(v) for k, v in value.items()}
        return value
    return replace(copy.deepcopy(main_anim))


def sample_pose(main_anims: dict, tac_anims: dict, *, base: str, gun: str | None,
                phase: float, head_yaw: float, pitch: float, moving: bool,
                prone: bool, body_yaw: float, time_driven: bool | None = None,
                elytra: dict | None = None) -> Dict[str, Dict[str, list]]:
    """Merge the main pose and the gun overlay exactly like HitPoseFactory.

    The gun overlay is applied after the main animation; per-channel values it
    writes replace the main value, channels it omits keep the main value.
    """
    saved = dict(ar._VARS)
    ar._VARS["kinetic.head_yaw"] = float(head_yaw)
    ar._VARS["kinetic.head_pitch"] = float(pitch)
    if elytra is not None:
        ar._VARS["kinetic.elytra_rot_z"] = float(elytra["rot_z"])
    try:
        main = main_anims[base]
        if elytra is not None:
            main = _elytra_asset(main, elytra["yaw_spring"], elytra["pitch_spring"])
        driven = moving and not prone if time_driven is None else time_driven
        base_time = anim_time(main, phase) if driven else 0.0
        pose = ar.sample_animation(main, base_time)
        if gun:
            gun_anim = tac_anims[gun]
            gun_time = anim_time(gun_anim, phase) if moving else 0.0
            overlay = ar.sample_animation(gun_anim, gun_time)
            for bone, channels in overlay.items():
                pose.setdefault(bone, {}).update(channels)
        return pose
    finally:
        ar._VARS.clear()
        ar._VARS.update(saved)


# ---------------------------------------------------------------- hit boxes

def norm_name(name: str) -> str:
    return re.sub(r"[^a-z0-9]", "", (name or "").lower())


def parent_map(bones) -> Dict[str, str]:
    return {bone.name: bone.parent for bone in bones if bone.parent}


def part_of(name: str, parents: Dict[str, str]) -> str:
    current = name
    for _ in range(16):
        if norm_name(current) == "head":
            return "HEAD"
        current = parents.get(current)
        if not current:
            break
    return "BODY"


def is_outer_layer(bone_name: str, bone_cubes: Sequence[dict], cube: dict) -> bool:
    name = norm_name(bone_name)
    if name.endswith("hand") or name.endswith("foot"):
        return False
    if name in ("hat", "jacket") or name.endswith("sleeve") or name.endswith("pants"):
        return True
    inflate = cube.get("inflate") or 0.0
    if inflate <= 0.0:
        return False
    for other in bone_cubes:
        if other is cube:
            continue
        other_inflate = other.get("inflate") or 0.0
        if other_inflate == 0.0 and cube.get("origin") == other.get("origin") \
                and cube.get("size") == other.get("size"):
            return True
    return False


def cube_range(cube: dict) -> List[float] | None:
    origin, size = cube.get("origin"), cube.get("size")
    if not origin or not size or min(size) <= 0:
        return None
    inflate = float(cube.get("inflate") or 0.0)
    ax = -(float(origin[0]) + float(size[0])) - inflate
    bx = -float(origin[0]) + inflate
    ay = float(origin[1]) - inflate
    by = float(origin[1]) + float(size[1]) + inflate
    az = float(origin[2]) - inflate
    bz = float(origin[2]) + float(size[2]) + inflate
    xs = [min(ax, bx), max(ax, bx)]
    ys = [min(ay, by), max(ay, by)]
    zs = [min(az, bz), max(az, bz)]
    if bx - ax <= 1e-9 or by - ay <= 1e-9 or bz - az <= 1e-9:
        return None
    rot = cube.get("rotation") or (0, 0, 0)
    if not any(abs(float(c)) > 1e-12 for c in rot):
        return [xs[0], ys[0], zs[0], xs[1], ys[1], zs[1]]
    # 与 PerBoneBoxes.range 完全一致：pivot 在模型坐标中做 X 镜像，
    # 立方体自身旋转的 X/Y 角度取反、Z 不变，最终取骨骼空间的 AABB。
    raw_pivot = cube.get("pivot") or (0, 0, 0)
    px, py, pz = -float(raw_pivot[0]), float(raw_pivot[1]), float(raw_pivot[2])
    rotation = ar.rotation_matrix([float(rot[0]), float(rot[1]), float(rot[2])])
    m = ar.mat_mul(ar.mat_translate(px, py, pz),
                   ar.mat_mul(rotation, ar.mat_translate(-px, -py, -pz)))
    out = [float("inf")] * 3 + [float("-inf")] * 3
    for i in range(8):
        p = (xs[(i & 1) == 0 and 0 or 1], ys[(i & 2) == 0 and 0 or 1],
             zs[(i & 4) == 0 and 0 or 1])
        q = ar.mat_apply(m, p)
        for a in range(3):
            out[a] = min(out[a], q[a])
            out[a + 3] = max(out[a + 3], q[a])
    return out


def matrix_inverse(m: Sequence[float]) -> List[float]:
    a = [[m[r * 4 + c] for c in range(3)] for r in range(3)]
    det = (a[0][0] * (a[1][1] * a[2][2] - a[1][2] * a[2][1])
           - a[0][1] * (a[1][0] * a[2][2] - a[1][2] * a[2][0])
           + a[0][2] * (a[1][0] * a[2][1] - a[1][1] * a[2][0]))
    if abs(det) < 1e-12:
        raise ValueError("singular bone matrix")
    inv = [[0.0] * 3 for _ in range(3)]
    inv[0][0] = (a[1][1] * a[2][2] - a[1][2] * a[2][1]) / det
    inv[0][1] = (a[0][2] * a[2][1] - a[0][1] * a[2][2]) / det
    inv[0][2] = (a[0][1] * a[1][2] - a[0][2] * a[1][1]) / det
    inv[1][0] = (a[1][2] * a[2][0] - a[1][0] * a[2][2]) / det
    inv[1][1] = (a[0][0] * a[2][2] - a[0][2] * a[2][0]) / det
    inv[1][2] = (a[0][2] * a[1][0] - a[0][0] * a[1][2]) / det
    inv[2][0] = (a[1][0] * a[2][1] - a[1][1] * a[2][0]) / det
    inv[2][1] = (a[0][1] * a[2][0] - a[0][0] * a[2][1]) / det
    inv[2][2] = (a[0][0] * a[1][1] - a[0][1] * a[1][0]) / det
    t = [m[3], m[7], m[11]]
    out = [0.0] * 16
    for r in range(3):
        for c in range(3):
            out[r * 4 + c] = inv[r][c]
        out[r * 4 + 3] = -(inv[r][0] * t[0] + inv[r][1] * t[1] + inv[r][2] * t[2])
    out[15] = 1.0
    return out


def build_boxes(bones, pose, include_outer: bool) -> List[dict]:
    world_of = ar.world_resolver(bones, pose)
    parents = parent_map(bones)
    boxes: List[dict] = []
    for bone in bones:
        cubes = bone.cubes or []
        world = world_of(bone)
        inv = matrix_inverse(world)
        for cube in cubes:
            if not include_outer and is_outer_layer(bone.name, cubes, cube):
                continue
            rng = cube_range(cube)
            if rng is None:
                continue
            center = ((rng[0] + rng[3]) / 2, (rng[1] + rng[4]) / 2, (rng[2] + rng[5]) / 2)
            half = ((rng[3] - rng[0]) / 2, (rng[4] - rng[1]) / 2, (rng[5] - rng[2]) / 2)
            local = [
                (rng[(i & 1) and 3 or 0], rng[(i & 2) and 4 or 1], rng[(i & 4) and 5 or 2])
                for i in range(8)
            ]
            corners = [ar.mat_apply(world, p) for p in local]
            boxes.append({
                "part": part_of(bone.name, parents),
                "center": center,
                "half": half,
                "local": local,
                "world": corners,
                "inv": inv,
                "volume": 8.0 * half[0] * half[1] * half[2],
                "bone": bone.name,
            })
    return boxes


def point_inside(box: dict, point: Sequence[float], eps: float = 1e-6) -> bool:
    q = ar.mat_apply(box["inv"], point)
    c = box["center"]
    h = box["half"]
    return (abs(q[0] - c[0]) <= h[0] + eps
            and abs(q[1] - c[1]) <= h[1] + eps
            and abs(q[2] - c[2]) <= h[2] + eps)


def visible_boxes(boxes: List[dict]) -> List[int]:
    """DiagFilter.visible: only boxes not contained by a larger same-part box."""
    shown = []
    for i, own in enumerate(boxes):
        covered = False
        for j, other in enumerate(boxes):
            if i == j or other["part"] != own["part"]:
                continue
            if other["volume"] <= own["volume"] * (1.0 + 1e-9):
                continue
            if all(point_inside(other, p) for p in own["world"]):
                covered = True
                break
        if not covered:
            shown.append(i)
    return shown


# ---------------------------------------------------------------- edges / drawing

FACES = (
    (0, 1, 3, 2), (4, 5, 7, 6), (0, 1, 5, 4),
    (2, 3, 7, 6), (0, 2, 6, 4), (1, 3, 7, 5),
)


def _sub(a, b):
    return (a[0] - b[0], a[1] - b[1], a[2] - b[2])


def _cross(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def _dot(a, b):
    return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]


def _normalize(v):
    length = math.sqrt(_dot(v, v)) or 1.0
    return (v[0] / length, v[1] / length, v[2] / length)


def front_edge_segments(boxes: List[dict], indices: Iterable[int], world_rotate: float,
                        yaw: float, pitch: float) -> List[Tuple[Tuple[float, ...], Tuple[float, ...], tuple]]:
    """Front-facing edges of the visible OBBs (same idea as FaceSelect.frontEdges)."""
    viewer = (math.sin(math.radians(yaw)) * math.cos(math.radians(pitch)),
              math.sin(math.radians(pitch)),
              math.cos(math.radians(yaw)) * math.cos(math.radians(pitch)))
    result = []
    for i in indices:
        box = boxes[i]
        # box["world"] is already transformed by the animated bone matrix.  Do not
        # use box["local"] here: that was the bug that made every hit box stand upright.
        rotated = [ar.rotate_y_point(p, world_rotate) for p in box["world"]]
        centre = tuple(sum(p[k] for p in rotated) / 8.0 for k in range(3))
        seen = set()
        for face in FACES:
            a, b, c = rotated[face[0]], rotated[face[1]], rotated[face[2]]
            normal = _cross(_sub(b, a), _sub(c, a))
            outward = _sub(a, centre)
            if _dot(normal, outward) < 0:
                normal = (-normal[0], -normal[1], -normal[2])
            if _dot(normal, viewer) <= 0:
                continue
            for n in range(4):
                p0 = box["world"][face[n]]
                p1 = box["world"][face[(n + 1) % 4]]
                key = tuple(sorted((tuple(round(v, 5) for v in p0),
                                    tuple(round(v, 5) for v in p1))))
                if key in seen:
                    continue
                seen.add(key)
                result.append((p0, p1, ORANGE if box["part"] == "HEAD" else CYAN))
    return result


def scene_bounds(bones, pose, world_rotate: float):
    world_of = ar.world_resolver(bones, pose)
    pts = []
    for bone in bones:
        m = world_of(bone)
        for cube in bone.cubes:
            for _face, corners, _uv, _size in ar.cube_faces(cube):
                for p in corners:
                    pts.append(ar.rotate_y_point(ar.mat_apply(m, p), world_rotate))
    lo = [min(p[k] for p in pts) for k in range(3)]
    hi = [max(p[k] for p in pts) for k in range(3)]
    return tuple((lo[k] + hi[k]) / 2 for k in range(3)), max(hi[k] - lo[k] for k in range(3))


def union_bounds(bounds_list):
    lo = [float("inf")] * 3
    hi = [float("-inf")] * 3
    for center, extent in bounds_list:
        for k in range(3):
            lo[k] = min(lo[k], center[k] - extent / 2)
            hi[k] = max(hi[k], center[k] + extent / 2)
    return tuple((lo[k] + hi[k]) / 2 for k in range(3)), max(hi[k] - lo[k] for k in range(3))


# ---------------------------------------------------------------- actions

def _second_order_step(value: float, state: dict, dt: float) -> float:
    """与 Java PlayerElytraPoseTracker.SecondOrderFilter / 客户端 SecondOrder 一致。"""
    f = 1.0
    c = 0.8
    r = 0.0
    k1 = c / math.pi / f
    k2 = 1.0 / (2.0 * math.pi * f) / (2.0 * math.pi * f)
    k3 = r * c / 2.0 / math.pi / f
    input_function_dot = (value - state["input_function"]) / dt
    state["input_function"] = value
    max_dt = math.sqrt(4.0 * k2 + k1 * k1) - k1
    cycles = max(1, math.ceil(dt / max_dt))
    step = dt / cycles
    sim = state["sim"]
    sim_dot = state["sim_dot"]
    for _ in range(cycles):
        sim += step * sim_dot
        sim_dot += step * (k3 * input_function_dot + value - sim - k1 * sim_dot) / k2
    state["sim"] = sim
    state["sim_dot"] = sim_dot
    return sim


def _second_order_reset(value: float) -> dict:
    return {"input_function": value, "sim": value, "sim_dot": 0.0}


def _elytra_wing_target(vy: float) -> float:
    """客户端 ElytraModel 的 f1（角度）；vy 为服务端速度的垂直分量。"""
    horizontal = 0.35
    if vy < 0.0:
        norm_y = vy / math.sqrt(horizontal * horizontal + vy * vy)
        f4 = 1.0 - ((-norm_y) ** 1.5)
    else:
        f4 = 1.0
    radians = f4 * (-math.pi / 2.0) + (1.0 - f4) * math.radians(-15.0)
    return math.degrees(radians)


def _elytra_inputs(t: float) -> Tuple[float, float, float]:
    period = 2.0
    wave = 2.0 * math.pi * t / period
    down = 0.5 - 0.5 * math.cos(wave)
    vy = -2.0 * down
    head_yaw = 30.0 * math.sin(wave)
    pitch = -10.0 + 15.0 * math.sin(2.0 * wave)
    return vy, head_yaw, pitch


def _elytra_action_frames(count: int = 40) -> List[dict]:
    dt = 0.05
    period = 2.0
    first_order = 1.0 - 0.9 ** 3.0
    pre_ticks = 400  # 10 cycles，让一阶/二阶状态进入周期稳态

    vy0, hy0, p0 = _elytra_inputs(-pre_ticks * dt)
    rot_z = _elytra_wing_target(vy0)
    yaw = _second_order_reset(-hy0)
    pitch_spring = _second_order_reset(-p0)
    frames: List[dict] = []
    for k in range(-pre_ticks + 1, count):
        t = k * dt
        vy, head_yaw, pitch = _elytra_inputs(t)
        target = _elytra_wing_target(vy)
        rot_z += (target - rot_z) * first_order
        yaw_value = _second_order_step(-head_yaw, yaw, dt)
        pitch_value = _second_order_step(-pitch, pitch_spring, dt)
        if k < 0:
            continue
        frames.append(dict(
            name="elytra", base="elytra_fly", gun=None, phase=t,
            head_yaw=head_yaw, pitch=pitch, moving=True, sprint=False, prone=False,
            body_yaw=0.0, time_driven=True,
            elytra={"rot_z": rot_z, "yaw_spring": yaw_value, "pitch_spring": pitch_value},
            label=f"elytra_fly {t:.2f}s · wing {rot_z:.0f}°"))
    assert len(frames) == count
    return frames


def _ladder_action_frames() -> List[dict]:
    sections = (("ladder_up", 20), ("ladder_stillness", 20),
                ("ladder_down", 20), ("ladder_stillness", 20))
    frames: List[dict] = []
    for base, count in sections:
        for i in range(count):
            phase = i / 20.0
            frames.append(dict(
                name="ladder", base=base, gun=None, phase=phase,
                head_yaw=0.0, pitch=0.0, moving=True, sprint=False, prone=False,
                body_yaw=0.0, render_yaw=0.0, time_driven=True,
                label=f"{base} {phase:.2f}s"))
    return frames


def action_frames(action: str) -> List[dict]:
    if action == "walk":
        return [dict(name="walk", base="walk", gun="tac:hold:rifle", phase=i / 20.0,
                     head_yaw=0, pitch=0, moving=True, sprint=False, prone=False, body_yaw=0,
                     label=f"walk · phase {i / 20.0:.2f}s") for i in range(20)]
    if action == "run":
        return [dict(name="run", base="run", gun="tac:run:rifle", phase=i * 0.66667 / 16.0,
                     head_yaw=0, pitch=0, moving=True, sprint=True, prone=False, body_yaw=0,
                     label=f"run · phase {i * 0.66667 / 16.0:.2f}s") for i in range(16)]
    if action == "stand-turn":
        frames = []
        for i in range(40):
            angle = 2.0 * math.pi * i / 40.0
            yaw = 85.0 * math.sin(angle)
            pitch = -15.0 * math.sin(2.0 * angle)
            frames.append(dict(name="stand-turn", base="idle", gun="tac:hold:rifle", phase=0.0,
                               head_yaw=yaw, pitch=pitch, moving=False, sprint=False, prone=False,
                               body_yaw=0, label=f"stand turn · yaw {round(yaw)}° / pitch {round(pitch)}°"))
        return frames
    if action == "prone-bend":
        return [dict(name="prone-bend", base="climbing", gun="tac:climbing:rifle", phase=0.0,
                     head_yaw=85.0 * math.sin(2.0 * math.pi * i / 40.0), pitch=0.0,
                     moving=False, sprint=False, prone=True, body_yaw=0,
                     label=f"prone bend · yaw {round(85.0 * math.sin(2.0 * math.pi * i / 40.0))}°")
                for i in range(40)]
    if action == "prone-crawl":
        return [dict(name="prone-crawl", base="climbing", gun="tac:climb:rifle", phase=i / 20.0,
                     head_yaw=0, pitch=0, moving=True, sprint=True, prone=True, body_yaw=0,
                     label=f"prone crawl · phase {i / 20.0:.2f}s") for i in range(20)]
    if action == "four-directions":
        frames = []
        for i in range(40):
            body_yaw = ((i // 10) % 4) * 90.0
            frames.append(dict(name="four-directions", base="walk", gun="tac:hold:rifle",
                               phase=i / 20.0, head_yaw=0, pitch=0, moving=True, sprint=False,
                               prone=False, body_yaw=body_yaw,
                               label=f"four directions · yaw {int(body_yaw)}° · phase {i / 20.0:.2f}s"))
        return frames
    if action == "elytra":
        return _elytra_action_frames()
    if action == "ladder":
        return _ladder_action_frames()
    raise ValueError(action)


VIEWS = {
    "walk": (32.0, 18.0),
    "run": (32.0, 18.0),
    "stand-turn": (28.0, 16.0),
    "prone-bend": (12.0, 58.0),
    "prone-crawl": (26.0, 34.0),
    "four-directions": (32.0, 18.0),
    "elytra": (65.0, 10.0),
    "ladder": (45.0, 10.0),
}


# ---------------------------------------------------------------- rendering

class Scene:
    def __init__(self, skin: Path):
        self.bones, self.texture_w, self.texture_h = ar.load_model(str(MODEL_JSON))
        self.main_anims = ar.load_animations(str(MAIN_ANIM))
        self.tac_anims = ar.load_animations(str(TAC_ANIM))
        self.texture = ar.Texture(str(skin))
        self.skin = skin

    def pose_for(self, spec: dict):
        pose = sample_pose(self.main_anims, self.tac_anims, base=spec["base"], gun=spec["gun"],
                           phase=spec["phase"], head_yaw=spec["head_yaw"], pitch=spec["pitch"],
                           moving=spec["moving"], prone=spec["prone"], body_yaw=spec["body_yaw"],
                           time_driven=spec.get("time_driven"), elytra=spec.get("elytra"))
        # HitPoseFactory.build 在所有动画层之后做最终 Head 后处理：
        # builder.rotate(Head, rot.x - pitch, rot.y - headYaw, rot.z)。
        head = next((bone for bone in self.bones if bone.name == "Head"), None)
        if head is not None:
            entry = pose.setdefault("Head", {})
            rotation = entry.get("rotation")
            if rotation is None:
                rotation = head.rotation or [0.0, 0.0, 0.0]
            entry["rotation"] = [float(rotation[0]) - float(spec["pitch"]),
                                 float(rotation[1]) - float(spec["head_yaw"]),
                                 float(rotation[2])]
        return pose

    def render(self, spec: dict, outer: bool = False, *, size: int = 384,
               bounds=None, caption: bool = False, include_outer_mesh: bool = True):
        pose = self.pose_for(spec)
        boxes = build_boxes(self.bones, pose, outer)
        shown = visible_boxes(boxes)
        yaw, pitch = VIEWS[spec["name"]]
        render_yaw = spec.get("render_yaw", spec["body_yaw"])
        world_rotate = 180.0 - render_yaw
        edges = front_edge_segments(boxes, shown, world_rotate, yaw, pitch)
        saved = {}
        if not include_outer_mesh:
            # For the inner-layer column, hide the overlay cubes as well as excluding
            # them from the hit boxes: this is the actual "inner skin" being audited.
            for bone in self.bones:
                saved[bone.name] = bone.cubes
                bone.cubes = [c for c in bone.cubes
                              if not is_outer_layer(bone.name, bone.cubes, c)]
        try:
            rgb, w, h = ar.render_pose(self.bones, pose, size=size, yaw=yaw, pitch=pitch,
                                       zoom=1.0, bg=BACKGROUND, show_ground=True, texture=self.texture,
                                       bounds=bounds, extra_edges=edges, world_rotate=world_rotate)
        finally:
            for bone in self.bones:
                if bone.name in saved:
                    bone.cubes = saved[bone.name]
        image = Image.frombytes("RGB", (w, h), rgb)
        if caption:
            image = with_caption(image, spec["label"] + (" · outer" if outer else " · inner"))
        return image, boxes, shown


def with_caption(image: Image.Image, text: str, font_size: int = 16) -> Image.Image:
    bar_h = 32
    out = Image.new("RGB", (image.width, image.height + bar_h), BACKGROUND)
    out.paste(image, (0, 0))
    draw = ImageDraw.Draw(out)
    draw.text((8, image.height + 6), text, fill=TEXT, font=font(font_size))
    return out


def font(size: int, bold: bool = False):
    # DejaVu covers the ASCII labels used by the diagnostic sheets; the Droid
    # fallback font in this environment renders Latin glyphs as tofu.
    path = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf" if bold else "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"
    try:
        return ImageFont.truetype(path, size)
    except OSError:
        return ImageFont.load_default()


def short_label(spec: dict, boxes: List[dict], shown: List[int]) -> str:
    head = sum(1 for i in shown if boxes[i]["part"] == "HEAD")
    body = len(shown) - head
    # Keep labels inside a ~384 px cell without wrapping; the full action names are
    # already obvious from the row order and the header.
    label = spec["label"]
    label = label.replace("four directions", "four-dir").replace("stand turn", "turn")
    return f"{label}  |  {len(shown)}/{len(boxes)} vis  H{head} B{body}"


def make_sheet(scene: Scene, actions: Sequence[str], selected: Dict[str, List[int]],
               out: Path, title: str, outer: bool = False, size: int = 384):
    cols = max(len(selected[a]) for a in actions)
    cell_w, cell_h = size, size + 30
    margin, header_h = 18, 68
    sheet = Image.new("RGB", (margin * 2 + cols * cell_w,
                              header_h + len(actions) * cell_h + margin * 2), BACKGROUND)
    draw = ImageDraw.Draw(sheet)
    draw.text((margin, 14), title, fill=TEXT, font=font(22, True))
    draw.text((margin, 44), "textured model = supplied skin   ·   orange = HEAD hitbox   ·   cyan = BODY hitbox   ·   "
              "only front-facing visible hitbox edges are drawn", fill=MUTED, font=font(16))
    for row, action in enumerate(actions):
        specs = action_frames(action)
        chosen = [specs[i] for i in selected[action]]
        # fixed camera scale for the row
        bounds_list = []
        for spec in specs[:max(selected[action]) + 1]:
            pose = scene.pose_for(spec)
            bounds_list.append(scene_bounds(scene.bones, pose, 180.0 - spec["body_yaw"]))
        bounds = union_bounds(bounds_list)
        for col, spec in enumerate(chosen):
            image, boxes, shown = scene.render(spec, outer=outer, size=size,
                                                bounds=bounds, caption=False)
            x = margin + col * cell_w
            y = header_h + row * cell_h
            sheet.paste(image, (x, y))
            draw.text((x + 6, y + size + 7), short_label(spec, boxes, shown),
                      fill=TEXT, font=font(12))
            draw.rectangle((x, y, x + size - 1, y + size - 1), outline=(52, 58, 66))
    sheet.save(out)
    print(f"wrote {out} ({sheet.width}x{sheet.height})")


def make_layers_sheet(scene: Scene, out: Path, size: int = 384):
    """Left: inner skin only + default hitboxes.  Right: full skin + outer hitboxes."""
    actions = ["stand-turn", "walk", "prone-bend"]
    chosen = {"stand-turn": [0, 10], "walk": [0, 5], "prone-bend": [0, 10]}
    cols, rows = 2, len(actions)
    cell_w, cell_h = size, size + 34
    margin, header_h = 18, 82
    sheet = Image.new("RGB", (margin * 2 + cols * cell_w, header_h + rows * cell_h + margin),
                      BACKGROUND)
    draw = ImageDraw.Draw(sheet)
    draw.text((margin, 14), "Real-skin hitboxes · left = inner skin (default) · right = outer expansion",
              fill=TEXT, font=font(18, True))
    draw.text((margin, 44), "left: overlay hidden + inner hitboxes   ·   right: full skin + outer hitboxes   ·   "
              "orange=HEAD   cyan=BODY", fill=MUTED, font=font(13))
    # One fixed scale per row, shared by the two modes.
    for row, action in enumerate(actions):
        specs = action_frames(action)
        bounds_list = [scene_bounds(scene.bones, scene.pose_for(specs[i]), 180.0 - specs[i]["body_yaw"])
                       for i in chosen[action]]
        bounds = union_bounds(bounds_list)
        for col, outer in enumerate((False, True)):
            spec = specs[chosen[action][0]]
            image, boxes, shown = scene.render(
                spec, outer=outer, size=size, bounds=bounds, caption=False,
                include_outer_mesh=outer)
            x = margin + col * cell_w
            y = header_h + row * cell_h
            sheet.paste(image, (x, y))
            head = sum(1 for i in shown if boxes[i]["part"] == "HEAD")
            label1 = ("inner (default)" if not outer else "outer (expanded)") + " · " \
                     + spec["label"].replace("four directions", "four-dir").replace("stand turn", "turn")
            label2 = f"{len(shown)}/{len(boxes)} visible boxes · HEAD {head} · BODY {len(shown) - head}"
            draw.text((x + 6, y + size + 2), label1, fill=TEXT, font=font(10))
            draw.text((x + 6, y + size + 15), label2, fill=MUTED, font=font(10))
            draw.rectangle((x, y, x + size - 1, y + size - 1), outline=(52, 58, 66))
    sheet.save(out)
    print(f"wrote {out} ({sheet.width}x{sheet.height})")


def make_model_sheet(scene: Scene, out: Path, size: int = 384):
    """Clean textured front/back/side views; no hitboxes, to verify the skin mapping."""
    specs = [dict(name="stand-turn", base="idle", gun="tac:hold:rifle", phase=0.0,
                  head_yaw=0, pitch=0, moving=False, sprint=False, prone=False, body_yaw=0,
                  label=label) for label in ("skin model · front", "skin model · left",
                                             "skin model · back", "skin model · right")]
    views = [(180.0, 8.0), (90.0, 8.0), (0.0, 8.0), (270.0, 8.0)]
    header_h, cell_w, cell_h, margin = 58, size, size + 28, 16
    sheet = Image.new("RGB", (margin * 2 + 4 * cell_w, header_h + cell_h + margin), BACKGROUND)
    draw = ImageDraw.Draw(sheet)
    draw.text((margin, 12), "Supplied real skin on the built-in 2_steve model · no hitboxes", fill=TEXT, font=font(22, True))
    for i, spec in enumerate(specs):
        pose = scene.pose_for(spec)
        rgb, w, h = ar.render_pose(scene.bones, pose, size=size, yaw=views[i][0], pitch=views[i][1],
                                   zoom=1.0, bg=BACKGROUND, show_ground=True, texture=scene.texture)
        image = Image.frombytes("RGB", (w, h), rgb)
        x = margin + i * cell_w
        sheet.paste(image, (x, header_h))
        draw.text((x + 6, header_h + size + 5), spec["label"], fill=TEXT, font=font(14))
    sheet.save(out)
    print(f"wrote {out} ({sheet.width}x{sheet.height})")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--skin", type=Path, default=DEFAULT_SKIN)
    parser.add_argument("--out-dir", type=Path, default=ROOT / "build/figures")
    parser.add_argument("--gif-frames", action="store_true",
                        help="also write per-frame PNGs for animated GIFs")
    parser.add_argument("--gif-actions", nargs="+", default=None,
                        help="actions to write when --gif-frames is used")
    parser.add_argument("--size", type=int, default=384)
    args = parser.parse_args()
    if not args.skin.exists():
        raise SystemExit(f"skin not found: {args.skin}")
    args.out_dir.mkdir(parents=True, exist_ok=True)
    scene = Scene(args.skin)

    # quick, exact sanity numbers against PerBoneBoxesTest
    idle = dict(name="walk", base="idle", gun=None, phase=0.0, head_yaw=0, pitch=0,
                moving=False, sprint=False, prone=False, body_yaw=0, label="idle")
    pose = scene.pose_for(idle)
    inner_count = len(build_boxes(scene.bones, pose, False))
    outer_count = len(build_boxes(scene.bones, pose, True))
    print("box counts idle:", inner_count, "inner,", outer_count, "outer")
    # Regression against PerBoneBoxesTest: 2_steve has 35 inner and 46 union boxes.
    assert (inner_count, outer_count) == (35, 46), (inner_count, outer_count)

    make_model_sheet(scene, args.out_dir / "tacz-skin-model.png", size=args.size)
    actions = ["walk", "run", "stand-turn", "prone-bend", "prone-crawl", "four-directions"]
    selected = {
        "walk": [0, 5, 10, 15],
        "run": [0, 4, 8, 12],
        "stand-turn": [0, 10, 20, 30],
        "prone-bend": [0, 10, 20, 30],
        "prone-crawl": [0, 5, 10, 15],
        "four-directions": [0, 10, 20, 30],
    }
    make_sheet(scene, actions, selected, args.out_dir / "tacz-skin-actions.png",
               "Real-skin hitbox review · built-in 2_steve · default inner-skin hitboxes",
               outer=False, size=args.size)
    make_layers_sheet(scene, args.out_dir / "tacz-skin-layers.png", size=args.size)
    if args.gif_frames:
        gif_actions = args.gif_actions or actions
        for action in gif_actions:
            frames = action_frames(action)
            pose0 = scene.pose_for(frames[0])
            bounds_list = [scene_bounds(scene.bones, scene.pose_for(spec),
                                        180.0 - spec["body_yaw"]) for spec in frames]
            bounds = union_bounds(bounds_list)
            folder = args.out_dir / "skin_gif_frames" / action
            folder.mkdir(parents=True, exist_ok=True)
            for i, spec in enumerate(frames):
                image, boxes, shown = scene.render(spec, outer=False, size=args.size,
                                                   bounds=bounds, caption=False)
                image = with_caption(image, short_label(spec, boxes, shown))
                image.save(folder / f"frame_{i:04d}.png")
            print(f"wrote {len(frames)} frames for {action}")


if __name__ == "__main__":
    main()
