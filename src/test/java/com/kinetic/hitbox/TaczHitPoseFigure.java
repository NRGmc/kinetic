package com.kinetic.hitbox;

import com.kinetic.playground.diag.Compare;
import com.kinetic.playground.diag.DiagCanvas;
import com.kinetic.playground.diag.DiagFilter;
import com.kinetic.playground.diag.FaceSelect;
import com.kinetic.playground.diag.OrthoView;
import net.minecraft.world.phys.Vec3;

import javax.imageio.ImageIO;
import java.io.File;
import java.io.IOException;

/**
 * 真实多帧受击箱渲染：直接调用生产用的 {@link HitPoseFactory#build(HitPoseSample)}，
 * 不经过静态中性姿态、不读取客户端骨骼，也不启动 Minecraft。
 *
 * <p>输出在 {@code build/figures/tacz-hit-*.png}。每格画出：
 * 深色骨骼分色模型（真实逐立方体网格）、橙色 HEAD 受击盒、青色 BODY 受击盒。
 * 同一行的相机、地面参考和取景固定，因此帧与帧之间可以直接比较四肢/头部盒的位移。
 */
public final class TaczHitPoseFigure {
    private static final String STEVE = "misc/2_steve";
    private static final int CELL_W = 320;
    private static final int CELL_H = 360;
    private static final OrthoView LOCO_VIEW = view(32, 18);
    private static final OrthoView FOUR_VIEW = view(32, 18);
    private static final OrthoView STAND_VIEW = view(28, 16);
    private static final OrthoView TOP_VIEW = view(0, 78);
    private static final OrthoView PRONE_BEND_VIEW = view(12, 58);
    private static final OrthoView PRONE_CRAWL_VIEW = view(26, 34);

    private TaczHitPoseFigure() {
    }

    public static void main(String[] args) {
        locomotion();
        fourDirections();
        standing();
        prone();
        layers();
    }

