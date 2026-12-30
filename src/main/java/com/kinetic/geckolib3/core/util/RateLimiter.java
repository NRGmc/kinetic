package com.kinetic.geckolib3.core.util;

public class RateLimiter {
    private float interval;
    private float aggregate;
    private float lastRequestTime;

    public RateLimiter() {
        interval = 1f / 120;
        aggregate = 1;
        lastRequestTime = 0;
    }

    public void setLimit(int limitPerSec) {
        interval = 1f / limitPerSec;
    }

    /** Non-consuming scheduling probe. Match request's float arithmetic exactly. */
    public boolean due(float time, int limitPerSec) {
        return aggregate + (time - lastRequestTime) >= 1f / limitPerSec;
    }

    public boolean request(float time) {
        aggregate += time - lastRequestTime;
        lastRequestTime = time;

        if (aggregate < interval) {
            return false;
        }

        this.aggregate %= this.interval;
        return true;
    }

    public float getInterval() {
        return interval;
    }

    public void reset() {
        aggregate = interval;
        lastRequestTime = 0;
    }
}
