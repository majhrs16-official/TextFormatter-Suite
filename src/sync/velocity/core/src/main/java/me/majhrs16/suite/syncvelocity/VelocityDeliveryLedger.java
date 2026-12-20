package me.majhrs16.suite.syncvelocity;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Atomic capacity ledger for outbound queue slots and pending RESULT slots.
 *
 * <p>Reservations are leases with timeout; commit turns all queue leases into
 * QUEUED and all result leases into pending result slots under one lock.
 * Expired, cancelled or shutdown reservations roll back completely.</p>
 */
public final class VelocityDeliveryLedger implements AutoCloseable {

    public static final class LedgerException extends Exception {
        private final VelocityErrorCode code;

        public LedgerException(VelocityErrorCode code, String message) {
            super(message);
            this.code = code;
        }

        public VelocityErrorCode code() {
            return code;
        }
    }

    public enum ReservationState {
        OPEN,
        COMMITTED,
        ROLLED_BACK
    }

    public enum ResultAckResult {
        ACKNOWLEDGED,
        LATE_RESULT_ACK
    }

    public record ResultView(UUID resultId, UUID messageId, String target, String world,
                             String outcome, VelocityErrorCode code, long expiresAt) {
    }

    public final class Reservation {
        private final UUID id = UUID.randomUUID();
        private final int queueSlots;
        private final int resultSlots;
        private final long expiresAt;
        private volatile ReservationState state = ReservationState.OPEN;

        private Reservation(int queueSlots, int resultSlots, long expiresAt) {
            this.queueSlots = queueSlots;
            this.resultSlots = resultSlots;
            this.expiresAt = expiresAt;
        }

        public UUID id() {
            return id;
        }

        public int queueSlots() {
            return queueSlots;
        }

        public int resultSlots() {
            return resultSlots;
        }

        public synchronized ReservationState state() {
            return state;
        }
    }

    public final class ResultSlotToken {
        private final UUID id = UUID.randomUUID();
        private boolean consumed;

        private ResultSlotToken() {
        }

        public UUID id() {
            return id;
        }
    }

    private record ResultEntry(UUID resultId, UUID messageId, String target, String world,
                               String outcome, VelocityErrorCode code, long expiresAt) {
        ResultView view() {
            return new ResultView(resultId, messageId, target, world, outcome, code, expiresAt);
        }
    }

    private final Object lock = new Object();
    private final int queueCapacity;
    private final int maxResults;
    private final long reservationTimeoutMillis;
    private final long resultTtlMillis;
    private final LongSupplier clock;
    private final Set<Reservation> open = new LinkedHashSet<>();
    private final Set<ResultSlotToken> tokens = new HashSet<>();
    private final Map<UUID, ResultEntry> results = new LinkedHashMap<>();
    private int queued;
    private int reservedQueue;
    private int reservedResults;
    private int pendingResults;
    private boolean closed;

