package com.kinetic.hitbox;

/**
 * 某一帧的命中骨架世界矩阵快照。装死布娃娃在服务端从它求出 15 个刚体的初始位姿，
 * 避免读取任何客户端骨骼数据。
 */
public record HitBonePose(RigTemplate template, double[] currentWorld, double[] restWorld) {
    public HitBonePose {
        if (template == null || currentWorld == null || restWorld == null
                || currentWorld.length != template.boneCount() * 12
                || restWorld.length != template.boneCount() * 12) {
            throw new IllegalArgumentException("invalid hit bone pose");
        }
    }
}
