package com.kinetic.client.wound;

import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WoundRenderTypeCacheTest {
    private static final ResourceLocation TEXTURE =
            new ResourceLocation("kinetic", "test_wound_cache_texture");
    private static final ResourceLocation OTHER =
            new ResourceLocation("kinetic", "test_wound_cache_other");

    @Test
    void cacheSeparatesCullChoicesForTheSameTexture() {
        var cache = new TextureCullCache<String>();
        cache.put(TEXTURE, true, "culled");
        cache.put(TEXTURE, false, "unculled");

        assertEquals("culled", cache.get(TEXTURE, true));
        assertEquals("unculled", cache.get(TEXTURE, false));
        assertNull(cache.get(OTHER, true));
    }

    @Test
    void renderTypeUsesTheTextureAndCullCache() throws Exception {
        String text = Files.readString(
                Path.of("src/main/java/com/kinetic/client/wound/WoundRenderType.java"),
                StandardCharsets.UTF_8);
        assertTrue(text.contains("TextureCullCache<RenderType>"),
                "RenderType 缓存必须按 (texture, cull) 建键");
        assertFalse(text.contains("Map<ResourceLocation, RenderType>"),
                "不能继续只按贴图缓存并固化首次 cull 选择");
        assertTrue(text.contains("cache.get(texture, cull)") && text.contains("cache.put(texture, cull, created)"));
    }
}
