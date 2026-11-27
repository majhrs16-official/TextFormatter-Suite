package me.majhrs16.suite.iflow.hub;

import me.majhrs16.suite.api.channel.ChannelRegistry;
import me.majhrs16.suite.api.iflow.IflowHub;
import me.majhrs16.suite.api.iflow.PermissionChecker;
import me.majhrs16.suite.api.iflow.PolicyTarget;
import me.majhrs16.suite.api.iflow.RouteDecision;
import me.majhrs16.suite.api.iflow.RouteOutcome;
import me.majhrs16.suite.api.iflow.Router;
import me.majhrs16.suite.api.message.Actor;
import me.majhrs16.suite.api.message.Language;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.pipeline.OutputPlan;
import me.majhrs16.suite.api.pipeline.ParallelMode;
import me.majhrs16.suite.api.pipeline.PipelineContext;
import me.majhrs16.suite.api.pipeline.PipelineMessage;
import me.majhrs16.suite.api.pipeline.PipelineScope;
import me.majhrs16.suite.api.pipeline.PipelineServices;
import me.majhrs16.suite.api.pipeline.PipelineSettings;
import me.majhrs16.suite.api.pipeline.PipelineTrace;
import me.majhrs16.suite.api.pipeline.StageResult;
import me.majhrs16.suite.api.pipeline.StageTrace;
import me.majhrs16.suite.api.spi.ActorDirectory;
import me.majhrs16.suite.api.spi.PluginLogger;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RouteStageTest {

    private static final Actor STEVE = new Actor(
            UUID.fromString("11111111-1111-1111-1111-111111111111"), "Steve",
            Actor.ActorKind.PLAYER, Language.EN, null);

    @Test
    void emissionRateLimitDropsTheWholeEmission() {
        FakeRouter router = new FakeRouter();
        router.rateLimited = true;
        router.waitNanos = 250_000_000L;

        StageResult result = new RouteStage(router).beforeMessage(
                PipelineMessage.of(message()), context());

        assertEquals(StageResult.Kind.DROP, result.kind());
        assertEquals("rate limit exceeded: 250ms", result.detail());
    }

    @Test
    void recipientDecisionAndTransformedMessageContinue() {
        FakeRouter router = new FakeRouter();
        Message transformed = message().withText("rewritten");
        router.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.LOG, null, 0, STEVE, null), transformed);

        StageResult result = new RouteStage(router).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE), context());

        assertEquals(StageResult.Kind.CONTINUE, result.kind());
        assertEquals(PolicyTarget.LOG, result.message().decision().target());
        assertEquals("rewritten", result.message().message().text());
    }

    @Test
    void channelRedirectReroutesOnceOnTheNewChannel() {
        FakeRouter router = new FakeRouter();
        router.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.CHANNEL_REDIRECT, "legacy", 0, STEVE, null, "staff"),
                message());
        router.second = RouteOutcome.of(
                new RouteDecision(PolicyTarget.LOG, null, 0, STEVE, null),
                message().withChannel("staff"));

        StageResult result = new RouteStage(router).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE), context());

        assertEquals(StageResult.Kind.CONTINUE, result.kind());
        assertEquals(PolicyTarget.LOG, result.message().decision().target());
        assertEquals(List.of("chat", "staff"), router.routedChannels);
        assertEquals("staff", result.message().message().channel());
    }

    @Test
    void channelMutationReroutesOnceOnTheNewChannel() {
        FakeRouter router = new FakeRouter();
        router.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.LOG, null, 0, STEVE, null),
                message().withChannel("staff"));
        router.second = RouteOutcome.of(
                new RouteDecision(PolicyTarget.LOG, null, 0, STEVE, null),
                message().withChannel("staff"));

        StageResult result = new RouteStage(router).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE), context());

        assertEquals(StageResult.Kind.CONTINUE, result.kind());
        assertEquals(PolicyTarget.LOG, result.message().decision().target());
        assertEquals(List.of("chat", "staff"), router.routedChannels);
        assertEquals(List.of(STEVE, STEVE), router.routedRecipients,
                "the secondary pass keeps the original recipient");
        assertEquals("staff", result.message().message().channel());
    }

    @Test
    void secondChannelMutationIsADecisionConflict() {
        FakeRouter router = new FakeRouter();
        router.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.LOG, null, 0, STEVE, null),
                message().withChannel("staff"));
        router.second = RouteOutcome.of(
                new RouteDecision(PolicyTarget.LOG, null, 0, STEVE, null),
                message().withChannel("other"));

        StageResult result = new RouteStage(router).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE), context());

        assertEquals(StageResult.Kind.REJECT, result.kind());
        assertEquals("DECISION_CONFLICT", result.detail());
    }

    @Test
    void dropDecisionTerminatesTheUnitAndIsTracedAsDrop() {
        FakeRouter router = new FakeRouter();
        router.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.DROP, "blocked", 0, STEVE, null), message());

        StageResult result = new RouteStage(router).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE), context());

        assertEquals(StageResult.Kind.DROP, result.kind());
        assertEquals("DROP (blocked)", result.detail());
    }

    @Test
    void rejectDecisionTerminatesTheUnitAndIsTracedAsReject() {
        FakeRouter router = new FakeRouter();
        router.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.REJECT, "denied", 0, STEVE, null), message());

        StageResult result = new RouteStage(router).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE), context());

        assertEquals(StageResult.Kind.REJECT, result.kind());
        assertEquals("REJECT (denied)", result.detail());
    }

    @Test
    void secondChannelRedirectIsADecisionConflict() {
        FakeRouter router = new FakeRouter();
        router.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.CHANNEL_REDIRECT, "legacy", 0, STEVE, null, "staff"),
                message());
        router.second = RouteOutcome.of(
                new RouteDecision(PolicyTarget.CHANNEL_REDIRECT, "again", 0, STEVE, null, "other"),
                message());

        StageResult result = new RouteStage(router).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE), context());

        assertEquals(StageResult.Kind.REJECT, result.kind());
        assertEquals("DECISION_CONFLICT", result.detail());
    }

    @Test
    void missingRecipientIsAnExplicitError() {
        StageResult result = new RouteStage(new FakeRouter()).perRecipient(
                PipelineMessage.of(message()), context());

        assertEquals(StageResult.Kind.ERROR, result.kind());
        assertEquals("route requires a recipient", result.detail());
    }

    @Test
    void namedBackendTargetRoutesWithThatBackend() {
        FakeRouter hub = new FakeRouter();
        FakeRouter named = new FakeRouter();
        named.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.LOG, null, 0, STEVE, null), message());
        hub.named.put("iflow-16", named);

        StageResult result = new RouteStage(hub).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE),
                context(OutputPlan.of(List.of("sync.iflow-16"), ParallelMode.INHERIT)));

        assertEquals(StageResult.Kind.CONTINUE, result.kind());
        assertEquals(List.of("chat"), named.routedChannels);
        assertEquals(List.of(), hub.routedChannels);
    }

    @Test
    void targetOwnedByAnotherStageIsIgnored() {
        FakeRouter hub = new FakeRouter();
        hub.first = RouteOutcome.of(
                new RouteDecision(PolicyTarget.LOG, null, 0, STEVE, null), message());

        StageResult result = new RouteStage(hub).perRecipient(
                PipelineMessage.of(message()).withRecipient(STEVE),
                context(OutputPlan.of(List.of("sync.gtranslate"), ParallelMode.INHERIT)));

        assertEquals(StageResult.Kind.CONTINUE, result.kind());
        assertEquals(List.of("chat"), hub.routedChannels,
                "a backend owned by format must not change the route backend");
    }

    @Test
    void unavailableBackendIsAnExplicitError() {
        FakeRouter hub = new FakeRouter();
        hub.named.put("iflow-16", null);

        StageResult result = new RouteStage(hub).beforeMessage(
                PipelineMessage.of(message()),
                context(OutputPlan.of(List.of("sync.iflow-16"), ParallelMode.INHERIT)));

        assertEquals(StageResult.Kind.ERROR, result.kind());
        assertEquals("iFlow backend 'iflow-16' is unavailable", result.detail());
    }

    @Test
    void twoOwnedTargetsAreAConflict() {
        FakeRouter hub = new FakeRouter();
        hub.named.put("iflow-16", new FakeRouter());
        hub.named.put("iflow-firewall", new FakeRouter());

        StageResult result = new RouteStage(hub).beforeMessage(
                PipelineMessage.of(message()),
                context(OutputPlan.of(
                        List.of("sync.iflow-16", "sync.iflow-firewall"),
                        ParallelMode.INHERIT)));

        assertEquals(StageResult.Kind.ERROR, result.kind());
        assertEquals("CONFLICT: multiple iFlow output targets", result.detail());
    }

    @Test
    void rateLimitUsesTheNamedBackend() {
        FakeRouter hub = new FakeRouter();
        FakeRouter named = new FakeRouter();
        named.rateLimited = true;
        named.waitNanos = 250_000_000L;
        hub.named.put("iflow-16", named);

        StageResult result = new RouteStage(hub).beforeMessage(
                PipelineMessage.of(message()),
                context(OutputPlan.of(List.of("sync.iflow-16"), ParallelMode.INHERIT)));

        assertEquals(StageResult.Kind.DROP, result.kind());
        assertEquals("rate limit exceeded: 250ms", result.detail());
    }

    @Test
    void ownsOnlyAvailableIflowBackends() {
        FakeRouter hub = new FakeRouter();
        hub.named.put("iflow-16", new FakeRouter());
        RouteStage stage = new RouteStage(hub);

        assertTrue(stage.ownsOutput("iflow-16"));
        assertFalse(stage.ownsOutput("iflow-wasm"));
        assertFalse(stage.ownsOutput("gtranslate"));
        assertFalse(stage.ownsOutput(null));
    }

    private static Message message() {
        return Message.builder().text("hello").channel("chat").build();
    }

    private static PipelineContext context() {
        return context(OutputPlan.inherit());
    }

    private static PipelineContext context(OutputPlan outputs) {
        return new Context(outputs);
    }

    private static final class FakeRouter implements IflowHub {
        private boolean rateLimited;
        private long waitNanos;
        private RouteOutcome first;
        private RouteOutcome second;
        private final List<String> routedChannels = new ArrayList<>();
        private final List<Actor> routedRecipients = new ArrayList<>();
        private final Map<String, Router> named = new LinkedHashMap<>();

        @Override
        public RouteOutcome route(Message message, Actor recipient) {
            routedChannels.add(message.channel());
            routedRecipients.add(recipient);
            return routedChannels.size() == 1 ? first : second;
        }

        @Override public Router router() { return this; }
        @Override public Router router(String backend) { return named.get(backend); }
        @Override public String activeBackend() { return "fake"; }
        @Override public List<String> availableBackends() { return List.copyOf(named.keySet()); }
        @Override public boolean reload() { return true; }
        @Override public boolean hasPermission(Actor actor, String permission) { return true; }
        @Override public boolean checkEmissionRateLimit(Message message) { return !rateLimited; }
        @Override public long nanosUntilNextRateLimitWindow(Message message) { return waitNanos; }
    }

    private static final class Context implements PipelineContext {
        private final OutputPlan outputs;

        private Context(OutputPlan outputs) {
            this.outputs = outputs;
        }

        @Override public String messageId() { return "test"; }
        @Override public PipelineScope scope() { return PipelineScope.RECIPIENT; }
        @Override public Optional<ChannelRegistry> channels() { return Optional.empty(); }
        @Override public ActorDirectory actors() { return EmptyActors.INSTANCE; }
        @Override public PermissionChecker permissions() { return PermissionChecker.ALLOW_ALL; }
        @Override public PipelineSettings settings() {
            return new PipelineSettings(Language.EN, false, false);
        }
        @Override public PipelineServices services() { return EmptyServices.INSTANCE; }
        @Override public OutputPlan outputs() { return outputs; }
        @Override public PluginLogger logger() { return NoopLogger.INSTANCE; }
        @Override public PipelineTrace trace() { return EmptyTrace.INSTANCE; }
        @Override public long planVersion() { return 1L; }
    }

    private enum EmptyActors implements ActorDirectory {
        INSTANCE;

        @Override public List<Actor> onlinePlayers() { return List.of(); }
        @Override public Optional<Actor> byUuid(UUID uuid) { return Optional.empty(); }
        @Override public Optional<Actor> byName(String name) { return Optional.empty(); }
        @Override public Actor console() { return Actor.console("Server", Language.EN); }
    }

    private enum EmptyServices implements PipelineServices {
        INSTANCE;

        @Override public <T> Optional<T> find(Class<T> type) { return Optional.empty(); }
        @Override public <T> List<T> findAll(Class<T> type) { return List.of(); }
    }

    private enum EmptyTrace implements PipelineTrace {
        INSTANCE;

        @Override public void record(StageTrace entry) { }
        @Override public List<StageTrace> entries() { return List.of(); }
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
