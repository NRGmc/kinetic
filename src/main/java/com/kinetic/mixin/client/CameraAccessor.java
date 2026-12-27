package com.kinetic.mixin.client;

import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** 装死相机需要把 Camera 的位置直接写到服务端权威的头部刚体位置。 */
@Mixin(Camera.class)
public interface CameraAccessor {
    @Invoker("setPosition")
    void kinetic$setPosition(Vec3 position);

    @Invoker("setRotation")
    void kinetic$setRotation(float yaw, float pitch);
}