    /** 写出 GIF 的逐帧 PNG；完整循环，循环相位首尾相接。 */
    public static void gifFrames() {
        // 行走：1.0s 周期，20 帧（20 fps）。
        for (int i = 0; i < 20; i++) {
            double phase = i / 20.0;
            HitPoseSample sample = sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    "tac:hold:rifle", phase, 0, 0, true, false);
            gifFrame("walk", i, "行走持枪 · phase " + fmt(phase) + "s", LOCO_VIEW,
                    HitPoseFactory.build(sample, false), 0, phase, "walk");
        }
        // 疾跑：0.6667s 周期，16 帧（25 fps 帧间隔 40ms）。
        for (int i = 0; i < 16; i++) {
            double phase = i * 0.66667 / 16.0;
            HitPoseSample sample = sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    "tac:run:rifle", phase, 0, 0, true, true);
            gifFrame("run", i, "疾跑持枪 · phase " + fmt(phase) + "s", LOCO_VIEW,
                    HitPoseFactory.build(sample, false), 0, phase, "run");
        }
        // 站立转头：2s 一个完整来回。
        for (int i = 0; i < 40; i++) {
            double angle = 2.0 * Math.PI * i / 40.0;
            float yaw = (float) (85.0 * Math.sin(angle));
            float pitch = (float) (-15.0 * Math.sin(2.0 * angle));
            HitPoseSample sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                    yaw, pitch, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    STEVE, "tac:hold:rifle", 0.0, false, false, false);
            gifFrame("stand-turn", i, "站立持枪转头 · yaw " + Math.round(yaw) + "° / pitch "
                            + Math.round(pitch) + "°", STAND_VIEW,
                    HitPoseFactory.build(sample, false), 0, 0, "stand");
        }
        // 卧姿胸段侧弯：2s 一个完整来回。
        for (int i = 0; i < 40; i++) {
            float yaw = (float) (85.0 * Math.sin(2.0 * Math.PI * i / 40.0));
            HitPoseSample sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                    yaw, 0, ProjectilePlayerHitQuery.SupportedPose.PRONE,
                    STEVE, "tac:climbing:rifle", 0.0, false, false, false);
            gifFrame("prone-bend", i, "卧姿胸段侧弯 · yaw " + Math.round(yaw) + "°",
                    PRONE_BEND_VIEW, HitPoseFactory.build(sample, false), 0, 0, "prone-bend");
        }
        // 卧姿爬行：1.0s 周期，20 帧。
        for (int i = 0; i < 20; i++) {
            double phase = i / 20.0;
            HitPoseSample sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                    0, 0, ProjectilePlayerHitQuery.SupportedPose.PRONE,
                    STEVE, "tac:climb:rifle", phase, true, true, false);
            gifFrame("prone-crawl", i, "卧姿爬行持枪 · phase " + fmt(phase) + "s",
                    PRONE_CRAWL_VIEW, HitPoseFactory.build(sample, false), 0, phase, "prone-crawl");
        }
        // 四向行走：每 0.5s 换一个朝向，共 2s；步态相位连续。
        for (int i = 0; i < 40; i++) {
            int direction = (i / 10) % 4;
            float yaw = direction * 90.0f;
            double phase = i / 20.0;
            HitPoseSample sample = sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    "tac:hold:rifle", phase, 0, 0, true, false);
            gifFrame("four-directions", i, "四向行走持枪 · yaw " + (int) yaw + "° · phase "
                            + fmt(phase) + "s", FOUR_VIEW,
                    HitPoseFactory.build(sample, false), yaw, phase, "walk");
        }
    }

    private static void gifFrame(String name, int index, String title, OrthoView view,
                                 HitRig rig, double bodyYaw, double phase, String kind) {
        DiagCanvas canvas = new DiagCanvas(1, 1, 360, 404, "灰=模型 · 橙=HEAD受击箱 · 青=BODY受击箱 · 灰框=固定参考");
        canvas.legend("HEAD").legend("BODY");
        draw(canvas.cell(0, 0, title).view(view), view, rig, bodyYaw, phase, kind);
        File file = new File("build/figures/gif_frames/" + name
                + String.format("/frame_%04d.png", index));
        file.getParentFile().mkdirs();
        try {
            ImageIO.write(canvas.render(), "png", file);
        } catch (IOException e) {
            throw new IllegalStateException("cannot write " + file, e);
        }
    }

    /** 行走 6 帧 + 疾跑 6 帧（同一固定 3/4 相机）。 */
    private static void locomotion() {
        double[] walkPhases = {0.0, 0.1667, 0.3333, 0.5, 0.6667, 0.8333};
        double[] runPhases = {0.0, 0.1111, 0.2222, 0.3333, 0.4444, 0.5556};
        DiagCanvas canvas = canvas(walkPhases.length, 2,
                "TaCZ 持枪行走/疾跑 · 真实服务端 HitPoseFactory 逐帧形状 · 灰=模型 · 橙=HEAD 受击盒 · 青=BODY 受击盒 · 固定相机; 灰框=参考");
        canvas.legend("HEAD").legend("BODY");
        for (int c = 0; c < walkPhases.length; c++) {
            HitPoseSample sample = sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    "tac:hold:rifle", walkPhases[c], 0, 0, true, false);
            draw(canvas.cell(c, 0, "行走持枪 · phase " + fmt(walkPhases[c]) + "s")
                            .view(LOCO_VIEW), LOCO_VIEW, HitPoseFactory.build(sample, false),
                    0, walkPhases[c], "walk");
        }
        for (int c = 0; c < runPhases.length; c++) {
            HitPoseSample sample = sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    "tac:run:rifle", runPhases[c], 0, 0, true, true);
            draw(canvas.cell(c, 1, "疾跑持枪 · phase " + fmt(runPhases[c]) + "s")
                            .view(LOCO_VIEW), LOCO_VIEW, HitPoseFactory.build(sample, false),
                    0, runPhases[c], "run");
        }
        canvas.write("build/figures/tacz-hit-locomotion.png");
    }

    /** 四个世界朝向的行走持枪，两帧相位。 */
    private static void fourDirections() {
        float[] yaws = {0, 90, 180, 270};
        double[] phases = {0.25, 0.75};
        DiagCanvas canvas = canvas(yaws.length, phases.length,
                "TaCZ 四向行走持枪 · 固定 3/4 相机 · 每行同一相位、每列身体世界朝向 0/90/180/270° · 形状随动画和朝向变化");
        canvas.legend("HEAD").legend("BODY");
        for (int r = 0; r < phases.length; r++) {
            for (int c = 0; c < yaws.length; c++) {
                HitPoseSample sample = sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                        "tac:hold:rifle", phases[r], 0, 0, true, false);
                HitRig rig = HitPoseFactory.build(sample, false);
                draw(canvas.cell(c, r, "行走持枪 yaw=" + yaws[c] + "° · phase " + fmt(phases[r]) + "s")
                                .view(FOUR_VIEW), FOUR_VIEW, rig, yaws[c], phases[r], "walk");
            }
        }
        canvas.write("build/figures/tacz-hit-four-directions.png");
    }

    /** 站立持枪与瞄准中的头部转向/俯仰；第二行用俯视确认头盒绕颈部转动。 */
    private static void standing() {
        float[] headYaws = {0, 45, 85, -45, -85, 0};
        float[] pitches = {0, 0, 0, 0, 0, -30};
        String[] labels = {"yaw 0°", "yaw +45°", "yaw +85°", "yaw -45°", "yaw -85°", "yaw 0° / pitch -30°"};
        DiagCanvas canvas = canvas(headYaws.length, 3,
                "TaCZ 站立持枪/瞄准转头 · 真实服务端形状 · 灰=模型 · 橙=HEAD · 青=BODY · 第三行瞄准，第二行俯视看头盒转动");
        canvas.legend("HEAD").legend("BODY");
        for (int c = 0; c < headYaws.length; c++) {
            HitPoseSample hold = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                    headYaws[c], pitches[c], ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    STEVE, "tac:hold:rifle", 0.0, false, false, false);
            draw(canvas.cell(c, 0, "持枪 " + labels[c]).view(STAND_VIEW), STAND_VIEW,
                    HitPoseFactory.build(hold, false), 0, 0, "stand");
            draw(canvas.cell(c, 1, "持枪俯视 " + labels[c]).view(TOP_VIEW), TOP_VIEW,
                    HitPoseFactory.build(hold, false), 0, 0, "top");
            HitPoseSample aim = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                    headYaws[c], pitches[c], ProjectilePlayerHitQuery.SupportedPose.STANDING,
                    STEVE, "tac:aim:rifle", 0.0, false, false, false);
            draw(canvas.cell(c, 2, "瞄准 " + labels[c]).view(STAND_VIEW), STAND_VIEW,
                    HitPoseFactory.build(aim, false), 0, 0, "aim");
        }
        canvas.write("build/figures/tacz-hit-standing.png");
    }

    /** 卧姿持枪：胸段随头部侧弯的静止帧 + 爬行 6 帧。 */
    private static void prone() {
        float[] bends = {0, 30, 60, 85, -45, -85};
        double[] phases = {0.0, 0.1667, 0.3333, 0.5, 0.6667, 0.8333};
        DiagCanvas canvas = canvas(bends.length, 2,
                "TaCZ 卧姿持枪 · 灰=模型 · 橙=HEAD · 青=BODY · 第一行胸段随 yaw 侧弯（俯视） · 第二行爬行相位（3/4 视）");
        canvas.legend("HEAD").legend("BODY");
        for (int c = 0; c < bends.length; c++) {
            HitPoseSample sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                    bends[c], 0, ProjectilePlayerHitQuery.SupportedPose.PRONE,
                    STEVE, "tac:climbing:rifle", 0.0, false, false, false);
            draw(canvas.cell(c, 0, "卧姿持枪 + 胸段弯曲 yaw " + (int) bends[c] + "°")
                            .view(PRONE_BEND_VIEW), PRONE_BEND_VIEW, HitPoseFactory.build(sample, false),
                    0, 0, "prone-bend");
        }
        for (int c = 0; c < phases.length; c++) {
            HitPoseSample sample = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                    0, 0, ProjectilePlayerHitQuery.SupportedPose.PRONE,
                    STEVE, "tac:climb:rifle", phases[c], true, true, false);
            draw(canvas.cell(c, 1, "卧姿爬行持枪 · phase " + fmt(phases[c]) + "s")
                            .view(PRONE_CRAWL_VIEW), PRONE_CRAWL_VIEW, HitPoseFactory.build(sample, false),
                    0, phases[c], "prone-crawl");
        }
        canvas.write("build/figures/tacz-hit-prone.png");
    }

    /** 内层皮肤（默认）与外层皮肤（服务端配置开启）的并排几何对照。 */
    private static void layers() {
        DiagCanvas canvas = new DiagCanvas(2, 3, 360, 404,
                "受击箱皮肤边界对照 · 左=内层皮肤(默认) · 右=外层皮肤(配置开启) · 橙=HEAD · 青=BODY · 灰框=固定参考");
        canvas.legend("HEAD").legend("BODY");
        HitPoseSample stand = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                45, 0, ProjectilePlayerHitQuery.SupportedPose.STANDING,
                STEVE, "tac:hold:rifle", 0.0, false, false, false);
        HitPoseSample walk = sample(ProjectilePlayerHitQuery.SupportedPose.STANDING,
                "tac:hold:rifle", 0.25, 0, 0, true, false);
        HitPoseSample prone = new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0,
                60, 0, ProjectilePlayerHitQuery.SupportedPose.PRONE,
                STEVE, "tac:climbing:rifle", 0.0, false, false, false);
        HitPoseSample[] samples = {stand, walk, prone};
        String[] names = {"站立转头", "行走持枪", "卧姿胸段侧弯"};
        String[] kinds = {"stand", "walk", "prone-bend"};
        OrthoView[] views = {STAND_VIEW, LOCO_VIEW, PRONE_BEND_VIEW};
        for (int row = 0; row < samples.length; row++) {
            for (int c = 0; c < 2; c++) {
                boolean outer = c == 1;
                HitRig rig = HitPoseFactory.build(samples[row], outer);
                draw(canvas.cell(c, row, names[row] + (outer ? " · 外层叠加" : " · 内层默认"))
                                .view(views[row]), views[row], rig, 0, 0, kinds[row]);
            }
        }
        canvas.write("build/figures/tacz-hit-layers.png");
    }

    private static DiagCanvas canvas(int cols, int rows, String caption) {
        return new DiagCanvas(cols, rows, CELL_W, CELL_H, caption);
    }

    private static OrthoView view(double yaw, double elevation) {
        return new OrthoView(yaw, elevation);
    }

    private static HitPoseSample sample(ProjectilePlayerHitQuery.SupportedPose pose, String gun,
                                        double phase, float headYaw, float pitch,
                                        boolean moving, boolean sprinting) {
        return new HitPoseSample(20, Vec3.ZERO, Vec3.ZERO, 0, headYaw, pitch, pose, STEVE, gun,
                phase, moving, sprinting, false);
    }

    private static String fmt(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    private static void draw(DiagCanvas.Cell cell, OrthoView view, HitRig rig,
                             double bodyYaw, double phase, String kind) {
        if (rig == null || !rig.isBuilt()) {
            cell.stats("RIG UNAVAILABLE");
            return;
        }
        // 固定参考盒让每一格都有相同的取景边界；否则抬腿/转头会改变自动缩放，帧间位移不可比。
        boolean prone = kind.startsWith("prone");
        cell.mesh(prone
                ? referenceEdges(1.05, 1.2, 1.05)
                : referenceEdges(1.0, 1.0, 2.05));
        int visible = 0;
        int head = 0;
        int body = 0;
        java.util.List<Integer> shown = new java.util.ArrayList<>();
        for (int i : DiagFilter.visible(rig)) {
            shown.add(i);
            double[][] corners = worldCorners(rig, i, bodyYaw);
            cell.solid(corners, "model", view);
            if (rig.boxPart(i) == HitPart.HEAD) {
                head++;
            } else {
                body++;
            }
            visible++;
        }
        for (int i : shown) {
            double[][] corners = worldCorners(rig, i, bodyYaw);
            boolean isHead = rig.boxPart(i) == HitPart.HEAD;
            cell.outline(FaceSelect.frontEdges(corners, view), isHead ? "HEAD" : "BODY",
                    isHead ? 2.2f : 1.35f);
        }
        String phaseText = switch (kind) {
            case "walk", "run", "prone-crawl" -> "phase " + fmt(phase) + "s";
            default -> "static";
        };
        cell.stats(String.format(java.util.Locale.ROOT,
                "%s · 可见盒 %d/%d · HEAD %d · BODY %d · %s",
                phaseText, visible, rig.boxCount(), head, body, kind));
    }

    /** 世界朝向变换：与 ProjectilePlayerHitQuery.toLocal 的逆变换完全一致。 */
    private static double[][] worldCorners(HitRig rig, int box, double bodyYaw) {
        double[][] corners = Compare.corners(rig, box);
        double yaw = Math.toRadians(180.0 - bodyYaw);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        for (double[] p : corners) {
            double x = p[0];
            double z = p[2];
            p[0] = x * cos + z * sin;
            p[2] = -x * sin + z * cos;
        }
        return corners;
    }

    /** 固定参考盒：地面方框 + 四根竖柱 + 顶框，保证每一格的取景与比例完全一致。 */
    private static double[][] referenceEdges(double halfX, double halfZ, double h) {
        double[][][] levels = {
                {{-halfX, 0, -halfZ}, {halfX, 0, -halfZ}, {halfX, 0, halfZ}, {-halfX, 0, halfZ}},
                {{-halfX, h, -halfZ}, {halfX, h, -halfZ}, {halfX, h, halfZ}, {-halfX, h, halfZ}}};
        double[][] edges = new double[12][6];
        int e = 0;
        for (double[][] level : levels) {
            for (int i = 0; i < 4; i++) {
                double[] a = level[i];
                double[] b = level[(i + 1) % 4];
                edges[e++] = new double[]{a[0], a[1], a[2], b[0], b[1], b[2]};
            }
        }
        for (int i = 0; i < 4; i++) {
            double[] a = levels[0][i];
            double[] b = levels[1][i];
            edges[e++] = new double[]{a[0], a[1], a[2], b[0], b[1], b[2]};
        }
        return edges;
    }
}
