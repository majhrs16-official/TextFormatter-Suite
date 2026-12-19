package me.majhrs16.suite.runtime;

import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.manager.spi.FileEntry;
import me.majhrs16.suite.manager.spi.ManifestParser;
import me.majhrs16.suite.manager.spi.PackageEntry;
import me.majhrs16.suite.manager.spi.PackageManager;
import me.majhrs16.suite.manager.spi.PackageManagerProvider;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Resolves the package manager according to ADR-042.
 *
 * <p>The host JAR embeds a verified seed of the manager modules. When
 * {@code library/status} contains an installed manager, that manager wins and
 * the seed is not opened or executed. An installed manager that is incomplete,
 * corrupt or cannot provide its service is an explicit error: the bootstrap
 * never falls back to the seed.</p>
 */
public final class ManagerBootstrap {

    /** Seed component package/module names. */
    public static final List<String> SEED_MODULES = List.of(
            "manager-spi", "manager-core", "manager-apt");
    private static final String SEED_RESOURCE_ROOT = "META-INF/suite/seed/";
    private static final String SEED_CHECKSUMS = "SHA256SUMS";

    private ManagerBootstrap() {
    }

    /**
     * Loads either the installed manager or the embedded seed.
     *
     * @return loaded manager plus its isolated class loader
     * @throws IOException when the selected manager fails verification/loading
     */
    public static Loaded load(Path managerDir, PluginLogger logger,
                              String platform, String arch, String os,
                              int javaVersion) throws IOException {
        Path normalizedManagerDir = managerDir.toAbsolutePath().normalize();
        List<PackageEntry> status = readStatus(normalizedManagerDir);
        List<PackageEntry> installed = status.stream()
                .filter(ManagerBootstrap::isManagerEntry)
                .toList();
        if (!installed.isEmpty()) {
            return loadInstalled(normalizedManagerDir, installed, logger,
                    platform, arch, os, javaVersion);
        }
        return loadSeed(normalizedManagerDir, logger,
                platform, arch, os, javaVersion);
    }

    private static List<PackageEntry> readStatus(Path managerDir) throws IOException {
        Path statusFile = managerDir.resolve("library/status");
        if (!Files.exists(statusFile)) {
            return List.of();
        }
        try {
            return ManifestParser.parseManifest(Files.readString(statusFile));
        } catch (ManifestParser.ParseException failure) {
            throw new IOException("Cannot parse library/status: " + failure.getMessage(),
                    failure);
        }
    }

    private static boolean isManagerEntry(PackageEntry entry) {
        return entry.name().equals("manager") || SEED_MODULES.contains(entry.name());
    }

    private static Loaded loadInstalled(Path managerDir, List<PackageEntry> entries,
                                        PluginLogger logger, String platform, String arch,
                                        String os, int javaVersion) throws IOException {
        requireCompleteManagerSet(entries);
        Path installRoot = managerDir.getParent();
        List<Path> jars = new ArrayList<>();
        for (PackageEntry entry : entries) {
            verifyInstalledPackage(installRoot, entry);
            for (FileEntry file : entry.files().values()) {
                if (!file.path().endsWith(".jar")) {
                    continue;
                }
                Path jar = resolveInside(installRoot, file.path());
                if (!Files.isRegularFile(jar)) {
                    throw new IOException("Installed manager file is missing: " + jar);
                }
                jars.add(jar);
            }
        }
        if (jars.isEmpty()) {
            throw new IOException("Installed manager contains no module JARs");
        }
        return createLoaded("installed", jars, managerDir, logger,
                platform, arch, os, javaVersion);
    }

    private static void requireCompleteManagerSet(List<PackageEntry> entries)
            throws IOException {
        boolean hasMeta = entries.stream().anyMatch(e -> e.name().equals("manager"));
        if (hasMeta) {
            return;
        }
        List<String> present = entries.stream().map(PackageEntry::name).sorted().toList();
        List<String> missing = SEED_MODULES.stream()
                .filter(name -> !present.contains(name))
                .toList();
        if (!missing.isEmpty()) {
            throw new IOException("Installed manager is incomplete; missing packages "
                    + missing + " (found " + present + ")");
        }
    }

