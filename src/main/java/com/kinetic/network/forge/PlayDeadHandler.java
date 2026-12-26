package com.kinetic.network.forge;

import com.kinetic.model.service.ServerModelService;
import com.kinetic.playdead.PlayDeadService;
import com.kinetic.proto.network.PlayDeadAction;
import com.kinetic.proto.network.PlayDeadRequest;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.function.Supplier;

/** 服务端接收装死绝对进入/退出请求。所有校验与切换都在 {@link PlayDeadService}。 */
public final class PlayDeadHandler {
    private PlayDeadHandler() {
    }

    public static void handleRequest(PlayDeadRequest message,
                                     Supplier<NetworkEvent.Context> contextSupplier) {
        var context = contextSupplier.get();
        var sender = context.getSender();
        if (sender != null && message.action() != PlayDeadAction.PLAY_DEAD_ACTION_UNSPECIFIED) {
            enqueueServer(context, sender, () -> PlayDeadService.request(sender,
                    message.action() == PlayDeadAction.PLAY_DEAD_ACTION_ENTER));
        }
        context.setPacketHandled(true);
    }

    private static void enqueueServer(NetworkEvent.Context context,
                                      ServerPlayer sender, Runnable action) {
        var connection = context.getNetworkManager();
        var service = ServerModelService.current().orElse(null);
        var owner = service == null ? null : service.session(sender, connection).orElse(null);
        if (owner != null) {
            context.enqueueWork(() -> service.runIfCurrent(sender, connection, owner, () -> {
                if (owner.active()) {
                    action.run();
                }
            }));
        }
    }
}
