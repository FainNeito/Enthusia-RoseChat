package dev.rosewood.rosechat.staff;

import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** The recipient's preference is stored with their server player data. */
public final class PresencePreference {

    private static final NamespacedKey HIDDEN = new NamespacedKey("rosechat", "hide_join_messages");

    private PresencePreference() {
    }

    public static boolean isHidden(PersistentDataContainer data) {
        return data.has(HIDDEN);
    }

    /** @return whether join and quit messages are now hidden */
    public static boolean toggle(PersistentDataContainer data) {
        if (isHidden(data)) {
            data.remove(HIDDEN);
            return false;
        }
        data.set(HIDDEN, PersistentDataType.BYTE, (byte) 1);
        return true;
    }
}
