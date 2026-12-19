package me.majhrs16.suite.manager.spi;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;

/**
 * Contract used by the runtime to drive the package manager.
 *
 * <p>Implementations live in the embedded manager seed or in an installed
 * manager package. The runtime never links against implementation classes.</p>
 */
public interface PackageManager {
    void initialize() throws IOException;

    List<PackageEntry> packageList();

    List<PackageEntry> packageInstall(Path zipPath, boolean force)
            throws PackageOperationException;

    InstallResult repoInstall(Collection<String> packages, String version,
                              String channel, boolean force, boolean confirmed,
                              Consumer<Collection<PackageEntry>> replacementBarrier);

    InstallResult repoUpgrade();

    RemoveResult repoRemove(String name, String version, String channel,
                            boolean autoRemove, Runnable barrier);

    void packageRemove(String name, String version, String channel,
                       boolean autoRemove, Runnable barrier)
            throws PackageOperationException;

    void cacheClean() throws IOException;

    Path managerDir();
}
