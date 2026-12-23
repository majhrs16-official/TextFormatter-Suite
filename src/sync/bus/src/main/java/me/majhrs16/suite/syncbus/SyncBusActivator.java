package me.majhrs16.suite.syncbus;

import me.majhrs16.suite.api.Capability;
import me.majhrs16.suite.api.ModuleDescriptor;
import me.majhrs16.suite.api.SemVer;
import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.pipeline.DeliverySummary;
import me.majhrs16.suite.api.pipeline.OutputOutcome;
import me.majhrs16.suite.api.pipeline.OutputPlan;
import me.majhrs16.suite.api.pipeline.PipelineStage;
import me.majhrs16.suite.api.pipeline.PipelineStatus;
import me.majhrs16.suite.api.runtime.EventBus;
import me.majhrs16.suite.api.runtime.ModuleActivatedEvent;
import me.majhrs16.suite.api.runtime.ModuleActivator;
import me.majhrs16.suite.api.runtime.ModuleContext;
import me.majhrs16.suite.api.runtime.ModuleDeactivatedEvent;
import me.majhrs16.suite.api.runtime.ServiceRegistry;
import me.majhrs16.suite.api.spi.DispatchOutcome;
import me.majhrs16.suite.api.spi.MessageDispatch;
import me.majhrs16.suite.api.spi.SyncBus;
import me.majhrs16.suite.api.spi.SyncListener;
import me.majhrs16.suite.api.spi.SyncConnector;
import me.majhrs16.suite.api.sync.ActionAudit;
import me.majhrs16.suite.api.sync.ProgramGrantStore;
import me.majhrs16.suite.api.sync.SyncResult;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Runtime activator of the {@code sync-bus} package.
 *
 * <p>Creates the bus, publishes it in the service registry and starts it.
 * Sink packages publish their {@link me.majhrs16.suite.api.spi.SyncConnector}
 * services instead of looking up the bus; the activator indexes those services
 * at start and refreshes the index on
 * {@link ModuleActivatedEvent}/{@link ModuleDeactivatedEvent}, mirroring the
 * iFlow hub. A sink installed later therefore becomes active without
 * restarting the host, and a sink package no longer requires the bus to
 * activate.</p>
 */
public final class SyncBusActivator implements ModuleActivator {

    private DefaultSyncBus bus;
    private EventBus.Subscription activatedSubscription;
    private EventBus.Subscription deactivatedSubscription;

    @Override
    public ModuleDescriptor descriptor() {
        return ModuleDescriptor.builder("sync-bus")
                .version(SemVer.of(1, 0, 0))
                .contractVersion(SemVer.of(1, 0, 0))
                .jvmRange(17, 0)
                .provide(Capability.of("sync-bus", SemVer.of(1, 0, 0)))
                .provide(Capability.of("stage:sync", SemVer.of(1, 0, 0)))
                .build();
    }

    @Override
    public void start(ModuleContext context) throws Exception {
        ServiceRegistry registry = context.services();
        EventBus eventBus = context.events();
        DefaultSyncBus created = new DefaultSyncBus(
                context.logger(),
                () -> registry.find(ProgramGrantStore.class).orElse(null),
                () -> registry.find(ActionAudit.class).orElse(null));
        created.setInboundListener(new SyncListener() {
            @Override
            public SyncResult onMessage(SyncConnector sink, Message message) {
                MessageDispatch dispatch = registry.find(MessageDispatch.class).orElse(null);
                if (dispatch == null) {
                    return new SyncResult.HostFailure(
                            "message pipeline is unavailable; inbound message was not accepted");
                }
                try {
                    return ingressResult(dispatch.dispatchAndReport(message),
                            localBackends(created));
                } catch (RuntimeException failure) {
                    String detail = failure.getMessage();
                    return new SyncResult.HostFailure(
                            "message pipeline failed: " + (detail == null || detail.isBlank()
                                    ? failure.getClass().getSimpleName() : detail));
                }
            }

            @Override
            public void onDisconnect(SyncConnector sink, String reason) {
                context.logger().warn("Sync bus: sink '" + sink.name()
                        + "' disconnected: " + reason);
            }
        });
        EventBus.Subscription activated = null;
        EventBus.Subscription deactivated = null;
        try {
            registry.register(SyncBus.class, created);
            registry.register(PipelineStage.class, new SyncStage(created));
            activated = eventBus.subscribe(ModuleActivatedEvent.class,
                    event -> created.discoverSinks(registry));
            deactivated = eventBus.subscribe(ModuleDeactivatedEvent.class,
                    event -> created.discoverSinks(registry));
            context.resources().track(created::stop);
            context.resources().track(activated);
            context.resources().track(deactivated);
            created.start();
            created.discoverSinks(registry);
        } catch (Exception failure) {
            if (activated != null) {
                activated.close();
            }
            if (deactivated != null) {
                deactivated.close();
            }
            created.stop();
            throw failure;
        }
        this.bus = created;
        this.activatedSubscription = activated;
        this.deactivatedSubscription = deactivated;
        context.logger().info("Sync bus ready");
    }

    @Override
    public void stop() {
        if (activatedSubscription != null) {
            activatedSubscription.close();
            activatedSubscription = null;
        }
        if (deactivatedSubscription != null) {
            deactivatedSubscription.close();
            deactivatedSubscription = null;
        }
        if (bus != null) {
            bus.stop();
            bus = null;
        }
    }

    /**
     * Maps an engine report to the explicit ingress ACK/NACK contract.
     *
     * @param outcome dispatch report, or {@code null} when no report exists
     * @return {@code Ok} only for READY with no failures/discards and an
     *         explicit successful local delivery outcome
     */
    static SyncResult ingressResult(DispatchOutcome outcome) {
        return ingressResult(outcome, null);
    }

    static SyncResult ingressResult(DispatchOutcome outcome, Set<String> localBackends) {
        if (outcome == null) {
            return new SyncResult.HostFailure(
                    "pipeline returned no dispatch report");
        }
        if (outcome.status() != PipelineStatus.READY) {
            return new SyncResult.HostFailure(
                    "pipeline is not ready: " + outcome.status());
        }
        if (outcome.failed() != 0 || outcome.discarded() != 0) {
            return new SyncResult.HostFailure(
                    "pipeline reported failed=" + outcome.failed()
                            + " discarded=" + outcome.discarded());
        }
        List<OutputOutcome> outputs = outcome.outputs();
        boolean localOk = outputs.stream()
                .anyMatch(output -> successfulLocalOutcome(output, localBackends));
        if (!localOk) {
            return new SyncResult.HostFailure(
                    "no successful local delivery outcome; ingress is not acknowledged");
        }
        return new SyncResult.Ok(outcome);
    }

    private static Set<String> localBackends(DefaultSyncBus bus) {
        return bus.sinks().stream()
                .filter(SyncConnector::localDelivery)
                .map(SyncConnector::name)
                .collect(Collectors.toSet());
    }

    private static boolean successfulLocalOutcome(OutputOutcome output,
                                                  Set<String> localBackends) {
        if (!output.isOk() || !(output.result() instanceof SyncResult.Ok ok)) {
            return false;
        }
        if (localBackends != null
                && !localBackends.contains(OutputPlan.backend(output.target()))) {
            return false;
        }
        if (!(ok.value() instanceof DeliverySummary summary)) {
            return false;
        }
        return summary.failed() == 0 && summary.discarded() == 0;
    }
}
