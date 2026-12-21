package com.kinetic.api.rendering.v0.event;

import com.kinetic.api.rendering.v0.TargetKind;
import com.kinetic.api.rendering.v0.type.RenderStateModifier;
import com.kinetic.geckolib3.geo.GeoRenderData;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import it.unimi.dsi.fastutil.objects.ReferenceList;
import it.unimi.dsi.fastutil.objects.ReferenceLists;
import net.minecraftforge.eventbus.api.Event;
import net.minecraftforge.fml.event.IModBusEvent;
import org.apache.commons.lang3.tuple.ImmutablePair;

/**
 * Registration container for {@code RenderStateModifier} instances.
 *
 * <p>当前没有任何生产路径发布该事件，也没有渲染路径调用注册的 modifier；该类型不是已接通的扩展入口，
 * 不构成稳定公共 API 承诺。外部模组不应依赖它已经生效。
 */
public class RegisterRenderStateModifierEvent extends Event implements IModBusEvent {
    private final ReferenceArrayList<ImmutablePair<TargetKind, RenderStateModifier<?, ?>>> modifiers = new ReferenceArrayList<>();

    public RegisterRenderStateModifierEvent() {
    }

    public <E, R extends GeoRenderData> void addModifier(TargetKind kind, RenderStateModifier<E, R> modifier) {
        modifiers.add(ImmutablePair.of(kind, modifier));
    }

    public ReferenceList<ImmutablePair<TargetKind, RenderStateModifier<?, ?>>> get() {
        return ReferenceLists.unmodifiable(modifiers);
    }
}
