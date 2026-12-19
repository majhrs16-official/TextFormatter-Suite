package me.majhrs16.suite.manager.spi;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RepositoryUrlPolicyTest {

    @TempDir
    Path tempDir;

    @Test
    void acceptsHttpsRemoteAndSameOriginPackage() {
        RepositoryConfig repo = new RepositoryConfig("r", "https://repo.example.com/packages",
                RepositoryConfig.RepositoryType.HTTP, true, 0, Map.of());
        URI index = URI.create("https://repo.example.com/packages/packages.list");
        assertDoesNotThrow(() -> RepositoryUrlPolicy.requireRepositoryUrl(repo.type(), repo.url()));
        assertDoesNotThrow(() -> RepositoryUrlPolicy.requirePackageUrl(
                repo, index, "https://repo.example.com/packages/demo-1.0.0.zip"));
    }

    @Test
    void rejectsRemoteHttpRepositoryAndCrossOriginPackage() {
        assertThrows(IllegalArgumentException.class,
                () -> RepositoryUrlPolicy.requireRepositoryUrl(
                        RepositoryConfig.RepositoryType.HTTP, "http://repo.example.com"));
        assertThrows(IllegalArgumentException.class,
                () -> RepositoryUrlPolicy.requireRepositoryUrl(
                        RepositoryConfig.RepositoryType.GITHUB, "file:///tmp/repo"));
        RepositoryConfig repo = new RepositoryConfig("r", "https://repo.example.com/packages",
                RepositoryConfig.RepositoryType.HTTP, true, 0, Map.of());
        URI index = URI.create("https://repo.example.com/packages/packages.list");
        assertThrows(IllegalArgumentException.class, () -> RepositoryUrlPolicy.requirePackageUrl(
                repo, index, "http://repo.example.com/packages/demo-1.0.0.zip"));
        assertThrows(IllegalArgumentException.class, () -> RepositoryUrlPolicy.requirePackageUrl(
                repo, index, "https://evil.example.com/packages/demo-1.0.0.zip"));
        assertThrows(IllegalArgumentException.class, () -> RepositoryUrlPolicy.requirePackageUrl(
                repo, index, "https://repo.example.com:8443/packages/demo-1.0.0.zip"));
    }

    @Test
    void allowsFileOnlyInsideLocalRepository() {
        RepositoryConfig local = new RepositoryConfig("local", tempDir.toUri().toString(),
                RepositoryConfig.RepositoryType.LOCAL, true, 0, Map.of());
        URI index = tempDir.resolve("packages.list").toUri();
        Path inside = tempDir.resolve("demo-1.0.0.zip");
        Path outside = tempDir.getParent().resolve("escape-1.0.0.zip");
        assertDoesNotThrow(() -> RepositoryUrlPolicy.requirePackageUrl(
                local, index, inside.toUri().toString()));
        assertThrows(IllegalArgumentException.class, () -> RepositoryUrlPolicy.requirePackageUrl(
                local, index, outside.toUri().toString()));
        assertThrows(IllegalArgumentException.class, () -> RepositoryUrlPolicy.requirePackageUrl(
                local, index, "https://example.com/demo-1.0.0.zip"));
        assertThrows(IllegalArgumentException.class,
                () -> RepositoryUrlPolicy.requireRepositoryUrl(
                        RepositoryConfig.RepositoryType.LOCAL, "https://example.com/repo"));
        assertThrows(IllegalArgumentException.class,
                () -> RepositoryUrlPolicy.requireRepositoryUrl(
                        RepositoryConfig.RepositoryType.LOCAL, "file://remotehost/repo"));
    }
}
