package com.kinetic.hitbox;

import com.kinetic.config.ServerConfig;

/** 玩家受击箱边界的服务端配置读取。默认内层皮肤；服务端配置开启后使用外层皮肤。 */
public final class PlayerHitboxLayer {
    private PlayerHitboxLayer() {
    }

    public static boolean outerSkin() {
        try {
            return ServerConfig.PLAYER_HITBOX_OUTER_SKIN.get();
        } catch (RuntimeException | LinkageError ignored) {
            // 单元测试/早期类加载可能还没有读取 Forge 服务端配置；默认保持内层。
            return false;
        }
    }
}
