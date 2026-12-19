package me.majhrs16.suite.synccommon;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Neutral snapshot of one score on a scoreboard objective.
 *
 * @param entry score entry, non-blank
 * @param value score value
 */
public record LocalScore(String entry, int value) {

    public LocalScore {
        if (entry == null || entry.isBlank()) {
            throw new IllegalArgumentException("entry must not be blank");
        }
    }

    /** @return a map safe to return as a neutral action value */
    public Map<String, Object> toValue() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("entry", entry);
        result.put("value", value);
        return result;
    }
}
