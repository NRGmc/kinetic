package com.kinetic.network.forge;

import com.kinetic.client.playerragdoll.ClientPlayDeadRagdolls;
import com.kinetic.proto.network.PlayDeadFrame;
import com.kinetic.proto.network.PlayDeadState;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 客户端装死状态/刚体帧接收器；控制锁生命周期不依赖模型同步会话。 */
@OnlyIn(Dist.CLIENT)
public final class ClientPlayDeadHandler {
    private ClientPlayDeadHandler() {
    }

    public static void handleState(PlayDeadState message,
                                   Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        // 装死状态是控制锁的生命周期信号，不能随模型同步会话的关闭而丢弃；
        // 否则会话异常时客户端会永远停留在锁定/起身画面，只能重生。
        var connection = context.getNetworkManager();
        context.enqueueWork(() -> {
            if (isCurrentConnection(connection)) {
                ClientPlayDeadRagdolls.handleState(message);
            }
        });
        context.setPacketHandled(true);
    }

    public static void handleFrame(PlayDeadFrame message,
                                   Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        var connection = context.getNetworkManager();
        context.enqueueWork(() -> {
            if (isCurrentConnection(connection)) {
                ClientPlayDeadRagdolls.handleFrame(message);
            }
        });
        context.setPacketHandled(true);
    }

    private static boolean isCurrentConnection(Connection connection) {
        var listener = Minecraft.getInstance().getConnection();
        return listener != null && listener.getConnection() == connection && connection.isConnected();
    }
}