    private static void verifyInstalledPackage(Path installRoot, PackageEntry entry)
            throws IOException {
        if (entry.files().isEmpty()) {
            throw new IOException("Installed manager package " + entry.name()
                    + " has no file inventory");
        }
        for (FileEntry file : entry.files().values()) {
            Path target = resolveInside(installRoot, file.path());
            if (!Files.isRegularFile(target)) {
                throw new IOException("Installed manager file is missing: " + target);
            }
            long size = Files.size(target);
            if (size != file.size()) {
                throw new IOException("Installed manager file size mismatch: " + target);
            }
            String actual = sha256(target);
            if (!actual.equalsIgnoreCase(file.sha256())) {
                throw new IOException("Installed manager SHA-256 mismatch: " + target);
            }
        }
    }

    private static Loaded loadSeed(Path managerDir, PluginLogger logger,
                                   String platform, String arch, String os,
                                   int javaVersion) throws IOException {
        Map<String, String> checksums = readSeedChecksums();
        Path seedDir = managerDir.resolve("runtime").resolve("seed");
        Files.createDirectories(seedDir);
        List<Path> jars = new ArrayList<>();
        for (Map.Entry<String, String> item : checksums.entrySet()) {
            String fileName = item.getKey();
            String expected = item.getValue();
            byte[] content = readResource(SEED_RESOURCE_ROOT + fileName);
            String actual = sha256(content);
            if (!actual.equalsIgnoreCase(expected)) {
                throw new IOException("Embedded manager seed checksum mismatch for " + fileName);
            }
            Path destination = seedDir.resolve(fileName);
            if (!Files.isRegularFile(destination)
                    || !sha256(destination).equalsIgnoreCase(expected)) {
                Path temp = Files.createTempFile(seedDir, fileName + ".", ".tmp");
                try {
                    Files.write(temp, content);
                    Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException fallback) {
                    Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
            jars.add(destination);
        }
        return createLoaded("seed", jars, managerDir, logger,
                platform, arch, os, javaVersion);
    }

    private static Map<String, String> readSeedChecksums() throws IOException {
        byte[] content = readResource(SEED_RESOURCE_ROOT + SEED_CHECKSUMS);
        Map<String, String> checksums = new LinkedHashMap<>();
        for (String line : new String(content, StandardCharsets.UTF_8).split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String[] parts = trimmed.split("\\s+", 2);
            if (parts.length != 2) {
                throw new IOException("Malformed embedded seed checksum line: " + line);
            }
            String fileName = parts[1].trim();
            if (!fileName.matches("[A-Za-z0-9._-]+") || fileName.contains("..")) {
                throw new IOException("Unsafe embedded seed file name: " + fileName);
            }
            checksums.put(fileName, parts[0].trim());
        }
        for (String module : SEED_MODULES) {
            if (!checksums.containsKey(module + ".jar")) {
                throw new IOException("Embedded manager seed manifest incomplete: "
                        + module + ".jar");
            }
        }
        return checksums;
    }

    private static byte[] readResource(String name) throws IOException {
        ClassLoader loader = ManagerBootstrap.class.getClassLoader();
        try (InputStream input = loader.getResourceAsStream(name)) {
            if (input == null) {
                throw new IOException("Host artifact has no embedded manager seed resource: "
                        + name);
            }
            return input.readAllBytes();
        }
    }

    private static Loaded createLoaded(String source, List<Path> jars, Path managerDir,
                                       PluginLogger logger, String platform, String arch,
                                       String os, int javaVersion)
            throws IOException {
        URL[] urls = new URL[jars.size()];
        for (int i = 0; i < jars.size(); i++) {
            urls[i] = jars.get(i).toUri().toURL();
        }
        ClassLoader parent = ManagerBootstrap.class.getClassLoader();
        ManagerClassLoader loader = new ManagerClassLoader("suite-manager-" + source, urls, parent);
        try {
            List<String> providerNames = providerNames(jars);
            if (providerNames.size() != 1) {
                throw new IOException("Manager source '" + source
                        + "' must provide exactly one PackageManagerProvider, found "
                        + providerNames.size());
            }
            PackageManagerProvider provider = instantiateProvider(
                    providerNames.get(0), loader);
            PackageManager manager = provider.create(
                    managerDir, logger, platform, arch, os, javaVersion);
            if (manager == null) {
                throw new IOException("Manager provider returned no PackageManager for source '"
                        + source + "'");
            }
            return new Loaded(source, manager, loader, List.copyOf(jars));
        } catch (IOException | RuntimeException failure) {
            try {
                loader.close();
            } catch (IOException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            if (failure instanceof IOException io) {
                throw io;
            }
            throw new IOException("Cannot load manager source '" + source + "': "
                    + failure.getMessage(), failure);
        }
    }

    private static List<String> providerNames(List<Path> jars) throws IOException {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (Path jar : jars) {
            try (JarFile file = new JarFile(jar.toFile())) {
                JarEntry entry = file.getJarEntry(
                        "META-INF/services/" + PackageManagerProvider.class.getName());
                if (entry == null) {
                    continue;
                }
                String content;
                try (InputStream input = file.getInputStream(entry)) {
                    content = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                }
                for (String line : content.split("\\R")) {
                    int comment = line.indexOf('#');
                    String name = (comment >= 0 ? line.substring(0, comment) : line).trim();
                    if (!name.isEmpty()) {
                        names.add(name);
                    }
                }
            }
        }
        return List.copyOf(names);
    }

    private static PackageManagerProvider instantiateProvider(String className,
                                                                ClassLoader loader)
            throws IOException {
        try {
            Class<?> type = Class.forName(className, true, loader);
            if (!PackageManagerProvider.class.isAssignableFrom(type)) {
                throw new IOException("Manager provider does not implement PackageManagerProvider: "
                        + className);
            }
            return (PackageManagerProvider) type.getDeclaredConstructor().newInstance();
        } catch (IOException failure) {
            throw failure;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            throw new IOException("Cannot instantiate manager provider " + className
                    + ": " + failure.getMessage(), failure);
        }
    }

    private static Path resolveInside(Path root, String relative) throws IOException {
        Path normalizedRoot = root.toAbsolutePath().normalize();
        Path target = normalizedRoot.resolve(relative).normalize();
        if (!target.startsWith(normalizedRoot)) {
            throw new IOException("Manager file escapes installation root: " + relative);
        }
        return target;
    }

    private static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) > 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new IOException("SHA-256 unavailable", failure);
        }
    }

