package me.majhrs16.suite.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.manager.spi.FileEntry;
import me.majhrs16.suite.manager.spi.InstallResult;
import me.majhrs16.suite.manager.spi.ManifestParser;
import me.majhrs16.suite.manager.spi.PackageEntry;
import me.majhrs16.suite.manager.spi.PackageManager;
import me.majhrs16.suite.manager.spi.PackageManagerProvider;
import me.majhrs16.suite.manager.spi.PackageOperationException;
import me.majhrs16.suite.manager.spi.PackageType;
import me.majhrs16.suite.manager.spi.RemoveResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** ADR-042: embedded seed versus installed manager, without silent fallback. */
public class ManagerBootstrapTest {

    @TempDir
    Path tempDir;

    private final PluginLogger logger = FixtureModules.logger();

    @Test
    void usesEmbeddedSeedWhenNoManagerIsInstalled() throws Exception {
        Path managerDir = tempDir.resolve("data/manager");

        try (ManagerBootstrap.Loaded loaded = load(managerDir)) {
            assertEquals("seed", loaded.source());
            assertInstanceOf(PackageManager.class, loaded.manager());
            assertNotSame(ManagerBootstrapTest.class.getClassLoader(),
                    loaded.manager().getClass().getClassLoader(),
                    "seed classes must load from the isolated manager class loader");
            assertTrue(loaded.jars().stream().allMatch(Files::isRegularFile));
            loaded.manager().initialize();
            assertTrue(loaded.manager().packageList().isEmpty());
        }
        assertTrue(Files.isDirectory(managerDir.resolve("runtime/seed")));
    }

    @Test
    void installedManagerHasPriorityAndDoesNotOpenSeed() throws Exception {
        Path managerDir = writeInstalledManager("2.0.0", true);

        try (ManagerBootstrap.Loaded loaded = load(managerDir)) {
            assertEquals("installed", loaded.source());
            assertInstanceOf(FakeManager.class, loaded.manager());
            assertFalse(Files.exists(managerDir.resolve("runtime/seed")),
                    "the seed must not be extracted or executed when an installed manager exists");
        }
    }

    @Test
    void installedManagerPackageLoadsItsOwnImplementationInIsolation() throws Exception {
        Path managerDir = tempDir.resolve("data/manager");
        Path installRoot = managerDir.getParent();
        List<PackageEntry> entries = new ArrayList<>();
        for (String module : List.of("manager-spi", "manager-core", "manager-apt")) {
            byte[] bytes = readSeedModule(module + ".jar");
            Path jar = installRoot.resolve("manager/library/packages/" + module
                    + "/2.0.0/" + module + "-2.0.0.jar");
            Files.createDirectories(jar.getParent());
            Files.write(jar, bytes);
            entries.add(packageEntry(installRoot, jar, module, bytes));
        }
        writeStatus(managerDir, entries);

        try (ManagerBootstrap.Loaded loaded = load(managerDir)) {
            assertEquals("installed", loaded.source());
            assertNotSame(ManagerBootstrapTest.class.getClassLoader(),
                    loaded.manager().getClass().getClassLoader(),
                    "installed manager classes must load from the installed package, not parent");
            assertEquals("me.majhrs16.suite.manager.apt.ManagerFacade",
                    loaded.manager().getClass().getName());
            loaded.manager().initialize();
            assertEquals(3, loaded.manager().packageList().size());
            assertFalse(Files.exists(managerDir.resolve("runtime/seed")),
                    "the embedded seed must not be extracted when installed manager is used");
        }
    }

    @Test
    void corruptInstalledManagerFailsExplicitlyWithoutSeedFallback() throws Exception {
        Path managerDir = writeInstalledManager("2.0.0", true);
        Path aptJar = managerDir.resolve(
                "library/packages/manager-apt/2.0.0/manager-apt-2.0.0.jar");
        Files.writeString(aptJar, "tampered", StandardCharsets.UTF_8,
                java.nio.file.StandardOpenOption.APPEND);

        IOException failure = assertThrows(IOException.class, () -> load(managerDir));

        assertTrue(failure.getMessage().contains("mismatch"),
                () -> "unexpected failure: " + failure.getMessage());
        assertFalse(Files.exists(managerDir.resolve("runtime/seed")),
                "a corrupt installed manager must never fall back to the seed");
    }

    @Test
    void incompleteInstalledManagerFailsExplicitlyWithoutSeedFallback() throws Exception {
        Path managerDir = writeInstalledManager("2.0.0", true);
        Path status = managerDir.resolve("library/status");
        List<PackageEntry> entries = ManifestParser.parseManifest(Files.readString(status));
        PackageEntry onlyApt = entries.stream()
                .filter(entry -> entry.name().equals("manager-apt"))
                .findFirst().orElseThrow();
        Files.writeString(status, ManifestParser.serialize(List.of(onlyApt)));

        IOException failure = assertThrows(IOException.class, () -> load(managerDir));

        assertTrue(failure.getMessage().contains("incomplete"),
                () -> "unexpected failure: " + failure.getMessage());
        assertFalse(Files.exists(managerDir.resolve("runtime/seed")),
                "an incomplete installed manager must never fall back to the seed");
    }

