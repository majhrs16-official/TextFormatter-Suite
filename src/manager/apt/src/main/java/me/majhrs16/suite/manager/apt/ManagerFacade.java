package me.majhrs16.suite.manager.apt;

import me.majhrs16.suite.manager.core.LocalPackageDatabase;
import me.majhrs16.suite.manager.core.PackageInstaller;
import me.majhrs16.suite.manager.spi.InstallResult;
import me.majhrs16.suite.manager.spi.ManifestParser;
import me.majhrs16.suite.manager.spi.PackageManager;
import me.majhrs16.suite.manager.spi.PackageOperationException;
import me.majhrs16.suite.manager.spi.RemoveResult;
import me.majhrs16.suite.manager.spi.PackageEntry;
import me.majhrs16.suite.manager.spi.RepositoryConfig;
import me.majhrs16.suite.manager.spi.RepoConfigParser;
import me.majhrs16.suite.manager.spi.Version;
import me.majhrs16.suite.api.spi.PluginLogger;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Package manager facade for the APT/dpkg architecture.
 *
 * <p>It owns installation facts and repository operations. Live module state
 * belongs to {@code suite-runtime}; the manager commits files and status, and
 * the runtime activates the committed packages afterwards.</p>
 */
public final class ManagerFacade implements PackageManager {

    private final Path managerDir;
    private final PluginLogger logger;
    private final String platform;
    private final String arch;
    private final String os;
    private final int javaVersion;

    private LocalPackageDatabase database;
    private PackageInstaller installer;
    private RepositoryManager repoManager;
    private DependencyResolver resolver;
    private AptInstaller aptInstaller;
    private List<RepositoryConfig> repositories;
    private boolean initialized = false;

    public ManagerFacade(Path managerDir, PluginLogger logger, String platform, String arch, String os, int javaVersion) {
        this.managerDir = managerDir.toAbsolutePath();
        this.logger = logger;
        this.platform = platform;
        this.arch = arch;
        this.os = os;
        this.javaVersion = javaVersion;
    }

    /**
     * Initializes the manager: loads repo.yml, creates database, loads cached indexes.
     */
    public void initialize() throws IOException {
        if (initialized) return;

        // 1. Load repository configuration
        Path repoYml = managerDir.resolve("repo.yml");
        try {
            repositories = RepoConfigParser.parse(repoYml);
        } catch (RepoConfigParser.ParseException e) {
            throw new IOException("Failed to parse repo.yml: " + e.getMessage(), e);
        }
        logger.info("Loaded " + repositories.size() + " repository configurations");

        // 2. Initialize local package database (dpkg)
        database = new LocalPackageDatabase(managerDir);
        database.initialize();
        logger.info("Local package database initialized: " + database.getAllPackages().size() + " packages installed");

        // 3. Create installer (dpkg) and recover interrupted stage-2 journals
        Path installRoot = managerDir.getParent(); // Server root (plugins/mods dir)
        installer = new PackageInstaller(database, installRoot, logger);
        try {
            installer.recoverIncompleteOperations();
        } catch (PackageInstaller.InstallException failure) {
            throw new IOException("Cannot recover interrupted package operations: "
                    + failure.getMessage(), failure);
        }

        // 4. Create repository manager (APT)
        repoManager = new RepositoryManager(database, repositories, logger);
        repoManager.loadCachedIndexes();

        // 5. Create dependency resolver
        resolver = new DependencyResolver(repoManager, database, installer, logger,
                platform, arch, os, javaVersion);

        // 6. Create APT installer
        aptInstaller = new AptInstaller(resolver, installer, database, logger);

        initialized = true;
        logger.info("Module Manager initialized (APT/dpkg architecture)");
    }

    /**
     * Updates repository indexes (`/suite repo update`).
     */
    public RepositoryManager.UpdateResult repoUpdate() throws IOException {
        ensureInitialized();
        return repoManager.updateAll();
    }

    /**
     * Installs packages from repositories (`/suite repo install`).
     * Automatically confirms plans that do not need a runtime barrier. Use the
     * overload with a replacement barrier when {@code Exclude} may remove active
     * packages.
     */
    public InstallResult repoInstall(Collection<String> packages, String version, String channel, boolean force) {
        ensureInitialized();
        return aptInstaller.install(packages, version, channel, force);
    }

    /**
     * Installs packages from repositories, optionally confirming replacement of
     * installed packages that conflict through {@code Exclude}.
     */
    public InstallResult repoInstall(Collection<String> packages, String version,
                                                   String channel, boolean force, boolean confirmed) {
        return repoInstall(packages, version, channel, force, confirmed, replaced -> {
            throw new IllegalStateException(
                    "Replacement requires a runtime barrier: " + replaced);
        });
    }

