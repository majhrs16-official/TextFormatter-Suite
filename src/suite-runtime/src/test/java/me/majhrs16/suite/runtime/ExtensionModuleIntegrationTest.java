package me.majhrs16.suite.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.runtime.PlatformInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** TF-007 regression: a real extension JAR is an ordinary ModuleHost module. */
class ExtensionModuleIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void loadsExampleExtensionThroughModuleHostAndStopsIt() throws Exception {
        Path jar = Path.of(System.getProperty("example-extension.jar"));
        assertTrue(java.nio.file.Files.isRegularFile(jar), "example-extension JAR must exist: " + jar);
        try (ModuleHost host = new ModuleHost(
                tempDir.resolve("library"),
                tempDir.resolve("config"),
                PlatformInfo.current("test", "1.0"),
                FixtureModules.logger())) {
            ActivationResult result = host.activate(jar);

            assertTrue(result.isSuccess(), result.message());
            assertTrue(host.activeModules().contains("example-extension"));
            ModuleDescriptor descriptor = host.knownDescriptors().get("example-extension");
            assertTrue(descriptor.provides().contains(Capability.of("custom-command", SemVer.of(1, 0, 0))));
            assertTrue(descriptor.provides().contains(Capability.of("example-extension", SemVer.of(1, 0, 0))));
            DeactivationResult deactivated = host.deactivate("example-extension");
            assertTrue(deactivated.isClean(), deactivated.message());
            assertFalse(host.activeModules().contains("example-extension"));
        }
    }
}
