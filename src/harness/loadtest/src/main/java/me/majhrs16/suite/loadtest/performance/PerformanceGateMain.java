package me.majhrs16.suite.loadtest.performance;

import me.majhrs16.suite.api.message.Channel;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Direction;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageType;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.loadtest.HostFixture;
import me.majhrs16.suite.performance.regression.PerformanceBaselineStore;
import me.majhrs16.suite.performance.regression.PerformanceProbe;
import me.majhrs16.suite.performance.regression.PerformanceRegressionGate;
import me.majhrs16.suite.performance.regression.PerformanceRegressionPolicy;
import me.majhrs16.suite.performance.regression.PerformanceSnapshot;
import me.majhrs16.suite.performance.regression.RegressionReport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Executes a repeatable pipeline soak and compares p99 latency, throughput
 * and retained heap against a stored baseline.
 */
public final class PerformanceGateMain {

    private static final Path DEFAULT_BASELINE =
            Path.of("src/harness/loadtest/config/performance-baseline.properties");

    private PerformanceGateMain() {
    }

    public static void main(String[] args) throws Exception {
        int exitCode = run(args);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(String[] args) throws Exception {
        int iterations = 2_000;
        int warmup = 500;
        int rounds = 5;
        double maxRegression = PerformanceRegressionPolicy.DEFAULT_MAX_REGRESSION_RATIO;
        boolean updateBaseline = false;
        Path baselinePath = DEFAULT_BASELINE;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--help" -> {
                    printHelp();
                    return 0;
                }
                case "--update-baseline" -> updateBaseline = true;
                case "--baseline" -> baselinePath = Path.of(requireValue(args, ++i, arg));
                case "--iterations" -> iterations = Integer.parseInt(requireValue(args, ++i, arg));
                case "--warmup" -> warmup = Integer.parseInt(requireValue(args, ++i, arg));
                case "--rounds" -> rounds = Integer.parseInt(requireValue(args, ++i, arg));
                case "--max-regression" ->
                        maxRegression = Double.parseDouble(requireValue(args, ++i, arg));
                default -> throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }

        PerformanceRegressionPolicy policy = PerformanceRegressionPolicy.uniform(maxRegression);
        PerformanceProbe probe = new PerformanceProbe();
        PerformanceBaselineStore store = new PerformanceBaselineStore();

        Optional<PerformanceSnapshot> baseline = store.load(baselinePath);
        if (baseline.isEmpty() && !updateBaseline) {
            System.err.println("No existe baseline en " + baselinePath
                    + "; ejecuta con --update-baseline para crearla.");
            return 2;
        }

        Path configDir = Files.createTempDirectory("loadtest-performance-");
        PerformanceSnapshot current;
        try {
            createDefaultConfigs(configDir);
            Actor sender = new Actor(UUID.randomUUID(), "SoakSender",
                    Actor.ActorKind.PLAYER, Language.EN, null);
            Actor recipient = new Actor(UUID.randomUUID(), "SoakRecipient",
                    Actor.ActorKind.PLAYER, Language.ES, null);
            Message message = Message.builder()
                    .type(MessageType.CHAT)
                    .sender(sender)
                    .direction(Direction.specific(Channel.CHAT, recipient))
                    .channel("chat.global")
                    .text("Performance soak message with formatting and routing")
                    .translate(true)
                    .langSource(Language.EN)
                    .langTarget(Language.ES)
                    .build();

            PermissionChecker permissions = (actor, permission) -> true;
            PluginLogger logger = NoopLogger.INSTANCE;
            try (HostFixture.Pipeline pipeline =
                         HostFixture.bootstrap(configDir, permissions, null, logger)) {
                current = probe.measureStable(iteration -> pipeline.dispatch(message), warmup, iterations, rounds);
            }
        } finally {
            deleteRecursively(configDir);
        }

        printSnapshot("actual", current);
        if (updateBaseline) {
            store.save(baselinePath, current);
            System.out.println("Baseline actualizada en " + baselinePath);
            return 0;
        }

        RegressionReport report = PerformanceRegressionGate.defaults()
                .evaluate(baseline.orElseThrow(), current, policy);
        if (report.passed()) {
            System.out.printf(Locale.ROOT,
                    "OK: sin regresiones superiores al %.1f%%%n",
                    policy.maxP99RegressionRatio() * 100.0d);
            return 0;
        }
        report.alerts().forEach(System.err::println);
        return 1;
    }

    private static String requireValue(String[] args, int index, String option) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + option);
        }
        return args[index];
    }

    private static void printHelp() {
        System.out.println("""
                Uso: PerformanceGateMain [opciones]
                  --baseline <ruta>       Baseline a comparar
                  --iterations <n>        Iteraciones medidas por ronda (default 2000)
                  --rounds <n>            Rondas medidas; se usa la mediana (default 5)
                  --warmup <n>            Iteraciones de calentamiento (default 500)
                  --max-regression <r>    Ratio máximo, 0.10 = 10 % (default 0.10)
                  --update-baseline       Mide y guarda un baseline nuevo
                  --help                  Muestra esta ayuda
                """);
    }

    private static void printSnapshot(String label, PerformanceSnapshot snapshot) {
        System.out.printf(Locale.ROOT,
                "Performance soak [%s]: p99=%.2f us, throughput=%.2f ops/s, heap=%.2f MiB (%d bytes)%n",
                label,
                snapshot.p99Nanos() / 1_000.0d,
                snapshot.throughputOpsPerSecond(),
                snapshot.heapUsedBytes() / (1024.0d * 1024.0d),
                snapshot.heapUsedBytes());
    }

    private static void createDefaultConfigs(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("config/suite"));
        Files.createDirectories(dir.resolve("config/textformatter/channels"));
        Files.createDirectories(dir.resolve("config/chattranslator/translators"));

        Files.writeString(dir.resolve("config/suite/config.yml"), """
                quick-look: true
                general:
                  language: en
                iflow:
                  engine:
                    parallel: false
                sonido:
                  enabled: true
                chat:
                  claim-mode: cancel-event
                pipeline:
                  - route
                  - format
                  - sync
                config-version: 1.0
                """);

        Files.writeString(dir.resolve("config/textformatter/channels/chat.global.yml"), """
                name: chat.global
                permission: ""
                type: CHAT
                show-sender: true
                rate-limit-per-second: 0
                lang-source: auto
                lang-target: auto
                messages:
                  - "<green>%content%</green>"
                tooltips: []
                sounds: []
                config-version: 1.0
                """);

        Files.writeString(dir.resolve("config/chattranslator/translators/google.yml"), """
                provider: google
                active: true
                config-version: 1.0
                """);
    }

    private static void deleteRecursively(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Temporary directory cleanup must not mask benchmark failures.
                }
            });
        } catch (IOException ignored) {
            // Temporary directory cleanup must not mask benchmark failures.
        }
    }

    private enum NoopLogger implements PluginLogger {
        INSTANCE;

        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable throwable) { }
        @Override public void debug(String message, Object... args) { }
    }
}
