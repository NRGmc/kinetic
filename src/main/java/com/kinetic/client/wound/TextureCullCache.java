package com.kinetic.client.wound;

import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

/**
 * Cache keyed by both the mask texture and the current back-face culling choice.
 *
 * <p>The cull state is baked into a {@code RenderType}; keying only by texture would keep the
 * first-built cull choice after {@code CullBackFaces} is toggled.
 */
final class TextureCullCache<V> {
    private record Key(ResourceLocation texture, boolean cull) {
    }

    private final Map<Key, V> entries = new HashMap<>();

    V get(ResourceLocation texture, boolean cull) {
        return entries.get(new Key(texture, cull));
    }

    void put(ResourceLocation texture, boolean cull, V value) {
        entries.put(new Key(texture, cull), value);
    }
}
