package me.majhrs16.suite.api.discord;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscordOperationTest {

    @Test
    void numericIdsAreValidatedBeforeAnyAdapterRuns() {
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.CreateChannel("not-a-number", "general", null));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.DeleteChannel("0", null));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.DeleteChannel(" ", null));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.DeleteMessage("42", "abc", null));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.EditMessage("42x", "99", "texto"));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.EditMessage("42", "9x", "texto"));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.AssignRole("7", "9", "12x", null));
    }

    @Test
    void editMessageRequiresNonBlankContent() {
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.EditMessage("42", "99", " "));
        assertEquals("editado",
            new DiscordOperation.EditMessage("42", "99", "editado").content());
    }

    @Test
    void banDeleteWindowIsBounded() {
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.BanMember("7", "9", -1, null));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.BanMember("7", "9", 604_801, null));
        assertEquals(604_800,
            new DiscordOperation.BanMember("7", "9", 604_800, null).deleteMessageSeconds());
    }

    @Test
    void blankOptionalValuesBecomeNull() {
        assertNull(new DiscordOperation.CreateChannel("7", "general", " ").topic());
        assertNull(new DiscordOperation.DeleteMessage("42", "99", "").reason());
        assertNull(new DiscordOperation.AssignRole("7", "9", "11", "  ").reason());
    }

    @Test
    void permissionOverwritesValidateTypeAndUnsignedBits() {
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.SetPermissionOverwrite("42", "7", "user", "0", "0", null));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.SetPermissionOverwrite("42", "7", "role", "-1", "0", null));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.SetPermissionOverwrite("42", "7", "role", "0", "abc", null));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.SetPermissionOverwrite("42", "7", "role",
                "18446744073709551616", "0", null));

        DiscordOperation.SetPermissionOverwrite defaults =
            new DiscordOperation.SetPermissionOverwrite("42", "7", "member", null, " ", null);
        assertEquals("0", defaults.allow());
        assertEquals("0", defaults.deny());
        assertNull(defaults.reason());
        DiscordOperation.SetPermissionOverwrite bits =
            new DiscordOperation.SetPermissionOverwrite("42", "7", "role",
                "18446744073709551615", "1024", " reason ");
        assertEquals("18446744073709551615", bits.allow());
        assertEquals("1024", bits.deny());
        assertEquals(" reason ", bits.reason());
    }

    @Test
    void newDiscordOperationsValidateTheirArguments() {
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.CreateVoiceChannel("7", " "));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.GetMember("7", "x"));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.ListRoles("0"));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.ListAuditEntries("7", 0));
        assertThrows(IllegalArgumentException.class,
            () -> new DiscordOperation.ListAuditEntries("7", 101));
        assertEquals(100, new DiscordOperation.ListAuditEntries("7", 100).limit());
    }

    @Test
    void resultDefaultsBlankReasonsAndCopiesTheValue() {
        assertEquals("not found", new DiscordResult.NotFound(" ").reason());
        assertEquals("forbidden", new DiscordResult.Forbidden(null).reason());
        assertTrue(new DiscordResult.Ok(null).value().isEmpty());
        assertEquals(Map.of("id", "c1"),
            new DiscordResult.Ok(Map.of("id", "c1")).value());
    }
}
