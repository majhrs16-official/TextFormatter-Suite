package me.majhrs16.suite.syncvelocity;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VelocityCoreStateTest {

    private static final UUID MESSAGE_ID =
        UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID RESULT_ID =
        UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void dedupKeysDistinguishWorldsAndAbsentWorld() {
        VelocityKeys.BackendDedupKey absent =
            new VelocityKeys.BackendDedupKey("survival", MESSAGE_ID, null);
        VelocityKeys.BackendDedupKey overworld =
            new VelocityKeys.BackendDedupKey("survival", MESSAGE_ID, "world");
        VelocityKeys.BackendDedupKey nether =
            new VelocityKeys.BackendDedupKey("survival", MESSAGE_ID, "world_nether");
        assertNotEquals(absent, overworld);
        assertNotEquals(overworld, nether);
        assertEquals(3, java.util.Set.of(absent, overworld, nether).size());

        VelocityKeys.DeliveryKey deliveryA = new VelocityKeys.DeliveryKey(
            "survival", MESSAGE_ID, "creative", "world");
        VelocityKeys.DeliveryKey deliveryB = new VelocityKeys.DeliveryKey(
            "survival", MESSAGE_ID, "creative", "world_nether");
        assertNotEquals(deliveryA, deliveryB);
    }

    @Test
    void dedupStoreNeverEvictsLiveEntriesAndPrunesExpired() throws Exception {
        AtomicLong clock = new AtomicLong(0L);
        VelocityDedupStore<String, String> store =
            new VelocityDedupStore<>(2, 1_000L, clock::get);
        store.put("a", "1");
        store.put("b", "2");
        VelocityDedupStore.FullException full = assertThrows(
            VelocityDedupStore.FullException.class, () -> store.put("c", "3"));
        assertTrue(full.getMessage().contains("full"));
        assertEquals("1", store.getOrCreate("a", () -> "other"));
        clock.set(999L);
        assertThrows(VelocityDedupStore.FullException.class, () -> store.put("c", "3"));
        clock.set(1_000L);
        store.put("c", "3");
        assertEquals(1, store.size());
        assertEquals("3", store.find("c").orElseThrow());
        store.close();
        assertTrue(store.find("c").isEmpty());
    }

    @Test
    void retryPolicyValidatesAndAppliesBoundedExponentialJitter() {
        VelocityRetryPolicy policy =
            new VelocityRetryPolicy(30_000L, 6, 250L, 4_000L, 2.0);
        assertEquals(250L, policy.delayMillis(1, 0.5));
        assertEquals(500L, policy.delayMillis(2, 0.5));
        assertEquals(1_000L, policy.delayMillis(3, 0.5));
        assertEquals(2_000L, policy.delayMillis(4, 0.5));
        assertEquals(4_000L, policy.delayMillis(5, 0.5));
        assertEquals(4_000L, policy.delayMillis(20, 0.5));
        assertTrue(policy.delayMillis(1, 0.0) >= 200L);
        assertTrue(policy.delayMillis(1, 1.0) <= 300L);
        assertTrue(policy.delayMillis(20, 1.0) <= 4_000L);
        assertThrows(IllegalArgumentException.class,
            () -> new VelocityRetryPolicy(0L, 6, 250L, 4_000L, 2.0));
        assertThrows(IllegalArgumentException.class,
            () -> new VelocityRetryPolicy(1_000L, 0, 250L, 4_000L, 2.0));
        assertThrows(IllegalArgumentException.class,
            () -> new VelocityRetryPolicy(1_000L, 1, 500L, 400L, 2.0));
        assertThrows(IllegalArgumentException.class,
            () -> new VelocityRetryPolicy(1_000L, 1, 250L, 400L, 0.5));
    }

    @Test
    void lostAckRetriesRespectMaxAttemptsAndWindow() {
        VelocityRetryPolicy policy =
            new VelocityRetryPolicy(1_000L, 3, 100L, 1_000L, 2.0);
        VelocityRetryTracker tracker = new VelocityRetryTracker(policy, false);
        tracker.onAttempt(0L, 0.5);
        assertEquals(1, tracker.attempts());
        assertFalse(tracker.retryDue(99L));
        assertTrue(tracker.retryDue(100L));
        tracker.onAttempt(100L, 0.5);
        assertEquals(300L, tracker.nextAttemptAt());
        tracker.onAttempt(200L, 0.5);
        assertEquals(3, tracker.attempts());
        assertFalse(tracker.hasAttemptLeft(201L));
        assertFalse(tracker.retryDue(1_000L));

        VelocityRetryTracker resultRetries = new VelocityRetryTracker(policy, 5_000L, true);
        for (int attempt = 0; attempt < 8; attempt++) {
            resultRetries.onAttempt(attempt * 100L, 0.5);
        }
        assertEquals(8, resultRetries.attempts());
        assertTrue(resultRetries.hasAttemptLeft(4_999L));
        assertTrue(resultRetries.timedOut(5_000L));
        assertFalse(resultRetries.hasAttemptLeft(5_000L));
    }

    @Test
    void routesRequireExactExplicitDestinations() throws Exception {
        Map<String, List<VelocityRoutes.Destination>> config = new HashMap<>();
        config.put("chat.global", List.of(
            new VelocityRoutes.Destination("survival", "world_nether"),
            new VelocityRoutes.Destination("creative", null)));
        VelocityRoutes routes = new VelocityRoutes(config);
        assertEquals(1, routes.channels().size());
        List<VelocityRoutes.Destination> resolved = routes.resolve("chat.global");
        assertEquals(2, resolved.size());
        assertEquals("world_nether", resolved.get(0).world());
        assertEquals(null, resolved.get(1).world());

        VelocityPayloadException missing = assertThrows(
            VelocityPayloadException.class, () -> routes.resolve("chat.other"));
        assertEquals(VelocityErrorCode.NO_ROUTE, missing.code());
        assertThrows(IllegalArgumentException.class, () -> new VelocityRoutes(Map.of()));
        assertThrows(IllegalArgumentException.class,
            () -> new VelocityRoutes(Map.of("chat.*", List.of(
                new VelocityRoutes.Destination("survival", null)))));
        assertThrows(IllegalArgumentException.class,
            () -> new VelocityRoutes(Map.of("chat.global", List.of())));
        assertThrows(IllegalArgumentException.class,
            () -> new VelocityRoutes(Map.of("chat.global", List.of(
                new VelocityRoutes.Destination("survival", "world"),
                new VelocityRoutes.Destination("survival", "world")))));
    }

    @Test
    void queueReservationCommitRollbackExpiryAndFullAreAtomic() throws Exception {
        AtomicLong clock = new AtomicLong(0L);
        VelocityDeliveryLedger ledger =
            new VelocityDeliveryLedger(2, 2, 100L, 1_000L, clock::get);
        VelocityDeliveryLedger.Reservation first = ledger.reserve(2, 2);
        assertEquals(2, ledger.reservedQueueCount());
        assertEquals(0, ledger.queuedCount());
        List<VelocityDeliveryLedger.ResultSlotToken> tokens = ledger.commit(first);
        assertEquals(2, tokens.size());
        assertEquals(2, ledger.queuedCount());
        assertEquals(2, ledger.pendingResultCount());
        assertEquals(0, ledger.reservedQueueCount());

        VelocityDeliveryLedger.LedgerException queueFull = assertThrows(
            VelocityDeliveryLedger.LedgerException.class, () -> ledger.reserve(1, 0));
        assertEquals(VelocityErrorCode.QUEUE_FULL, queueFull.code());

        ledger.completeQueuedSlots(2);
        assertEquals(0, ledger.queuedCount());
        VelocityDeliveryLedger.LedgerException resultFull = assertThrows(
            VelocityDeliveryLedger.LedgerException.class, () -> ledger.reserve(1, 1));
        assertEquals(VelocityErrorCode.OVERLOADED, resultFull.code());

    }

    @Test
    void reservationExpiryRollbackAndShutdownNeverLeavePartialQueue() throws Exception {
        AtomicLong clock = new AtomicLong(0L);
        VelocityDeliveryLedger ledger =
            new VelocityDeliveryLedger(2, 2, 100L, 1_000L, clock::get);
        VelocityDeliveryLedger.Reservation expired = ledger.reserve(2, 1);
        clock.set(100L);
        VelocityDeliveryLedger.LedgerException expiry = assertThrows(
            VelocityDeliveryLedger.LedgerException.class, () -> ledger.commit(expired));
        assertEquals(VelocityErrorCode.RESERVATION_EXPIRED, expiry.code());
        assertEquals(0, ledger.queuedCount());
        assertEquals(0, ledger.reservedQueueCount());
        assertEquals(VelocityDeliveryLedger.ReservationState.ROLLED_BACK, expired.state());

        VelocityDeliveryLedger.Reservation rolledBack = ledger.reserve(1, 1);
        ledger.rollback(rolledBack);
        assertEquals(VelocityDeliveryLedger.ReservationState.ROLLED_BACK,
            rolledBack.state());
        assertEquals(0, ledger.reservedQueueCount());

        VelocityDeliveryLedger.Reservation beforeShutdown = ledger.reserve(1, 1);
        ledger.close();
        VelocityDeliveryLedger.LedgerException stopped = assertThrows(
            VelocityDeliveryLedger.LedgerException.class,
            () -> ledger.commit(beforeShutdown));
        assertEquals(VelocityErrorCode.RESERVATION_EXPIRED, stopped.code());
        assertEquals(0, ledger.pendingResultCount());
        assertTrue(ledger.isClosed());
        assertThrows(VelocityDeliveryLedger.LedgerException.class,
            () -> ledger.reserve(1, 1));
    }

    @Test
    void resultAckLostExpiryAndLateAckAreExplicit() throws Exception {
        AtomicLong clock = new AtomicLong(0L);
        VelocityDeliveryLedger ledger =
            new VelocityDeliveryLedger(2, 1, 100L, 500L, clock::get);
        VelocityDeliveryLedger.Reservation reservation = ledger.reserve(1, 1);
        VelocityDeliveryLedger.ResultSlotToken token = ledger.commit(reservation).get(0);
        ledger.completeQueuedSlots(1);
        ledger.storeResult(token, RESULT_ID, MESSAGE_ID, "survival", "world",
            "DELIVERED", null);
        assertEquals(1, ledger.unacknowledgedResults().size());
        assertEquals(VelocityDeliveryLedger.ResultAckResult.ACKNOWLEDGED,
            ledger.acknowledgeResult(RESULT_ID));
        assertEquals(VelocityDeliveryLedger.ResultAckResult.LATE_RESULT_ACK,
            ledger.acknowledgeResult(RESULT_ID));
        assertTrue(ledger.unacknowledgedResults().isEmpty());

        VelocityDeliveryLedger.Reservation second = ledger.reserve(1, 1);
        VelocityDeliveryLedger.ResultSlotToken secondToken =
            ledger.commit(second).get(0);
        ledger.completeQueuedSlots(1);
        ledger.storeResult(secondToken, UUID.randomUUID(), MESSAGE_ID,
            "survival", null, "TIMED_OUT", VelocityErrorCode.DELIVERY_FAILED);
        clock.set(500L);
        List<UUID> expired = ledger.pruneExpiredResults();
        assertEquals(1, expired.size());
        assertTrue(ledger.unacknowledgedResults().isEmpty());
        assertEquals(VelocityDeliveryLedger.ResultAckResult.LATE_RESULT_ACK,
            ledger.acknowledgeResult(expired.get(0)));

        VelocityDeliveryLedger.Reservation third = ledger.reserve(1, 1);
        VelocityDeliveryLedger.ResultSlotToken thirdToken = ledger.commit(third).get(0);
        ledger.releaseResultSlot(thirdToken);
        assertEquals(0, ledger.pendingResultCount());
        assertEquals(0, ledger.resultCount());
    }

    @Test
    void resultSlotTokenCannotBeReused() throws Exception {
        VelocityDeliveryLedger ledger =
            new VelocityDeliveryLedger(1, 1, 100L, 1_000L, () -> 0L);
        VelocityDeliveryLedger.Reservation first = ledger.reserve(1, 1);
        VelocityDeliveryLedger.ResultSlotToken token = ledger.commit(first).get(0);
        ledger.storeResult(token, RESULT_ID, MESSAGE_ID, "survival", null,
            "DELIVERED", null);
        VelocityDeliveryLedger.LedgerException reused = assertThrows(
            VelocityDeliveryLedger.LedgerException.class,
            () -> ledger.storeResult(token, UUID.randomUUID(), MESSAGE_ID,
                "survival", null, "DELIVERED", null));
        assertEquals(VelocityErrorCode.RESERVATION_EXPIRED, reused.code());
    }

    @Test
    void sessionCatalogValidatesRegisterRevisionsAndWorldReports() throws Exception {
        AtomicLong clock = new AtomicLong(1_000L);
        VelocitySessionCatalog catalog = new VelocitySessionCatalog(clock::get);
        UUID sessionOne = UUID.fromString("33333333-3333-3333-3333-333333333333");
        UUID sessionTwo = UUID.fromString("44444444-4444-4444-4444-444444444444");
        VelocityEnvelopes.Register register = new VelocityEnvelopes.Register(
            sessionOne, 1, 1, 1, List.of("world"), "v1");
        VelocityEnvelopes.RegisterAck ack = catalog.register("survival", register);
        assertEquals("survival", ack.server());
        assertEquals(1_000L, ack.proxyTimeMillis());
        assertEquals(ack, catalog.register("survival", register));

        VelocityPayloadException conflict = assertThrows(VelocityPayloadException.class,
            () -> catalog.register("survival", new VelocityEnvelopes.Register(
                sessionTwo, 1, 1, 1, List.of("world"), "v1")));
        assertEquals(VelocityErrorCode.CONFLICT, conflict.code());
        VelocityPayloadException capability = assertThrows(VelocityPayloadException.class,
            () -> catalog.register("creative", new VelocityEnvelopes.Register(
                sessionTwo, 1, 1, 1, List.of("world"), "v2")));
        assertEquals(VelocityErrorCode.UNSUPPORTED_CAPABILITY, capability.code());
        VelocityPayloadException version = assertThrows(VelocityPayloadException.class,
            () -> catalog.register("creative", new VelocityEnvelopes.Register(
                sessionTwo, 2, 3, 1, List.of("world"), "v1")));
        assertEquals(VelocityErrorCode.UNSUPPORTED_VERSION, version.code());

        assertFalse(catalog.applyCatalog("survival",
            new VelocityEnvelopes.WorldCatalog(sessionOne, 1, List.of("world"))));
        assertTrue(catalog.applyCatalog("survival",
            new VelocityEnvelopes.WorldCatalog(sessionOne, 2,
                List.of("world", "world_nether"))));
        assertEquals(java.util.Set.of("world", "world_nether"),
            catalog.loadedWorlds("survival").orElseThrow());
        VelocityPayloadException wrongSession = assertThrows(VelocityPayloadException.class,
            () -> catalog.applyCatalog("survival",
                new VelocityEnvelopes.WorldCatalog(sessionTwo, 3, List.of("world"))));
        assertEquals(VelocityErrorCode.NOT_REGISTERED, wrongSession.code());

        UUID queryId = UUID.randomUUID();
        VelocityEnvelopes.WorldReport loaded = catalog.worldReport(
            "survival", sessionOne, queryId, "world_nether");
        assertTrue(loaded.loaded());
        assertEquals(2, loaded.revision());
        VelocityEnvelopes.WorldReport missing = catalog.worldReport(
            "survival", sessionOne, queryId, "world_the_end");
        assertFalse(missing.loaded());
        VelocityPayloadException unregistered = assertThrows(VelocityPayloadException.class,
            () -> catalog.worldReport("creative", sessionTwo, queryId, "world"));
        assertEquals(VelocityErrorCode.NOT_REGISTERED, unregistered.code());

        assertTrue(catalog.disconnect("survival").isPresent());
        assertEquals(java.util.Set.of(), catalog.activeServers());
        assertEquals("survival",
            catalog.register("survival", new VelocityEnvelopes.Register(
                sessionTwo, 1, 1, 1, List.of("world"), "v1")).server());
    }
}
