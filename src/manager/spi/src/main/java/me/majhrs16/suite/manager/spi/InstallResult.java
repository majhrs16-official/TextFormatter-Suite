package me.majhrs16.suite.manager.spi;

import me.majhrs16.suite.api.runtime.ModuleState;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Result of a repository-backed install or upgrade operation, including the
 * persisted stage-3 activation outcome.
 */
public final class InstallResult {
    /** Stage that failed; {@code null} when the whole operation succeeded. */
    public enum FailedStage { PREPARE, COMMIT, RUNTIME }

    private final boolean success;
    private final List<String> packages;
    private final String error;
    private final boolean requiresConfirmation;
    private final List<String> packagesToInstall;
    private final List<String> packagesToReplace;
    private final boolean installed;
    private final ModuleState activation;
    private final FailedStage failedStage;
    private final String moduleId;
    private final Throwable cause;

    public InstallResult(boolean success, List<String> packages, String error) {
        this(success, packages, error, false, List.of(), List.of(),
                success, success ? ModuleState.INSTALLED : null,
                success ? null : FailedStage.PREPARE, null, null);
    }

    public InstallResult(boolean success, List<String> packages, String error,
                         boolean requiresConfirmation, List<String> packagesToInstall,
                         List<String> packagesToReplace) {
        this(success, packages, error, requiresConfirmation, packagesToInstall,
                packagesToReplace, false, null, null, null, null);
    }

    public InstallResult(boolean success, List<String> packages, String error,
                         boolean requiresConfirmation, List<String> packagesToInstall,
                         List<String> packagesToReplace, boolean installed,
                         ModuleState activation, FailedStage failedStage,
                         String moduleId, Throwable cause) {
        this.success = success;
        this.packages = packages;
        this.error = error;
        this.requiresConfirmation = requiresConfirmation;
        this.packagesToInstall = packagesToInstall;
        this.packagesToReplace = packagesToReplace;
        this.installed = installed;
        this.activation = activation;
        this.failedStage = failedStage;
        this.moduleId = moduleId;
        this.cause = cause;
    }

    /** Builds the confirmation result for a resolution plan that needs a barrier. */
    public static InstallResult confirmation(List<String> packagesToInstall,
                                             List<String> packagesToReplace) {
        return new InstallResult(false, List.of(), null, true,
                packagesToInstall, packagesToReplace);
    }

    /** Builds a stage-2 commit failure. */
    public static InstallResult failedCommit(String message, Throwable cause) {
        return new InstallResult(false, List.of(), message, false, List.of(), List.of(),
                false, null, FailedStage.COMMIT, null, cause);
    }

    /** The files are installed but activation did not finish successfully. */
    public InstallResult withRuntimeFailure(ModuleState activation, String moduleId,
                                            String message, Throwable cause) {
        return new InstallResult(false, packages, message, requiresConfirmation,
                packagesToInstall, packagesToReplace, true, activation,
                FailedStage.RUNTIME, moduleId, cause);
    }

    /** The files and the requested activation both succeeded. */
    public InstallResult withActivation(ModuleState activation) {
        return new InstallResult(success, packages, error, requiresConfirmation,
                packagesToInstall, packagesToReplace, installed, activation,
                failedStage, moduleId, cause);
    }

    public boolean success() { return success; }
    public List<String> packages() { return packages; }
    public String error() { return error; }
    public boolean requiresConfirmation() { return requiresConfirmation; }
    public List<String> packagesToInstall() { return packagesToInstall; }
    public List<String> packagesToReplace() { return packagesToReplace; }
    /** @return {@code true} when stage 2 committed the files. */
    public boolean installed() { return installed; }
    /** @return persisted activation outcome, or {@code null} before stage 3. */
    public ModuleState activation() { return activation; }
    /** @return failing stage, or {@code null} on success. */
    public FailedStage failedStage() { return failedStage; }
    /** @return module that failed activation, or {@code null}. */
    public String moduleId() { return moduleId; }
    public Throwable cause() { return cause; }

    /** APT-style replacement question for command user interfaces. */
    public String confirmationMessage() {
        return "Deseas instalar estos paquetes?: "
                + packagesToInstall.stream().collect(Collectors.joining(", "))
                + "\n  Reemplazarán a: "
                + packagesToReplace.stream().collect(Collectors.joining(", "));
    }
}
