package com.kinetic.geckolib3.model.provider.data;

public class EntityModelData {
    public float limbSwing;
    public float limbSwingAmount;
    public boolean isMoving;
    public boolean isSitting;
    public boolean isChild;
    public float netHeadYaw;
    public float rawNetHeadYaw;
    public float headPitch;
    public float rawHeadPitch;
    public float lerpedAge;
    public float lerpBodyRot;

    /**
     * Converts the walk-animation speed into the moving flag used by animation predicates.
     * The animation speed can be negative during transitions, so the threshold is on magnitude.
     */
    public static boolean movingFromLimbSwing(float limbSwingAmount, float threshold) {
        return Math.abs(limbSwingAmount) > threshold;
    }
}
