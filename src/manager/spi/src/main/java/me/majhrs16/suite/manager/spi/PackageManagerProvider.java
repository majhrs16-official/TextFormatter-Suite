package me.majhrs16.suite.manager.spi;

import me.majhrs16.suite.api.spi.SuiteLogger;

import java.nio.file.Path;

/** Factory resolved through {@code META-INF/services} for a manager seed or package. */
public interface PackageManagerProvider {
    PackageManager create(Path managerDir, SuiteLogger logger,
                          String platform, String arch, String os,
                          int javaVersion);
}
