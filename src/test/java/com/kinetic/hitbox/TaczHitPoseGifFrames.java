package com.kinetic.hitbox;

/** 生成 GIF 逐帧 PNG 的 playground 入口；随后由 analysis/hitbox/make_tacz_gifs.py 合成为 GIF。 */
public final class TaczHitPoseGifFrames {
    private TaczHitPoseGifFrames() {
    }

    public static void main(String[] args) {
        TaczHitPoseFigure.gifFrames();
    }
}
