package me.majhrs16.suite.manager.apt;

import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.manager.spi.PackageManager;
import me.majhrs16.suite.manager.spi.PackageManagerProvider;

import java.nio.file.Path;

/** Service-loader entry point for the bundled APT/dpkg manager. */
public final class ManagerFacadeProvider implements PackageManagerProvider {
    @Override
    public PackageManager create(Path managerDir, PluginLogger logger,
                                 String platform, String arch, String os,
                                 int javaVersion) {
        return new ManagerFacade(managerDir, logger, platform, arch, os, javaVersion);
    }
}