    public VelocityDeliveryLedger(int queueCapacity, int maxResults,
                                  long reservationTimeoutMillis, long resultTtlMillis,
                                  LongSupplier clock) {
        if (queueCapacity < 1) {
            throw new IllegalArgumentException("queueCapacity must be >= 1");
        }
        if (maxResults < 1) {
            throw new IllegalArgumentException("maxResults must be >= 1");
        }
        if (reservationTimeoutMillis <= 0) {
            throw new IllegalArgumentException("reservationTimeout must be positive");
        }
        if (resultTtlMillis <= 0) {
            throw new IllegalArgumentException("resultTtl must be positive");
        }
        this.queueCapacity = queueCapacity;
        this.maxResults = maxResults;
        this.reservationTimeoutMillis = reservationTimeoutMillis;
        this.resultTtlMillis = resultTtlMillis;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Reservation reserve(int queueSlots, int resultSlots) throws LedgerException {
        if (queueSlots < 0 || resultSlots < 0 || (queueSlots == 0 && resultSlots == 0)) {
            throw new IllegalArgumentException("reservation must request at least one slot");
        }
        synchronized (lock) {
            long now = clock.getAsLong();
            pruneLocked(now);
            if (closed) {
                throw new LedgerException(VelocityErrorCode.RESERVATION_EXPIRED,
                    "ledger is closed");
            }
            if (queueCapacity - queued - reservedQueue < queueSlots) {
                throw new LedgerException(VelocityErrorCode.QUEUE_FULL,
                    "outbound queue has no capacity");
            }
            if (maxResults - results.size() - reservedResults - pendingResults < resultSlots) {
                throw new LedgerException(VelocityErrorCode.OVERLOADED,
                    "result store has no capacity");
            }
            Reservation reservation = new Reservation(
                queueSlots, resultSlots, now + reservationTimeoutMillis);
            reservedQueue += queueSlots;
            reservedResults += resultSlots;
            open.add(reservation);
            return reservation;
        }
    }

    public List<ResultSlotToken> commit(Reservation reservation) throws LedgerException {
        Objects.requireNonNull(reservation, "reservation");
        synchronized (lock) {
            if (reservation.state == ReservationState.ROLLED_BACK) {
                throw new LedgerException(VelocityErrorCode.RESERVATION_EXPIRED,
                    "reservation was rolled back");
            }
            if (reservation.state == ReservationState.COMMITTED) {
                throw new LedgerException(VelocityErrorCode.INTERNAL_ERROR,
                    "reservation already committed");
            }
            long now = clock.getAsLong();
            pruneLocked(now);
            if (closed || reservation.state == ReservationState.ROLLED_BACK) {
                throw new LedgerException(VelocityErrorCode.RESERVATION_EXPIRED,
                    "reservation expired during shutdown");
            }
            if (now >= reservation.expiresAt) {
                rollbackLocked(reservation);
                throw new LedgerException(VelocityErrorCode.RESERVATION_EXPIRED,
                    "reservation expired");
            }
            reservedQueue -= reservation.queueSlots;
            reservedResults -= reservation.resultSlots;
            queued += reservation.queueSlots;
            pendingResults += reservation.resultSlots;
            List<ResultSlotToken> committedTokens = new ArrayList<>(reservation.resultSlots);
            for (int i = 0; i < reservation.resultSlots; i++) {
                ResultSlotToken token = new ResultSlotToken();
                tokens.add(token);
                committedTokens.add(token);
            }
            reservation.state = ReservationState.COMMITTED;
            open.remove(reservation);
            return List.copyOf(committedTokens);
        }
    }

    public void rollback(Reservation reservation) throws LedgerException {
        Objects.requireNonNull(reservation, "reservation");
        synchronized (lock) {
            if (reservation.state == ReservationState.ROLLED_BACK) {
                throw new LedgerException(VelocityErrorCode.RESERVATION_EXPIRED,
                    "reservation already rolled back");
            }
            if (reservation.state == ReservationState.COMMITTED) {
                throw new LedgerException(VelocityErrorCode.INTERNAL_ERROR,
                    "cannot roll back committed reservation");
            }
            rollbackLocked(reservation);
        }
    }

    public void storeResult(ResultSlotToken token, UUID resultId, UUID messageId,
                            String target, String world, String outcome,
                            VelocityErrorCode code) throws LedgerException {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(resultId, "resultId");
        Objects.requireNonNull(messageId, "messageId");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(outcome, "outcome");
        synchronized (lock) {
            long now = clock.getAsLong();
            pruneLocked(now);
            if (closed || !tokens.contains(token) || token.consumed) {
                throw new LedgerException(VelocityErrorCode.RESERVATION_EXPIRED,
                    "result slot is no longer reserved");
            }
            if (results.containsKey(resultId)) {
                throw new LedgerException(VelocityErrorCode.INTERNAL_ERROR,
                    "duplicate resultId registration");
            }
            if (pendingResults <= 0) {
                throw new LedgerException(VelocityErrorCode.INTERNAL_ERROR,
                    "pending result slot underflow");
            }
            token.consumed = true;
            tokens.remove(token);
            pendingResults--;
            long expiresAt = now > Long.MAX_VALUE - resultTtlMillis
                ? Long.MAX_VALUE : now + resultTtlMillis;
            results.put(resultId, new ResultEntry(
                resultId, messageId, target, world, outcome, code, expiresAt));
        }
    }

    public void releaseResultSlot(ResultSlotToken token) throws LedgerException {
        Objects.requireNonNull(token, "token");
        synchronized (lock) {
            if (!tokens.contains(token) || token.consumed) {
                throw new LedgerException(VelocityErrorCode.INTERNAL_ERROR,
                    "result slot is not pending");
            }
            token.consumed = true;
            tokens.remove(token);
            pendingResults--;
        }
    }

    public ResultAckResult acknowledgeResult(UUID resultId) {
        Objects.requireNonNull(resultId, "resultId");
        synchronized (lock) {
            pruneLocked(clock.getAsLong());
            if (closed) {
                return ResultAckResult.LATE_RESULT_ACK;
            }
            return results.remove(resultId) == null
                ? ResultAckResult.LATE_RESULT_ACK : ResultAckResult.ACKNOWLEDGED;
        }
    }

    public List<ResultView> unacknowledgedResults() {
        synchronized (lock) {
            pruneLocked(clock.getAsLong());
            List<ResultView> views = new ArrayList<>(results.size());
            for (ResultEntry entry : results.values()) {
                views.add(entry.view());
            }
            return List.copyOf(views);
        }
    }

    /** Removes expired results and returns their ids as overdue unacked results. */
    public List<UUID> pruneExpiredResults() {
        synchronized (lock) {
            return pruneLocked(clock.getAsLong());
        }
    }

    public void completeQueuedSlots(int slots) throws LedgerException {
        if (slots <= 0) {
            throw new IllegalArgumentException("slots must be positive");
        }
        synchronized (lock) {
            if (closed || queued < slots) {
                throw new LedgerException(VelocityErrorCode.INTERNAL_ERROR,
                    "queued slot underflow");
            }
            queued -= slots;
        }
    }

    public int queuedCount() {
        synchronized (lock) {
            return queued;
        }
    }

    public int reservedQueueCount() {
        synchronized (lock) {
            return reservedQueue;
        }
    }

    public int pendingResultCount() {
        synchronized (lock) {
            return pendingResults;
        }
    }

    public int resultCount() {
        synchronized (lock) {
            return results.size();
        }
    }

    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            for (Reservation reservation : new ArrayList<>(open)) {
                rollbackLocked(reservation);
            }
            open.clear();
            queued = 0;
            reservedQueue = 0;
            reservedResults = 0;
            pendingResults = 0;
            for (ResultSlotToken token : tokens) {
                token.consumed = true;
            }
            tokens.clear();
            results.clear();
        }
    }

    private void rollbackLocked(Reservation reservation) {
        if (reservation.state != ReservationState.OPEN) {
            return;
        }
        reservedQueue -= reservation.queueSlots;
        reservedResults -= reservation.resultSlots;
        reservation.state = ReservationState.ROLLED_BACK;
        open.remove(reservation);
    }

    private List<UUID> pruneLocked(long nowMillis) {
        Iterator<Reservation> reservationIterator = open.iterator();
        while (reservationIterator.hasNext()) {
            Reservation reservation = reservationIterator.next();
            if (nowMillis >= reservation.expiresAt) {
                reservationIterator.remove();
                reservedQueue -= reservation.queueSlots;
                reservedResults -= reservation.resultSlots;
                reservation.state = ReservationState.ROLLED_BACK;
            }
        }
        List<UUID> expired = new ArrayList<>();
        Iterator<Map.Entry<UUID, ResultEntry>> resultIterator =
            results.entrySet().iterator();
        while (resultIterator.hasNext()) {
            Map.Entry<UUID, ResultEntry> entry = resultIterator.next();
            if (entry.getValue().expiresAt() <= nowMillis) {
                expired.add(entry.getKey());
                resultIterator.remove();
            }
        }
        return List.copyOf(expired);
    }
}
