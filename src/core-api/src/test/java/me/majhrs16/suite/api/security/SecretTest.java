package me.majhrs16.suite.api.security;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretTest {

    @Test
    void matchesOnlyTheSameMaterial() {
        Secret secret = new Secret("token-123");

        assertTrue(secret.isPresent());
        assertTrue(secret.matches("token-123"));
        assertFalse(secret.matches("token-124"));
        assertFalse(secret.matches("token-12"));
        assertFalse(secret.matches(null));
    }

    @Test
    void exposesBytesOnlyInsideTheOperationAndZeroesTheCopy() {
        Secret secret = new Secret("hmac-key");
        byte[][] seen = new byte[1][];

        int length = secret.applyBytes(bytes -> {
            seen[0] = bytes;
            assertEquals("hmac-key", new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            return bytes.length;
        });

        assertEquals(8, length);
        assertArrayEquals(new byte[8], seen[0]);
    }

    @Test
    void closeClearsStoredCharactersAndFailsClosed() throws Exception {
        Secret secret = new Secret("clave-secreta");

        secret.close();

        assertFalse(secret.isPresent());
        assertFalse(secret.matches("clave-secreta"));
        assertThrows(IllegalStateException.class, () -> secret.applyBytes(bytes -> 1));
        Field field = Secret.class.getDeclaredField("value");
        field.setAccessible(true);
        assertArrayEquals(new char[13], (char[]) field.get(secret));
    }

    @Test
    void emptySecretsNeverMatchAndRejectBlankConstruction() {
        Secret empty = Secret.ofNullable("  ");

        assertFalse(empty.isPresent());
        assertFalse(empty.matches(""));
        assertThrows(IllegalArgumentException.class, () -> new Secret(" "));
    }

    @Test
    void stringFormNeverLeaksTheMaterial() {
        Secret secret = new Secret("token-123");

        assertEquals("Secret[REDACTED]", secret.toString());
    }

    @Test
    void constantTimeEqualsRejectsNullsAndDifferentValues() {
        assertTrue(Secret.constantTimeEquals("abc", "abc"));
        assertFalse(Secret.constantTimeEquals("abc", "abd"));
        assertFalse(Secret.constantTimeEquals(null, "abc"));
    }
}
