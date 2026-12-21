package com.kinetic.client.compat.curios;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CuriosSnapshotTest {
    private final CuriosSnapshot<String, String> snapshot = new CuriosSnapshot<>(Map.of(
            "head", List.of(new CuriosSnapshot.Fact<>("hat", Set.of("trinket", "head"))),
            "back", List.of(new CuriosSnapshot.Fact<>("pack", Set.of("back")))));

    @Test
    void matchesItemsWithoutMutatingTheSourceInventory() {
        assertTrue(snapshot.hasAny("head", Set.of()));
        assertTrue(snapshot.hasAny("head", Set.of("hat")));
        assertFalse(snapshot.hasAny("head", Set.of("other")));
        assertFalse(snapshot.hasAny("hands", Set.of()));
    }

    @Test
    void matchesAnyTagAndAllTags() {
        assertTrue(snapshot.hasAnyTag("head", List.of("missing", "trinket")));
        assertFalse(snapshot.hasAnyTag("head", List.of("missing")));
        assertTrue(snapshot.hasAllTags("head", List.of("trinket", "head")));
        assertFalse(snapshot.hasAllTags("head", List.of("trinket", "missing")));
        assertTrue(snapshot.hasAllTags("head", List.of()));
        assertFalse(snapshot.hasAllTags("hands", List.of()));
    }
}