    /**
     * Installs packages from repositories and lets the runtime deactivate the
     * installed packages that the plan replaces through {@code Exclude}.
     */
    public InstallResult repoInstall(Collection<String> packages, String version,
                                                   String channel, boolean force, boolean confirmed,
                                                   Consumer<Collection<PackageEntry>> replacementBarrier) {
        ensureInitialized();
        return aptInstaller.install(packages, version, channel, force, confirmed,
                replacementBarrier);
    }

    /**
     * Upgrades all packages (`/suite repo upgrade`). The runtime activates the
     * committed versions afterwards; this method never vetoes the commit.
     */
    public InstallResult repoUpgrade() {
        ensureInitialized();
        return aptInstaller.upgrade();
    }

    /**
     * Fixes broken dependencies (`/suite repo fix-broken`).
     */
    public InstallResult repoFixBroken() {
        ensureInitialized();
        return aptInstaller.fixBroken();
    }

    /**
     * Removes a package (`/suite repo remove`).
     */
    public RemoveResult repoRemove(String name, String version, String channel, boolean autoRemove) {
        ensureInitialized();
        return aptInstaller.remove(name, version, channel, autoRemove);
    }

    /**
     * Removes a package after a runtime barrier has deactivated its modules.
     */
    public RemoveResult repoRemove(String name, String version, String channel,
                                                boolean autoRemove, Runnable barrier) {
        ensureInitialized();
        return aptInstaller.remove(name, version, channel, autoRemove, barrier);
    }

    /** Cleans only the download cache; installed files and journals stay intact. */
    public void cacheClean() throws IOException {
        ensureInitialized();
        aptInstaller.cacheClean();
    }

    /**
     * Installs a local ZIP package (`/suite package install`).
     */
    public List<PackageEntry> packageInstall(Path zipPath, boolean force) throws PackageOperationException {
        ensureInitialized();
        try {
            return installer.install(zipPath, force);
        } catch (PackageInstaller.InstallException failure) {
            throw new PackageOperationException(failure.getMessage(), failure);
        }
    }

    /**
     * Lists installed packages (`/suite package list`).
     */
    public List<PackageEntry> packageList() {
        ensureInitialized();
        return database.getAllPackages();
    }

    /**
     * Removes an installed package (`/suite package remove`).
     */
    public void packageRemove(String name, String version, String channel, boolean autoRemove)
            throws PackageOperationException {
        ensureInitialized();
        try {
            installer.remove(name, version, channel, autoRemove);
        } catch (PackageInstaller.InstallException failure) {
            throw new PackageOperationException(failure.getMessage(), failure);
        }
    }

    /**
     * Removes a local package after the runtime barrier has run.
     */
    public void packageRemove(String name, String version, String channel, boolean autoRemove,
                              Runnable barrier) throws PackageOperationException {
        ensureInitialized();
        try {
            installer.remove(name, version, channel, autoRemove, barrier);
        } catch (PackageInstaller.InstallException failure) {
            throw new PackageOperationException(failure.getMessage(), failure);
        }
    }

    /**
     * Lists files of a package (`/suite package files`).
     */
    public List<me.majhrs16.suite.manager.spi.FileEntry> packageFiles(String name, String version, String channel) {
        ensureInitialized();
        return installer.listFiles(name, version, channel);
    }

    /**
     * Verifies a package (`/suite package verify`).
     */
    public LocalPackageDatabase.VerificationResult packageVerify(String name, String version, String channel) {
        ensureInitialized();
        return installer.verify(name, version, channel);
    }

    /**
     * Gets available packages from repositories.
     */
    public Map<String, List<RepositoryManager.PackageCandidate>> getAvailablePackages() {
        ensureInitialized();
        return repoManager.getAllAvailablePackages();
    }

    /**
     * Checks for updates for installed packages.
     */
    public List<PackageEntry> checkUpdates() {
        ensureInitialized();
        List<PackageEntry> updates = new ArrayList<>();
        for (PackageEntry installed : database.getAllPackages()) {
            List<RepositoryManager.PackageCandidate> candidates = repoManager.findCandidates(
                    installed.name(), ">=" + installed.version(), installed.channel());
            if (!candidates.isEmpty()) {
                RepositoryManager.PackageCandidate best = candidates.get(0);
                if (Version.parse(best.version()).compareTo(Version.parse(installed.version())) > 0) {
                    updates.add(installed);
                }
            }
        }
        return updates;
    }

    public LocalPackageDatabase getDatabase() { return database; }
    public RepositoryManager getRepoManager() { return repoManager; }
    public DependencyResolver getResolver() { return resolver; }
    public AptInstaller getAptInstaller() { return aptInstaller; }
    public PackageInstaller getInstaller() { return installer; }
    public List<RepositoryConfig> getRepositories() { return repositories; }
    public Path managerDir() { return managerDir; }

    private void ensureInitialized() {
        if (!initialized) {
            throw new IllegalStateException("ManagerFacade not initialized. Call initialize() first.");
        }
    }
}