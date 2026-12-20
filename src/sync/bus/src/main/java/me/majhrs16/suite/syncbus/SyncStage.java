package me.majhrs16.suite.syncbus;

import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.message.MessageOrigin;
import me.majhrs16.suite.api.pipeline.DeliveryEnvelope;
import me.majhrs16.suite.api.pipeline.DeliverySummary;
import me.majhrs16.suite.api.pipeline.OutputOutcome;
import me.majhrs16.suite.api.pipeline.OutputPlan;
import me.majhrs16.suite.api.pipeline.PipelineContext;
import me.majhrs16.suite.api.pipeline.PipelineMessage;
import me.majhrs16.suite.api.pipeline.PipelineScope;
import me.majhrs16.suite.api.pipeline.PipelineStage;
import me.majhrs16.suite.api.pipeline.StageResult;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.spi.SyncSink;
import me.majhrs16.suite.api.sync.SyncResult;
import me.majhrs16.suite.api.sync.SyncSurface;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Terminal {@code sync} stage: fans the delivered message out to sync sinks.
 *
 * <p>It runs once per emission, in {@link PipelineScope#MESSAGE_POST}, after
 * the platform deliveries. The stage owns the sink backends; the bus discovers
 * and starts the sinks, so the stage never enumerates or orders them. A
 * declared {@link OutputPlan} limits the fan-out to the {@code sync.<backend>}
 * targets this stage owns, in declaration order, and reports one
 * {@link OutputOutcome} per target; an inherited plan keeps the existing
 * broadcast-to-all behaviour.</p>
 *
 * <p>An inbound message with an {@link MessageOrigin} follows the anti-echo
 * path: the origin sink is excluded from every effective target list, the local
 * platform backend is forced even when the declared outputs do not mention it,
 * and delivery always uses {@link SyncBus#deliverTo(List,
 * DeliveryEnvelope, me.majhrs16.suite.api.pipeline.ParallelMode)} with an
 * explicit non-empty list. A missing local backend, an empty effective list or
 * a failed local outcome is an explicit error; a partial external fan-out never
 * fabricates local success.</p>
 *
 * <p>The stage does not alter the message. A sink failure is the bus's
 * responsibility, is exposed in the aggregate result and never stops the rest
 * of the pipeline.</p>
 */
public final class SyncStage implements PipelineStage {

    /** Contract id of the terminal stage. */
    public static final String ID = "sync";

    private final SyncBus bus;

