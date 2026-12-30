package com.kinetic.client.animation;

/**
 * Spread a short horizontal catch-up over two displayed ticks. Only a moving player
 * stalled for one or two ticks qualifies. No prediction while packets are missing.
 * Owned by one player capability, accessed only on the render thread.
 */
public final class RemoteMotion {
    private int tick;
    private boolean initialized;
    private int stalled;
    private double speed;
    private double fromX, fromZ, toX, toZ;

    public void reset() {
        initialized = false;
        stalled = 0;
        speed = fromX = fromZ = toX = toZ = 0;
    }

    public void sample(int now, double dx, double dz) {
        if (initialized && tick == now) return;
        if (!initialized || now != tick + 1) reset();
        initialized = true;
        tick = now;
        fromX = toX;
        fromZ = toZ;
        toX = toZ = 0;
        double length = Math.sqrt(dx * dx + dz * dz);
        // Do not bridge teleports, long stalls, large knockback or ordinary starts.
        if (!Double.isFinite(length) || length > 0.65) {
            reset();
            return;
        }
        if (length < 0.001) {
            if (++stalled > 2) speed = 0;
            return;
        }
        if (stalled > 0 && speed >= 0.04 && length > 1.35 * speed) {
            double fraction = Math.min(0.0625, (length - speed) * 0.5) / length;
            toX = -dx * fraction;
            toZ = -dz * fraction;
        }
        speed = length / (stalled + 1);
        stalled = 0;
    }

    public double x(float partial) {
        return fromX + (toX - fromX) * partial;
    }

    public double z(float partial) {
        return fromZ + (toZ - fromZ) * partial;
    }
}
