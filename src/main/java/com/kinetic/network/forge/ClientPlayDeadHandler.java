package com.kinetic.network.forge;

import com.kinetic.client.playerragdoll.ClientPlayDeadRagdolls;
import com.kinetic.proto.network.PlayDeadFrame;
import com.kinetic.proto.network.PlayDeadState;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 客户端装死状态/刚体帧接收器；只在当前会话仍有效时应用到客户端主线程。 */
@OnlyIn(Dist.CLIENT)
public final class ClientPlayDeadHandler {
    private ClientPlayDeadHandler() {
    }

    public static void handleState(PlayDeadState message,
                                   Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        var connection = context.getNetworkManager();
        context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection,
                () -> ClientPlayDeadRagdolls.handleState(message)));
        context.setPacketHandled(true);
    }

    public static void handleFrame(PlayDeadFrame message,
                                   Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        var connection = context.getNetworkManager();
        context.enqueueWork(() -> ClientSessionRuntime.runIfCurrent(connection,
                () -> ClientPlayDeadRagdolls.handleFrame(message)));
        context.setPacketHandled(true);
    }
}
