package me.majhrs16.suite.iflow.vm;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * Contract for ADR-040: the hardware blocks of iflow-32 do not import suite
 * runtime types. Router, host ABI and configuration adapters are the separate
 * integration layer.
 */
class VmCoreIsolationTest {

    private static final List<String> CORE_PACKAGES = List.of(
        "me/majhrs16/suite/iflow/vm/isa",
        "me/majhrs16/suite/iflow/vm/execution",
        "me/majhrs16/suite/iflow/vm/memory",
        "me/majhrs16/suite/iflow/vm/rom"
    );

    @Test
    void coreBlocksDoNotImportSuiteRuntimeTypes() throws IOException {
        Path sourceRoot = Path.of("src/main/java");
        List<String> violations = new ArrayList<>();
        for (String packagePath : CORE_PACKAGES) {
            Path directory = sourceRoot.resolve(packagePath);
            assertTrue(Files.isDirectory(directory), "missing core block " + directory);
            try (Stream<Path> paths = Files.walk(directory)) {
                for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                    List<String> lines = Files.readAllLines(file);
                    for (int index = 0; index < lines.size(); index++) {
                        String trimmed = lines.get(index).trim();
                        if (!trimmed.startsWith("import me.majhrs16.suite.")) {
                            continue;
                        }
                        if (!trimmed.startsWith("import me.majhrs16.suite.iflow.")) {
                            violations.add(sourceRoot.relativize(file) + ":"
                                    + (index + 1) + ": " + trimmed);
                        }
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "core VM blocks must use neutral ports, not suite runtime types:\n"
                        + String.join("\n", violations));
    }
}
