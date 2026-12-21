package com.kinetic.client.compat.curios;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable render-thread projection of visible Curios equipment.
 *
 * <p>The worker-side Molang evaluation only sees the item facts captured on the render thread; it
 * never touches Curios' mutable {@code ItemStackHandler} instances.
 */
final class CuriosSnapshot<I, T> {
    record Fact<I, T>(I item, Set<T> tags) {
    }

    private final Map<String, List<Fact<I, T>>> slots;

    CuriosSnapshot(Map<String, List<Fact<I, T>>> slots) {
        this.slots = Map.copyOf(slots);
    }

    boolean hasAny(String slotType, Set<I> items) {
        for (var fact : facts(slotType)) {
            if (items.isEmpty() || items.contains(fact.item())) {
                return true;
            }
        }
        return false;
    }

    boolean hasAnyTag(String slotType, List<T> tags) {
        for (var fact : facts(slotType)) {
            for (var tag : tags) {
                if (fact.tags().contains(tag)) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean hasAllTags(String slotType, List<T> tags) {
        for (var fact : facts(slotType)) {
            boolean all = true;
            for (var tag : tags) {
                if (!fact.tags().contains(tag)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return true;
            }
        }
        return false;
    }

    private List<Fact<I, T>> facts(String slotType) {
        return slots.getOrDefault(slotType, List.of());
    }
}
