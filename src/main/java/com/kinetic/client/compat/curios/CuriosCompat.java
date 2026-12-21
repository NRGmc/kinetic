package com.kinetic.client.compat.curios;

import com.kinetic.geckolib3.core.molang.binding.ContextBinding;
import com.kinetic.molang.runtime.Function;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraftforge.fml.loading.LoadingModList;
import top.theillusivec4.curios.api.CuriosApi;

import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import static com.kinetic.client.compat.curios.CuriosCompatInner.searchCuriosHandler;

/**
 * Curios 查询的客户端门面。
 *
 * <p><b>线程约束</b>：动画求值既可能在渲染线程，也可能在 {@code AnimatableEntity} 的异步 worker 上。
 * {@code CuriosApi} 返回的 {@code ItemStackHandler} 不是线程安全的，因此异步更新在提交 worker 前
 * 于渲染线程捕获 {@link CuriosSnapshot}，worker 查询只读取该不可变快照。渲染线程本身仍直接查询实时
 * 装备；缺少当帧快照的非渲染线程调用保持失败关闭（返回 false），不放开对 Curios 的跨线程访问。
 */
public class CuriosCompat {
    private static final String MOD_ID = "curios";
    private static boolean INSTALLED;
    private static final Map<LivingEntity, CuriosSnapshot<Item, TagKey<Item>>> SNAPSHOTS =
            new WeakHashMap<>();

    public static void init() {
        INSTALLED = LoadingModList.get().getModFileById(MOD_ID) != null;
    }

    public static boolean isInstalled() {
        return INSTALLED;
    }

    /**
     * 当前是否在渲染线程（= 客户端主线程）。
     *
     * <p>离线单测没有 GL 上下文，{@link RenderSystem} 不可用，这时放行以保持原有行为。
     */
    private static boolean onRenderThread() {
        try {
            return RenderSystem.isOnRenderThread();
        } catch (Throwable unavailable) {
            return true;
        }
    }

    public static boolean hasAnyItemEquipped(LivingEntity entity, String slotType, ReferenceOpenHashSet<Item> items) {
        if (!INSTALLED) {
            return false;
        }
        if (onRenderThread()) {
            return CuriosApi.getCuriosInventory(entity)
                    .map(handler -> handler)
                    .flatMap(inventory -> inventory.getStacksHandler(slotType))
                    .map(curiosHandler -> searchCuriosHandler(curiosHandler, itemStack -> items.isEmpty() || items.contains(itemStack.getItem())) != null)
                    .orElse(false);
        }
        var snapshot = snapshotFor(entity);
        return snapshot != null && snapshot.hasAny(slotType, items);
    }

    public static boolean hasAnyItemEquippedWithAnyTag(LivingEntity entity, String slotType, List<TagKey<Item>> tags) {
        if (!INSTALLED) {
            return false;
        }
        if (onRenderThread()) {
            return CuriosApi.getCuriosInventory(entity)
                    .map(handler -> handler)
                    .flatMap(inventory -> inventory.getStacksHandler(slotType))
                    .map(curiosHandler -> searchCuriosHandler(curiosHandler, itemStack -> {
                        for (var tagKey : tags) {
                            if (itemStack.is(tagKey)) {
                                return true;
                            }
                        }
                        return false;
                    }) != null)
                    .orElse(false);
        }
        var snapshot = snapshotFor(entity);
        return snapshot != null && snapshot.hasAnyTag(slotType, tags);
    }

    public static boolean hasAnyItemEquippedWithAllTag(LivingEntity entity, String slotType, List<TagKey<Item>> tags) {
        if (!INSTALLED) {
            return false;
        }
        if (onRenderThread()) {
            return CuriosApi.getCuriosInventory(entity)
                    .map(handler -> handler)
                    .flatMap(inventory -> inventory.getStacksHandler(slotType))
                    .map(curiosHandler -> searchCuriosHandler(curiosHandler, itemStack -> {
                        for (var tagKey : tags) {
                            if (!itemStack.is(tagKey)) {
                                return false;
                            }
                        }
                        return true;
                    }) != null)
                    .orElse(false);
        }
        var snapshot = snapshotFor(entity);
        return snapshot != null && snapshot.hasAllTags(slotType, tags);
    }

    /**
     * Captures this entity's visible Curios equipment for the workers submitted in the same frame.
     * Must be called on the render thread before the animation worker is scheduled.
     */
    public static void captureSnapshot(LivingEntity entity) {
        if (!INSTALLED || entity == null || !onRenderThread()) {
            return;
        }
        try {
            var snapshot = CuriosCompatInner.captureSnapshot(entity);
            synchronized (SNAPSHOTS) {
                if (snapshot == null) {
                    SNAPSHOTS.remove(entity);
                } else {
                    SNAPSHOTS.put(entity, snapshot);
                }
            }
        } catch (Throwable unavailable) {
            synchronized (SNAPSHOTS) {
                SNAPSHOTS.remove(entity);
            }
        }
    }

    private static CuriosSnapshot<Item, TagKey<Item>> snapshotFor(LivingEntity entity) {
        synchronized (SNAPSHOTS) {
            return SNAPSHOTS.get(entity);
        }
    }

    public static void addMolangBinding(ContextBinding binding) {
        if (INSTALLED) {
            CuriosCompatInner.addMolangBinding(binding);
        } else {
            addMolangBindingPlaceholder(binding);
        }
    }

    private static void addMolangBindingPlaceholder(ContextBinding binding) {
        binding.function("has_any_curios", Function.PLACE_HOLDER);
        binding.function("has_any_curios_with_all_tags", Function.PLACE_HOLDER);
        binding.function("has_any_curios_with_any_tag", Function.PLACE_HOLDER);
        binding.livingEntityVar("dump_curios", ctx -> {
            ctx.debugPrint("Curios not installed.");
            return null;
        });
    }
}