    public SyncStage(SyncBus bus) {
        this.bus = Objects.requireNonNull(bus, "bus");
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public Set<PipelineScope> scopes() {
        return Set.of(PipelineScope.MESSAGE_POST);
    }

    @Override
    public boolean ownsOutput(String backend) {
        return backend != null && bus.sinkNames().contains(backend);
    }

    @Override
    public StageResult afterMessage(PipelineMessage message, PipelineContext context) {
        DeliveryEnvelope envelope = new DeliveryEnvelope(
                message.message(), message.deliveries());
        OutputPlan outputs = context.outputs();
        MessageOrigin origin = message.message().origin();
        if (origin != null) {
            return afterOriginMessage(message, context, envelope, outputs, origin);
        }
        if (!outputs.declared()) {
            List<SyncResult> results = bus.deliver(envelope);
            List<SyncSurface> surfaces = List.copyOf(bus.surfaces());
            List<OutputOutcome> inherited = new ArrayList<>(results.size());
            boolean any = false;
            for (int index = 0; index < results.size(); index++) {
                String target = index < surfaces.size()
                        ? OutputPlan.NAMESPACE + "." + surfaces.get(index).backend()
                        : OutputPlan.NAMESPACE;
                SyncResult result = results.get(index);
                inherited.add(new OutputOutcome(target, result));
                any |= result.isOk();
            }
            if (!any) {
                context.logger().debug("sync stage: no backend delivered the envelope");
            }
            return StageResult.continueWith(message, inherited);
        }

        List<String> targets = syncTargets(outputs.targets()).stream()
                .filter(target -> ownsOutput(OutputPlan.backend(target)))
                .toList();
        if (targets.isEmpty()) {
            return StageResult.notApplicable(message);
        }
        List<String> backends = syncBackends(targets);
        List<SyncResult> results = bus.deliverTo(
                backends, envelope, outputs.parallel());

        List<OutputOutcome> outcomes = new ArrayList<>(targets.size());
        boolean any = false;
        for (int index = 0; index < targets.size(); index++) {
            SyncResult result = index < results.size()
                    ? results.get(index)
                    : new SyncResult.HostFailure(
                            "sync bus returned no result for target '" + targets.get(index) + "'");
            outcomes.add(new OutputOutcome(targets.get(index), result));
            if (result.isOk()) {
                any = true;
            } else {
                context.logger().debug("sync target '" + targets.get(index)
                        + "' did not deliver the message: " + result);
            }
        }
        return any
                ? StageResult.continueWith(message, outcomes)
                : StageResult.notApplicable(message, outcomes);
    }

    private StageResult afterOriginMessage(PipelineMessage message,
                                           PipelineContext context,
                                           DeliveryEnvelope envelope,
                                           OutputPlan outputs,
                                           MessageOrigin origin) {
        List<String> registered = registeredBackends();
        Set<String> localNames = localBackends();
        String originBackend = origin.sinkBackend();

        List<String> forcedLocal = registered.stream()
                .filter(localNames::contains)
                .filter(backend -> !backend.equals(originBackend))
                .toList();
        if (forcedLocal.isEmpty()) {
            String detail = "NO_LOCAL_BACKEND";
            context.logger().debug("sync stage: inbound message from '" + originBackend
                    + "' cannot be delivered: " + detail);
            return StageResult.error(message, detail);
        }

        boolean suppressed = false;
        List<String> normalTargets = new ArrayList<>();
        if (outputs.declared()) {
            for (String target : syncTargets(outputs.targets())) {
                String backend = OutputPlan.backend(target);
                if (!ownsOutput(backend)) {
                    continue;
                }
                if (backend.equals(originBackend)) {
                    suppressed = true;
                    continue;
                }
                if (!normalTargets.contains(backend)) {
                    normalTargets.add(backend);
                }
            }
        } else {
            for (String backend : registered) {
                if (backend.equals(originBackend)) {
                    suppressed = true;
                    continue;
                }
                if (!normalTargets.contains(backend)) {
                    normalTargets.add(backend);
                }
            }
        }

        LinkedHashSet<String> effectiveSet = new LinkedHashSet<>(forcedLocal);
        effectiveSet.addAll(normalTargets);
        List<String> effective = effectiveSet.stream()
                .filter(backend -> !backend.equals(originBackend))
                .toList();
        if (effective.isEmpty()) {
            context.logger().debug("sync stage: empty effective destination list for origin '"
                    + originBackend + "'");
            return StageResult.error(message, "NO_LOCAL_BACKEND");
        }

        List<SyncResult> results = bus.deliverTo(effective, envelope, outputs.parallel());
        List<OutputOutcome> outcomes = new ArrayList<>(effective.size());
        boolean localOk = false;
        boolean localFailed = false;
        for (int index = 0; index < effective.size(); index++) {
            String backend = effective.get(index);
            SyncResult result = index < results.size()
                    ? results.get(index)
                    : new SyncResult.HostFailure(
                            "sync bus returned no result for target 'sync." + backend + "'");
            if (result == null) {
                result = new SyncResult.HostFailure(
                        "sync bus returned null for target 'sync." + backend + "'");
            }
            outcomes.add(new OutputOutcome(OutputPlan.NAMESPACE + "." + backend, result));
            if (localNames.contains(backend)) {
                if (isSuccessfulLocal(result)) {
                    localOk = true;
                } else {
                    localFailed = true;
                }
            } else if (!result.isOk()) {
                context.logger().debug("sync egress target '" + backend
                        + "' did not deliver the message: " + result);
            }
        }

        if (localFailed || !localOk) {
            context.logger().debug("sync stage: local delivery failed or missing for origin '"
                    + originBackend + "'");
            return new StageResult(StageResult.Kind.ERROR, message,
                    "DELIVERY_FAILED", outcomes);
        }
        String detail = suppressed ? "origin-backend-suppressed" : null;
        return new StageResult(StageResult.Kind.CONTINUE, message, detail, outcomes);
    }

    private static boolean isSuccessfulLocal(SyncResult result) {
        if (!(result instanceof SyncResult.Ok ok)) {
            return false;
        }
        if (ok.value() instanceof DeliverySummary summary) {
            return summary.failed() == 0 && summary.discarded() == 0;
        }
        return true;
    }

    private List<String> registeredBackends() {
        return bus.surfaces().stream()
                .map(SyncSurface::backend)
                .distinct()
                .toList();
    }

    private Set<String> localBackends() {
        Set<String> local = new LinkedHashSet<>();
        for (SyncSink sink : bus.sinks()) {
            if (sink.localDelivery()) {
                local.add(sink.name());
            }
        }
        return local;
    }

    /** @return declared {@code sync.<backend>} targets, in order */
    static List<String> syncTargets(List<String> targets) {
        return targets.stream()
                .filter(target -> target.startsWith(OutputPlan.NAMESPACE + "."))
                .toList();
    }

    /** @return backend names named by {@code sync.<backend>} targets, in order */
    static List<String> syncBackends(List<String> targets) {
        return syncTargets(targets).stream()
                .map(OutputPlan::backend)
                .filter(backend -> !backend.isBlank())
                .toList();
    }
}
