package me.majhrs16.suite.synccommon;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Neutral snapshot of one scoreboard objective exposed by a local backend.
 *
 * @param name        objective id, non-blank
 * @param displayName objective display name, never {@code null}
 */
public record LocalObjective(String name, String displayName) {

    public LocalObjective {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (displayName == null) {
            throw new IllegalArgumentException("displayName must not be null");
        }
    }

    /** @return a map safe to return as a neutral action value */
    public Map<String, Object> toValue() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("name", name);
        value.put("displayName", displayName);
        return value;
    }
}