    private static String sha256(byte[] content) throws IOException {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException failure) {
            throw new IOException("SHA-256 unavailable", failure);
        }
    }

    /**
     * Child-first only for manager implementations and their bundled third-party
     * libraries. Suite SPI/API contracts remain parent-first so both the host
     * and the manager share the same interface identities.
     */
    private static final class ManagerClassLoader extends URLClassLoader {
        private static final List<String> CHILD_FIRST_PREFIXES = List.of(
                "me.majhrs16.suite.manager.apt.",
                "me.majhrs16.suite.manager.core.",
                "com.google.gson.",
                "okhttp3.",
                "okio.",
                "kotlin.",
                "org.yaml.snakeyaml.",
                "org.apache.commons.compress.",
                "org.apache.commons.io.",
                "org.apache.commons.lang3.",
                "org.jetbrains.annotations.");

        ManagerClassLoader(String name, URL[] urls, ClassLoader parent) {
            super(name, urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve)
                throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null && isChildFirst(name)) {
                    try {
                        loaded = findClass(name);
                    } catch (ClassNotFoundException ignored) {
                        // Fall back to parent for platform/container classes.
                    }
                }
                if (loaded == null) {
                    return super.loadClass(name, resolve);
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }

        private static boolean isChildFirst(String name) {
            for (String prefix : CHILD_FIRST_PREFIXES) {
                if (name.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }
    }

    /** Loaded manager plus the class loader that owns its implementation classes. */
    public static final class Loaded implements AutoCloseable {
        private final String source;
        private final PackageManager manager;
        private final URLClassLoader classLoader;
        private final List<Path> jars;

        private Loaded(String source, PackageManager manager, URLClassLoader classLoader,
                       List<Path> jars) {
            this.source = source;
            this.manager = manager;
            this.classLoader = classLoader;
            this.jars = jars;
        }

        public String source() { return source; }
        public PackageManager manager() { return manager; }
        public List<Path> jars() { return jars; }

        @Override
        public void close() throws IOException {
            classLoader.close();
        }
    }
}
