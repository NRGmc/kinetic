package com.kinetic.api.rendering.v0.type;

import com.kinetic.api.internal.annotation.ParallelInvoke;
import com.kinetic.geckolib3.geo.GeoRenderData;

/**
 * Planned render-state modification hook.
 *
 * <p>当前只有类型声明，生产路径没有发布 {@code RegisterRenderStateModifierEvent}，也没有调用本接口；
 * 它不是已接通的公共 API 承诺。
 */
public interface RenderStateModifier<E, R extends GeoRenderData> {
    @ParallelInvoke("entity")
    void apply(E target, R geoRenderData);
}
