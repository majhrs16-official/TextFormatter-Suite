package me.majhrs16.suite.iflow.vm.host.v3;

import java.util.Objects;
import java.util.Set;

/**
 * Verified host identity of one guest {@code PROGRAM}.
 *
 * <p>The SHA-256 is the ROM image hash the host validated. Capabilities are
 * the intersection between the {@code PRG3} declaration and the operator
 * grant. {@code PIDENT 0} is the event bus and never appears here: the bus has
 * no {@code HOST} access.</p>
 */
public record ProgramIdentity(String sha256, Set<String> capabilities) {

    public ProgramIdentity {
        Objects.requireNonNull(sha256, "sha256");
        if (sha256.isBlank()) {
            throw new IllegalArgumentException("sha256 must not be blank");
        }
        capabilities = capabilities == null ? Set.of() : Set.copyOf(capabilities);
    }
}
