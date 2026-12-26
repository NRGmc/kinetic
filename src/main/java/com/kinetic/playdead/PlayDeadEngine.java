package com.kinetic.playdead;

import com.kinetic.Kinetic;
import net.minecraftforge.fml.loading.LoadingModList;

/** 服务端装死物理的可用性门，避免在未安装 Zarith 的服务器上解析 Jolt 类型。 */
public final class PlayDeadEngine {
    private static boolean checked;
    private static boolean available;
    private static boolean backendFailed;

    private PlayDeadEngine() {
    }

    public static boolean available() {
        if (!checked) {
            checked = true;
            try {
                var modList = LoadingModList.get();
                available = modList != null && modList.getModFileById("zarith") != null;
            } catch (Throwable failure) {
                available = false;
            }
        }
        return available && !backendFailed;
    }

    public static PlayDeadSimulation create(float[] anchorX, float[] anchorY, float[] anchorZ,
                                            float[] positions, float[] rotations) {
        if (!available()) {
            return null;
        }
        try {
            var simulation = JoltPlayDeadBackend.create(anchorX, anchorY, anchorZ,
                    positions, rotations);
            if (simulation == null) {
                backendFailed = true;
            }
            return simulation;
        } catch (Throwable failure) {
            backendFailed = true;
            Kinetic.LOGGER.warn("[play dead] Jolt backend unavailable", failure);
            return null;
        }
    }
}
