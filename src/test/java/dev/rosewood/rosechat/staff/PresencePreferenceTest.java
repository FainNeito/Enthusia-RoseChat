package dev.rosewood.rosechat.staff;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PresencePreferenceTest {

    @Test
    void defaultsToVisibleAndPersistsOnlyTheRecipientOptOut() {
        Map<NamespacedKey, Object> savedData = new HashMap<>();
        PersistentDataContainer viewer = container(savedData);
        PersistentDataContainer otherViewer = container(new HashMap<>());

        assertFalse(PresencePreference.isHidden(viewer));
        assertTrue(PresencePreference.toggle(viewer));
        assertTrue(PresencePreference.isHidden(container(savedData)));
        assertFalse(PresencePreference.isHidden(otherViewer));
        assertFalse(PresencePreference.toggle(container(savedData)));
        assertFalse(PresencePreference.isHidden(viewer));
        assertTrue(savedData.isEmpty());
    }

    private static PersistentDataContainer container(Map<NamespacedKey, Object> data) {
        return (PersistentDataContainer) Proxy.newProxyInstance(
                PersistentDataContainer.class.getClassLoader(), new Class<?>[]{PersistentDataContainer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "has" -> data.containsKey(args[0]);
                    case "set" -> data.put((NamespacedKey) args[0], args[2]);
                    case "remove" -> data.remove(args[0]);
                    default -> throw new UnsupportedOperationException(method.getName());
                }
        );
    }
}
