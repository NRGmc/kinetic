package com.kinetic.network.forge;

import com.kinetic.playdead.PlayDeadService;
import com.kinetic.proto.network.PlayDeadAction;
import com.kinetic.proto.network.PlayDeadRequest;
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
        if (sender != null && message.action() != PlayDeadAction.PLAY_DEAD_ACTION_UNSPECIFIED
                && message.action() != PlayDeadAction.UNRECOGNIZED) {
            // 这是玩家自身装死/起身的玩法控制，不属于模型同步会话；会话异常不能
            // 让玩家无法起身。主体由 Forge 的已认证 sender 决定，权限仍由服务端校验。
            var connection = context.getNetworkManager();
            context.enqueueWork(() -> {
                if (sender.connection != null && sender.connection.connection == connection
                        && connection.isConnected() && !sender.isRemoved()) {
                    PlayDeadService.request(sender, message.action() == PlayDeadAction.PLAY_DEAD_ACTION_ENTER);
                }
            });
        }
        context.setPacketHandled(true);
    }
}
