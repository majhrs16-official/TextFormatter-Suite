package me.majhrs16.suite.syncbus;

import me.majhrs16.suite.api.pipeline.DeliverySummary;
import me.majhrs16.suite.api.pipeline.OutputOutcome;
import me.majhrs16.suite.api.pipeline.PipelineStatus;
import me.majhrs16.suite.api.spi.DispatchOutcome;
import me.majhrs16.suite.api.sync.SyncResult;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyncBusActivatorIngressTest {

    private static final Set<String> LOCAL = Set.of("bukkit");

    @Test
    void readyWithSuccessfulLocalOutcomeAcknowledges() {
        DispatchOutcome outcome = outcome(PipelineStatus.READY, 0, 0,
                List.of(local(new DeliverySummary(1, 0, 0, 0, 0, 0))));

        assertTrue(SyncBusActivator.ingressResult(outcome, LOCAL).isOk());
    }

    @Test
    void queueAcceptanceCountsAsLocalAcceptance() {
        DispatchOutcome outcome = outcome(PipelineStatus.READY, 0, 0,
                List.of(local(new DeliverySummary(0, 0, 0, 0, 1, 0))));

        assertTrue(SyncBusActivator.ingressResult(outcome, LOCAL).isOk());
    }

    @Test
    void externalFailureDoesNotInvalidateAnOkLocalOutcome() {
        DispatchOutcome outcome = outcome(PipelineStatus.READY, 0, 0,
                List.of(local(new DeliverySummary(1, 0, 0, 0, 0, 0)),
                        new OutputOutcome("sync.discord", new SyncResult.HostFailure("down"))));

        assertTrue(SyncBusActivator.ingressResult(outcome, LOCAL).isOk());
    }

    @Test
    void missingLocalOutcomeIsNackedEvenIfAnotherSinkReportsSummary() {
        DispatchOutcome outcome = outcome(PipelineStatus.READY, 0, 0,
                List.of(new OutputOutcome("sync.discord",
                        new SyncResult.Ok(new DeliverySummary(1, 0, 0, 0, 0, 0)))));

        assertFalse(SyncBusActivator.ingressResult(outcome, LOCAL).isOk());
    }

    @Test
    void failedCounterNacks() {
        DispatchOutcome outcome = outcome(PipelineStatus.READY, 1, 0,
                List.of(local(new DeliverySummary(0, 0, 0, 1, 0, 0))));

        assertFalse(SyncBusActivator.ingressResult(outcome, LOCAL).isOk());
    }

    @Test
    void discardedLocalUnitNacks() {
        DispatchOutcome outcome = outcome(PipelineStatus.READY, 0, 0,
                List.of(local(new DeliverySummary(0, 0, 0, 0, 0, 1))));

        assertFalse(SyncBusActivator.ingressResult(outcome, LOCAL).isOk());
    }

    @Test
    void discardedCounterNacksEvenWithLocalOk() {
        DispatchOutcome outcome = outcome(PipelineStatus.READY, 0, 1,
                List.of(local(new DeliverySummary(1, 0, 0, 0, 0, 0))));

        assertFalse(SyncBusActivator.ingressResult(outcome, LOCAL).isOk());
    }

    @Test
    void nonReadyPipelineNacks() {
        DispatchOutcome outcome = outcome(PipelineStatus.NO_PIPELINE, 0, 0,
                List.of(local(new DeliverySummary(1, 0, 0, 0, 0, 0))));

        assertFalse(SyncBusActivator.ingressResult(outcome, LOCAL).isOk());
    }

    @Test
    void nullOutcomeNacks() {
        assertFalse(SyncBusActivator.ingressResult(null, LOCAL).isOk());
    }

    private static DispatchOutcome outcome(PipelineStatus status, int failed, int discarded,
                                           List<OutputOutcome> outputs) {
        return new DispatchOutcome(status, 1, 1, 0, 0, failed, 0, discarded, outputs);
    }

    private static OutputOutcome local(DeliverySummary summary) {
        return new OutputOutcome("sync.bukkit", new SyncResult.Ok(summary));
    }
}
