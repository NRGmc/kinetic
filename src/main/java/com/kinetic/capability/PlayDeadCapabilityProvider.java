package com.kinetic.capability;

import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.CapabilityManager;
import net.minecraftforge.common.capabilities.CapabilityToken;
import net.minecraftforge.common.capabilities.ICapabilitySerializable;
import net.minecraftforge.common.util.LazyOptional;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/** 服务端玩家装死权限与运行时状态提供者。 */
public final class PlayDeadCapabilityProvider implements ICapabilitySerializable<CompoundTag> {
    public static final Capability<PlayDeadCapability> PLAY_DEAD_CAP =
            CapabilityManager.get(new CapabilityToken<>() {
            });

    private PlayDeadCapability instance;

    private PlayDeadCapability create() {
        if (instance == null) {
            instance = new PlayDeadCapability();
        }
        return instance;
    }

    @NotNull
    @Override
    public <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap,
                                             @Nullable Direction side) {
        return PLAY_DEAD_CAP.orEmpty(cap, LazyOptional.of(this::create));
    }

    @NotNull
    @Override
    public <T> LazyOptional<T> getCapability(@NotNull Capability<T> cap) {
        return getCapability(cap, null);
    }

    @Override
    public CompoundTag serializeNBT() {
        return create().serializeNBT();
    }

    @Override
    public void deserializeNBT(CompoundTag nbt) {
        create().deserializeNBT(nbt);
    }
}
