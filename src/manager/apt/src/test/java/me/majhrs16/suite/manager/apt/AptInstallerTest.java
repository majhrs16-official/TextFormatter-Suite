package me.majhrs16.suite.manager.apt;

import me.majhrs16.suite.manager.spi.InstallResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import me.majhrs16.suite.api.runtime.ModuleState;
import me.majhrs16.suite.manager.spi.PackageEntry;
import me.majhrs16.suite.manager.spi.PackageType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AptInstallerTest {

    @Test
    void buildsANormalPackageFileName() throws IOException {
        assertEquals("iflow-1.0.0.zip", AptInstaller.packageFileName("iflow", "1.0.0"));
    }

    @Test
    void rejectsTraversalInName() {
        assertThrows(IOException.class, () -> AptInstaller.packageFileName("../../etc/passwd", "1.0.0"));
        assertThrows(IOException.class, () -> AptInstaller.packageFileName("..", "1.0.0"));
        assertThrows(IOException.class, () -> AptInstaller.packageFileName("a/b", "1.0.0"));
    }

    @Test
    void rejectsTraversalInVersion() {
        assertThrows(IOException.class, () -> AptInstaller.packageFileName("iflow", "../../1.0.0"));
        assertThrows(IOException.class, () -> AptInstaller.packageFileName("iflow", "1.0\\0"));
    }

    @Test
    void confirmationResultBuildsAptStylePrompt() {
        RepositoryManager.PackageCandidate candidate = new RepositoryManager.PackageCandidate(
                "iflow-16", "1.0.0", "stable", "local", "https://example.com/iflow-16.zip",
                100, "sha256", 0);
        PackageEntry installed = new PackageEntry(
                "iflow-firewall", "1.0.0", "stable", PackageType.PACKAGE,
                List.of(), List.of("iflow-16"), List.of("iflow"),
                "none", "common", "", "none", "sha256", 100,
                Map.of(), "", "", Map.of());
        DependencyResolver.ResolutionPlan plan = new DependencyResolver.ResolutionPlan(
                List.of(new DependencyResolver.PlanStep(DependencyResolver.PlanStep.Type.INSTALL, candidate)),
                true, null, List.of(installed));

        InstallResult result = InstallResult.confirmation(
                List.of("iflow-16 1.0.0"), List.of("iflow-firewall 1.0.0"));

        assertTrue(result.requiresConfirmation());
        assertEquals("Deseas instalar estos paquetes?: iflow-16 1.0.0\n"
                + "  Reemplazarán a: iflow-firewall 1.0.0", result.confirmationMessage());
    }

    @Test
    void runtimeFailureKeepsTheInstallationAndReportsActivationFailed() {
        InstallResult installed = new InstallResult(
                true, List.of("iflow-16"), null);

        InstallResult failed = installed.withRuntimeFailure(
                ModuleState.ACTIVATION_FAILED, "iflow-16", "start failed", null);

        assertFalse(failed.success());
        assertTrue(failed.installed(), "a runtime failure must not undo the commit");
        assertEquals(ModuleState.ACTIVATION_FAILED, failed.activation());
        assertEquals(InstallResult.FailedStage.RUNTIME, failed.failedStage());
        assertEquals("iflow-16", failed.moduleId());
    }

    @Test
    void commitFailureReportsCommitStageAndNoInstallation() {
        InstallResult failed = InstallResult.failedCommit("boom", null);

        assertFalse(failed.success());
        assertFalse(failed.installed());
        assertEquals(InstallResult.FailedStage.COMMIT, failed.failedStage());
        assertNull(failed.activation());
    }
}
