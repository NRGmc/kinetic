package com.kinetic.capability;

import net.minecraft.nbt.CompoundTag;

/**
 * 服务端玩家级“装死”权限与瞬态状态。
 *
 * <p>只有 {@link #isAllowed()} 会写入玩家 NBT 并跨死亡复制；装死阶段与切换冷却属于运行时
 * 状态，登出或死亡后必须回到 {@link Phase#ALIVE}，不能带到下一次生命。
 */
public final class PlayDeadCapability {
    public enum Phase {
        ALIVE,
        RAGDOLL,
        RECOVERING
    }

    private boolean allowed;
    private Phase phase = Phase.ALIVE;
    private long nextToggleTick;

    public boolean isAllowed() {
        return allowed;
    }

    public void setAllowed(boolean allowed) {
        this.allowed = allowed;
    }

    public Phase phase() {
        return phase;
    }

    public void setPhase(Phase phase) {
        this.phase = phase == null ? Phase.ALIVE : phase;
    }

    public boolean isActive() {
        return phase != Phase.ALIVE;
    }

    public long nextToggleTick() {
        return nextToggleTick;
    }

    public void setNextToggleTick(long nextToggleTick) {
        this.nextToggleTick = nextToggleTick;
    }

    /** 复制权限但不复制装死阶段/冷却。 */
    public void copyPermissionFrom(PlayDeadCapability other) {
        this.allowed = other != null && other.allowed;
    }

    public CompoundTag serializeNBT() {
        var tag = new CompoundTag();
        tag.putBoolean("allowed", allowed);
        return tag;
    }

    public void deserializeNBT(CompoundTag tag) {
        // 缺键即 false：默认所有玩家都不允许装死。
        this.allowed = tag != null && tag.getBoolean("allowed");
        this.phase = Phase.ALIVE;
        this.nextToggleTick = 0L;
    }
}
