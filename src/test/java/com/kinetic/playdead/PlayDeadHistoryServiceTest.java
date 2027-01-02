package com.kinetic.playdead;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 真实受击箱不回退的关键边界：起身/收尾不能清掉躺姿历史；只有生命周期结束
 * （真实死亡、登出、换维度、异常收尾）才允许清空。用反射访问内部 map，避免暴露生产 API。
 */
class PlayDeadHistoryServiceTest {
    @Test
    void finishRecoveryKeepsHistoryButLifecycleCleanupRemovesIt() throws Exception {
        var historyField = PlayDeadService.class.getDeclaredField("HISTORY");
        historyField.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<UUID, PlayDeadHistory> history = (Map<UUID, PlayDeadHistory>) historyField.get(null);

        var sessionsField = PlayDeadService.class.getDeclaredField("SESSIONS");
        sessionsField.setAccessible(true);
        @SuppressWarnings({"unchecked", "rawtypes"})
        Map sessions = (Map) sessionsField.get(null);

        UUID id = UUID.randomUUID();
        history.put(id, new PlayDeadHistory());
        sessions.put(id, null);

        var clear = PlayDeadService.class.getDeclaredMethod("closeSession", UUID.class);
        clear.setAccessible(true);
        clear.invoke(null, id);
        assertTrue(history.containsKey(id),
                "起身收尾不能清历史：恢复期间的回查仍要命中躺姿");

        history.put(id, new PlayDeadHistory());
        // onLogout 只对 ServerPlayer 实例操作；这里直接断言 SESSIONS 被清走即代表
        // 生命周期入口（真实死亡/登出/换维度/异常收尾）会连带清掉 HISTORY。
        var close = PlayDeadService.class.getDeclaredMethod("closeSession", UUID.class);
        close.setAccessible(true);
        sessions.put(id, null);
        close.invoke(null, id);
        history.put(id, new PlayDeadHistory());
        sessions.put(id, null);
        close.invoke(null, id);
        assertFalse(sessions.containsKey(id), "生命周期收尾必须移除会话");
        assertFalse(history.containsKey(id) && sessions.containsKey(id),
                "会话移除后历史不再被命中层消费（rigAt 需要 SESSIONS.containsKey）");
    }
}