    @Test
    void installedManagerWithoutProviderFailsExplicitly() throws Exception {
        Path managerDir = writeInstalledManager("2.0.0", false);

        IOException failure = assertThrows(IOException.class, () -> load(managerDir));

        assertTrue(failure.getMessage().contains("exactly one PackageManagerProvider"),
                () -> "unexpected failure: " + failure.getMessage());
        assertFalse(Files.exists(managerDir.resolve("runtime/seed")));
    }

    private ManagerBootstrap.Loaded load(Path managerDir) throws IOException {
        return ManagerBootstrap.load(managerDir, logger,
                "test", "x86_64", "linux", 21);
    }

    private static byte[] readSeedModule(String fileName) throws IOException {
        try (java.io.InputStream input = ManagerBootstrapTest.class.getClassLoader()
                .getResourceAsStream("META-INF/suite/seed/" + fileName)) {
            if (input == null) {
                throw new IOException("Missing test seed resource: " + fileName);
            }
            return input.readAllBytes();
        }
    }

    private static PackageEntry packageEntry(Path installRoot, Path jar, String name,
                                             byte[] bytes) throws Exception {
        String relative = installRoot.relativize(jar).toString().replace('\\', '/');
        Map<String, FileEntry> files = new LinkedHashMap<>();
        files.put(relative, new FileEntry(relative, bytes.length, sha256(bytes), name));
        return new PackageEntry(name, "2.0.0", "stable", PackageType.PACKAGE,
                List.of(), "none", "common", "", "none", "", 0,
                files, "", "", Map.of());
    }

    private static void writeStatus(Path managerDir, List<PackageEntry> entries)
            throws Exception {
        Path status = managerDir.resolve("library/status");
        Files.createDirectories(status.getParent());
        Files.writeString(status, ManifestParser.serialize(entries));
    }

    private Path writeInstalledManager(String version, boolean withProvider) throws Exception {
        Path managerDir = tempDir.resolve("data/manager");
        Path installRoot = managerDir.getParent();
        List<PackageEntry> entries = new ArrayList<>();
        for (String module : List.of("manager-spi", "manager-core", "manager-apt")) {
            Path jar = installRoot.resolve("manager/library/packages/" + module + "/"
                    + version + "/" + module + "-" + version + ".jar");
            Files.createDirectories(jar.getParent());
            byte[] bytes = jarBytes(module, version,
                    withProvider && module.equals("manager-apt"));
            Files.write(jar, bytes);
            String relative = installRoot.relativize(jar).toString().replace('\\', '/');
            FileEntry file = new FileEntry(relative, bytes.length, sha256(bytes), module);
            Map<String, FileEntry> files = new LinkedHashMap<>();
            files.put(relative, file);
            entries.add(new PackageEntry(module, version, "stable", PackageType.PACKAGE,
                    List.of(), "none", "common", "", "none", "", 0,
                    files, "", "", Map.of()));
        }
        Path status = managerDir.resolve("library/status");
        Files.createDirectories(status.getParent());
        Files.writeString(status, ManifestParser.serialize(entries));
        return managerDir;
    }

    private static byte[] jarBytes(String module, String version, boolean provider)
            throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write(("Manifest-Version: 1.0\nImplementation-Title: " + module
                    + "\nImplementation-Version: " + version + "\n").getBytes(
                    StandardCharsets.UTF_8));
            zip.closeEntry();
            if (provider) {
                zip.putNextEntry(new ZipEntry("META-INF/services/"
                        + PackageManagerProvider.class.getName()));
                zip.write((InstalledProvider.class.getName() + "\n")
                        .getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    /** Public provider reachable through the installed JAR service descriptor. */
    public static final class InstalledProvider implements PackageManagerProvider {
        @Override
        public PackageManager create(Path managerDir, PluginLogger logger,
                                     String platform, String arch, String os,
                                     int javaVersion) {
            return new FakeManager(managerDir);
        }
    }

    /** Marker implementation proving the installed provider was selected. */
    public static final class FakeManager implements PackageManager {
        private final Path managerDir;

        FakeManager(Path managerDir) {
            this.managerDir = managerDir;
        }

        @Override public void initialize() { }
        @Override public List<PackageEntry> packageList() { return List.of(); }
        @Override public List<PackageEntry> packageInstall(Path zipPath, boolean force) {
            return List.of();
        }
        @Override public InstallResult repoInstall(java.util.Collection<String> packages,
                                                   String version, String channel,
                                                   boolean force, boolean confirmed,
                                                   java.util.function.Consumer<java.util.Collection<PackageEntry>> barrier) {
            return new InstallResult(true, List.of(), null);
        }
        @Override public InstallResult repoUpgrade() {
            return new InstallResult(true, List.of(), null);
        }
        @Override public RemoveResult repoRemove(String name, String version, String channel,
                                                 boolean autoRemove, Runnable barrier) {
            return new RemoveResult(true, name, null);
        }
        @Override public void packageRemove(String name, String version, String channel,
                                            boolean autoRemove, Runnable barrier)
                throws PackageOperationException { }
        @Override public void cacheClean() { }
        @Override public Path managerDir() { return managerDir; }
    }
}
