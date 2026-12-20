package me.majhrs16.suite.syncvelocity;

import me.majhrs16.suite.api.message.Message;
import me.majhrs16.suite.api.metrics.Metrics;
import me.majhrs16.suite.api.security.Secret;
import me.majhrs16.suite.api.spi.PluginLogger;
import me.majhrs16.suite.api.velocity.TransportException;
import me.majhrs16.suite.api.velocity.VelocityProxyTransport;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Neutral proxy-role engine over {@link VelocityProxyTransport}.
 *
 * <p>Owns authentication, session catalog, exact route resolution, world
 * queries, atomic outbound/result reservations, per-destination retries and
 * durable-in-process {@code RESULT} tracking until {@code RESULT_ACK} or
 * expiry. It never delivers to players and never formats messages.</p>
 */
public final class VelocityProxyEngine implements AutoCloseable, VelocityProxyTransport.Listener {

    private static final PluginLogger SILENT = new PluginLogger() {
        @Override public void info(String message, Object... args) { }
        @Override public void warn(String message, Object... args) { }
        @Override public void error(String message, Object... args) { }
        @Override public void error(String message, Throwable throwable) { }
        @Override public void debug(String message, Object... args) { }
    };

    private record DuplicateRoute(UUID envelopeId) {
    }

    private static final class RouteCache {
        final List<UUID> pendingRequests = new ArrayList<>();
        RouteReply reply;
    }

    private record RouteReply(boolean ack, VelocityErrorCode code,
                              String target, String world, String detail) {
    }

    private static final class PendingRoute {
        final VelocityKeys.ProxyRouteKey key;
        final UUID messageId;
        final String origin;
        final String channel;
        final String type;
        final Message message;
        final List<VelocityRoutes.Destination> destinations;
        final byte[][] payloads;
        final RouteCache cache;
        int index;
        PendingWorldQuery query;
        boolean resolved;

        PendingRoute(VelocityKeys.ProxyRouteKey key, UUID messageId, String origin,
                     String channel, String type, Message message,
                     List<VelocityRoutes.Destination> destinations, RouteCache cache) {
            this.key = key;
            this.messageId = messageId;
            this.origin = origin;
            this.channel = channel;
            this.type = type;
            this.message = message;
            this.destinations = destinations;
            this.payloads = new byte[destinations.size()][];
            this.cache = cache;
        }
    }

    private static final class PendingWorldQuery {
        final PendingRoute route;
        final String server;
        final String world;
        final UUID queryEnvelopeId;
        ScheduledFuture<?> timer;

        PendingWorldQuery(PendingRoute route, String server, String world,
                          UUID queryEnvelopeId) {
            this.route = route;
            this.server = server;
            this.world = world;
            this.queryEnvelopeId = queryEnvelopeId;
        }
    }

    private static final class PendingDelivery {
        final String origin;
        final UUID messageId;
        final String target;
        final String world;
        final byte[] payload;
        final VelocityDeliveryLedger.ResultSlotToken token;
        final VelocityRetryTracker retry;
        boolean terminal;
        ScheduledFuture<?> timer;

        PendingDelivery(String origin, UUID messageId, String target, String world,
                        byte[] payload, VelocityDeliveryLedger.ResultSlotToken token,
                        VelocityRetryTracker retry) {
            this.origin = origin;
            this.messageId = messageId;
            this.target = target;
            this.world = world;
            this.payload = payload;
            this.token = token;
            this.retry = retry;
        }
    }

    private static final class ResultState {
        final UUID resultId;
        final UUID messageId;
        final String origin;
        final String target;
        final String world;
        final String outcome;
        final VelocityErrorCode code;
        final VelocityRetryTracker retry;
        final long expiresAtMillis;
        boolean terminal;
        UUID lastEnvelopeId;
        ScheduledFuture<?> timer;

        ResultState(UUID resultId, UUID messageId, String origin, String target,
                    String world, String outcome, VelocityErrorCode code,
                    VelocityRetryTracker retry, long expiresAtMillis) {
            this.resultId = resultId;
            this.messageId = messageId;
            this.origin = origin;
            this.target = target;
            this.world = world;
            this.outcome = outcome;
            this.code = code;
            this.retry = retry;
            this.expiresAtMillis = expiresAtMillis;
        }
    }

    private final VelocityProxyTransport transport;
    private final VelocityProxyConfig config;
    private final PluginLogger logger;
    private final LongSupplier clock;
    private final VelocityMetrics metrics = new VelocityMetrics();
    private final VelocityFrameCodec codec;
    private final VelocitySessionCatalog catalog;
    private final VelocityDedupStore<VelocityKeys.ProxyRouteKey, RouteCache> routeDedup;
    private final VelocityDeliveryLedger ledger;

    private final ThreadPoolExecutor inbound;
    private final ScheduledThreadPoolExecutor scheduler;

    private final Map<UUID, PendingWorldQuery> pendingQueries = new LinkedHashMap<>();
    private final Map<VelocityKeys.ProxyRouteKey, PendingRoute> pendingRoutes = new LinkedHashMap<>();
    private final Set<PendingDelivery> pendingDeliveries = new LinkedHashSet<>();
    private final Map<UUID, PendingDelivery> deliveryAttempts = new LinkedHashMap<>();
    private final Map<UUID, ResultState> results = new LinkedHashMap<>();

    private volatile boolean started;
    private volatile boolean closed;

    public VelocityProxyEngine(VelocityProxyTransport transport,
                               VelocityProxyConfig config,
                               Secret secret,
                               LongSupplier clock,
                               PluginLogger logger) {
        this.transport = Objects.requireNonNull(transport, "transport");
        this.config = Objects.requireNonNull(config, "config");
        this.logger = logger == null ? SILENT : logger;
        this.clock = Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(secret, "secret");
        long skewMillis = config.security().clockSkew().toMillis();
        this.codec = new VelocityFrameCodec(secret, skewMillis,
            new ReplayGuard(Math.max(4096, config.inboundCapacity() * 4)), clock);
        this.catalog = new VelocitySessionCatalog(clock);
        this.routeDedup = new VelocityDedupStore<>(
            config.dedupMaxEntries(), config.dedupWindow().toMillis(), clock);
        this.ledger = new VelocityDeliveryLedger(
            config.outboundCapacity(), config.resultsMaxEntries(),
            config.reservationTimeout().toMillis(), config.resultsWindow().toMillis(), clock);
        this.inbound = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(config.inboundCapacity()),
            namedFactory("velocity-proxy-control"), new ThreadPoolExecutor.AbortPolicy());
        this.scheduler = new ScheduledThreadPoolExecutor(1,
            namedFactory("velocity-proxy-scheduler"));
        this.scheduler.setRemoveOnCancelPolicy(true);
        this.scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    private static ThreadFactory namedFactory(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    public VelocityMetrics metrics() {
        return metrics;
    }

    public synchronized void start() {
        if (closed) {
            throw new IllegalStateException("proxy engine is closed");
        }
        if (started) {
            return;
        }
        transport.start(this);
        started = true;
    }

    public boolean isStarted() {
        return started && !closed;
    }

    @Override
    public void onFrame(String sourceServer, byte[] frame) {
        if (closed || sourceServer == null || frame == null) {
            return;
        }
        byte[] copy = frame.clone();
        submitControl(() -> processFrame(sourceServer, copy), true);
    }

    @Override
    public void onServerConnected(String server) {
        if (closed || server == null) {
            return;
        }
        submitControl(() -> {
            metrics.increment("server.connected");
            logger.debug("velocity proxy connected server={0}", server);
        }, false);
    }

    @Override
    public void onServerDisconnected(String server) {
        if (closed || server == null) {
            return;
        }
        submitControl(() -> processDisconnected(server), false);
    }

    private void submitControl(Runnable task, boolean frame) {
        try {
            inbound.execute(task);
        } catch (RejectedExecutionException full) {
            metrics.increment(frame ? "queue.full.inbound.frames" : "queue.full.inbound.events");
            if (frame) {
                metrics.increment("frames.dropped.queue_full");
            }
            logger.warn("velocity proxy inbound queue full; task rejected");
        }
    }

    private void schedule(Runnable task, long delayMillis) {
        if (closed) {
            return;
        }
        try {
            scheduler.schedule(() -> {
                if (!closed) {
                    task.run();
                }
            }, Math.max(1L, delayMillis), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException stopped) {
            // Shutdown wins; there is no retry left to schedule.
        }
    }

    // ------------------------------------------------------------------
    // Frame decoding and dispatch
    // ------------------------------------------------------------------

    private synchronized void processFrame(String sourceServer, byte[] raw) {
        if (closed) {
            return;
        }
        VelocityFrameCodec.DecodeResult decoded = codec.decode(raw);
        if (decoded instanceof VelocityFrameCodec.Drop) {
            metrics.increment("frames.drop");
            return;
        }
        if (decoded instanceof VelocityFrameCodec.Error error) {
            metrics.increment("frames.invalid");
            metrics.increment("error." + error.code().name());
            answerProtocolError(sourceServer, raw, error.code());
            return;
        }
        VelocityFrame frame = ((VelocityFrameCodec.Decoded) decoded).frame();
        metrics.increment("frames.recv");
        metrics.increment("frames.recv." + frame.type().name());
        VelocityEnvelopes.Envelope envelope;
        try {
            envelope = VelocityEnvelopes.decode(frame.type(), frame.payload());
        } catch (VelocityPayloadException invalid) {
            metrics.increment("payload.invalid");
            metrics.increment("error." + invalid.code().name());
            sendNack(sourceServer, frame.envelopeId(), stageFor(frame.type()),
                invalid.code(), null, null, invalid.code().name());
            return;
        }
        if (envelope instanceof VelocityEnvelopes.Register register) {
            handleRegister(sourceServer, frame, register);
        } else if (envelope instanceof VelocityEnvelopes.WorldCatalog worldCatalog) {
            handleWorldCatalog(sourceServer, frame, worldCatalog);
        } else if (envelope instanceof VelocityEnvelopes.WorldReport report) {
            handleWorldReport(sourceServer, report);
        } else if (envelope instanceof VelocityEnvelopes.Route route) {
            handleRoute(sourceServer, frame, route);
        } else if (envelope instanceof VelocityEnvelopes.Ack ack) {
            handleAck(sourceServer, ack);
        } else if (envelope instanceof VelocityEnvelopes.Nack nack) {
            handleNack(sourceServer, nack);
        } else if (envelope instanceof VelocityEnvelopes.ResultAck resultAck) {
            handleResultAck(sourceServer, resultAck);
        } else {
            // Proxy-only outbound envelopes received from a backend are not
            // valid requests; reject explicitly instead of ignoring them.
            metrics.increment("frame.unexpected." + frame.type().name());
            sendNack(sourceServer, frame.envelopeId(), stageFor(frame.type()),
                VelocityErrorCode.INVALID_FRAME, null, null, "unexpected frame direction");
        }
    }

    private void answerProtocolError(String sourceServer, byte[] raw,
                                     VelocityErrorCode code) {
        if (raw.length <= 6) {
            return;
        }
        int wireType = Byte.toUnsignedInt(raw[5]);
        VelocityFrameType type = VelocityFrameType.fromWire(wireType);
        if (type == null) {
            return;
        }
        // Only authenticated errors reach this path; unauthenticated input is
        // dropped by the codec without a reply (anti-amplification).
        sendNack(sourceServer, null, stageFor(type), code, null, null, code.name());
    }

    private static VelocityEnvelopes.Stage stageFor(VelocityFrameType type) {
        if (type == null) {
            return VelocityEnvelopes.Stage.ROUTE;
        }
        return switch (type) {
            case REGISTER, REGISTER_ACK -> VelocityEnvelopes.Stage.REGISTER;
            case WORLD_CATALOG -> VelocityEnvelopes.Stage.CATALOG;
            case WORLD_QUERY, WORLD_REPORT -> VelocityEnvelopes.Stage.QUERY;
            case ROUTE, RESULT, RESULT_ACK -> VelocityEnvelopes.Stage.ROUTE;
            case DELIVER, ACK, NACK -> VelocityEnvelopes.Stage.DELIVERY;
        };
    }

    private void handleRegister(String sourceServer, VelocityFrame frame,
                                VelocityEnvelopes.Register register) {
        try {
            VelocityEnvelopes.RegisterAck ack = catalog.register(sourceServer, register);
            metrics.increment("register.accepted");
            sendEnvelope(sourceServer, ack, false);
        } catch (VelocityPayloadException failure) {
            metrics.increment("register.rejected");
            sendNack(sourceServer, frame.envelopeId(), VelocityEnvelopes.Stage.REGISTER,
                failure.code(), null, null, failure.code().name());
        }
    }

    private void handleWorldCatalog(String sourceServer, VelocityFrame frame,
                                    VelocityEnvelopes.WorldCatalog catalogEnvelope) {
        try {
            boolean applied = catalog.applyCatalog(sourceServer, catalogEnvelope);
            if (applied) {
                metrics.increment("catalog.applied");
            } else {
                metrics.increment("catalog.ignored_revision");
            }
        } catch (VelocityPayloadException failure) {
            sendNack(sourceServer, frame.envelopeId(), VelocityEnvelopes.Stage.CATALOG,
                failure.code(), null, null, failure.code().name());
        }
    }

    private void handleWorldReport(String sourceServer,
                                   VelocityEnvelopes.WorldReport report) {
        PendingWorldQuery query = pendingQueries.get(report.replyTo());
        if (query == null || !query.server.equals(sourceServer)
                || query.route.resolved) {
            metrics.increment("world.report.late");
            return;
        }
        pendingQueries.remove(query.queryEnvelopeId);
        cancel(query.timer);
        query.route.query = null;
        if (!query.world.equals(report.world())) {
            failRoute(query.route, VelocityErrorCode.WORLD_QUERY_FAILED,
                query.server, query.world);
            return;
        }
        try {
            catalog.applyWorldReport(sourceServer, report.world(),
                report.loaded(), report.revision());
        } catch (VelocityPayloadException failure) {
            failRoute(query.route, VelocityErrorCode.WORLD_QUERY_FAILED,
                query.server, query.world);
            return;
        }
        if (!report.loaded()) {
            metrics.increment("unknown_world");
            failRoute(query.route, VelocityErrorCode.UNKNOWN_WORLD,
                query.server, query.world);
            return;
        }
        metrics.increment("world.report.loaded");
        continuePreflight(query.route);
    }

    private void onWorldQueryTimeout(PendingWorldQuery query) {
        synchronized (this) {
            if (closed || query.route.resolved || query.route.query != query) {
                return;
            }
            pendingQueries.remove(query.queryEnvelopeId);
            query.route.query = null;
            metrics.increment("world.query.timeout");
            failRoute(query.route, VelocityErrorCode.WORLD_QUERY_TIMEOUT,
                query.server, query.world);
        }
    }

    // ------------------------------------------------------------------
    // ROUTE: dedup, preflight, atomic reserve/commit and fan-out
    // ------------------------------------------------------------------

    private void handleRoute(String sourceServer, VelocityFrame frame,
                             VelocityEnvelopes.Route route) {
        if (!catalog.session(sourceServer).isPresent()) {
            sendNack(sourceServer, frame.envelopeId(), VelocityEnvelopes.Stage.ROUTE,
                VelocityErrorCode.NOT_REGISTERED, null, null, "NOT_REGISTERED");
            return;
        }
        if (!route.messageId().equals(route.message().id())) {
            sendNack(sourceServer, frame.envelopeId(), VelocityEnvelopes.Stage.ROUTE,
                VelocityErrorCode.INVALID_PAYLOAD, null, null, "message id mismatch");
            return;
        }
        VelocityKeys.ProxyRouteKey key = new VelocityKeys.ProxyRouteKey(
            sourceServer, route.messageId());
        Optional<RouteCache> present = routeDedup.find(key);
        if (present.isPresent()) {
            metrics.increment("dedup.hit.route");
            handleDuplicateRoute(sourceServer, frame, present.get(), route.messageId());
            return;
        }
        RouteCache cache = new RouteCache();
        try {
            cache = routeDedup.getOrCreate(key, () -> new RouteCache());
            // Detect whether another path inserted: under the control lock
            // there is no concurrent race, so a new cache is empty.
            if (!cache.pendingRequests.isEmpty() || cache.reply != null) {
                metrics.increment("dedup.hit.route");
                handleDuplicateRoute(sourceServer, frame, cache, route.messageId());
                return;
            }
        } catch (VelocityDedupStore.FullException full) {
            metrics.increment("overloaded.dedup");
            sendNack(sourceServer, frame.envelopeId(), VelocityEnvelopes.Stage.ROUTE,
                VelocityErrorCode.OVERLOADED, null, null, "dedup store full");
            return;
        }
        cache.pendingRequests.add(frame.envelopeId());
        List<VelocityRoutes.Destination> destinations;
        try {
            destinations = config.routes().resolve(route.channel());
        } catch (VelocityPayloadException failure) {
            metrics.increment(failure.code() == VelocityErrorCode.NO_ROUTE
                ? "no_route" : "ambiguous_route");
            resolveRouteFailure(sourceServer, cache, route.messageId(), key,
                failure.code(), null, null);
            return;
        }
        PendingRoute pending = new PendingRoute(key, route.messageId(), sourceServer,
            route.channel(), route.type(), route.message(), destinations, cache);
        pendingRoutes.put(key, pending);
        continuePreflight(pending);
    }

    private void handleDuplicateRoute(String sourceServer, VelocityFrame frame,
                                      RouteCache cache, UUID messageId) {
        RouteReply reply = cache.reply;
        if (reply == null) {
            cache.pendingRequests.add(frame.envelopeId());
            return;
        }
        sendRouteReply(sourceServer, frame.envelopeId(), reply);
        if (reply.ack()) {
            resendAliveResults(sourceServer, messageId, null, cache);
        }
    }

    private void continuePreflight(PendingRoute pending) {
        if (pending.resolved || closed) {
            return;
        }
        List<VelocityRoutes.Destination> destinations = pending.destinations;
        while (pending.index < destinations.size()) {
            VelocityRoutes.Destination destination = destinations.get(pending.index);
            String server = destination.server();
            String world = destination.worldOrNull();
            if (!transport.registeredServers().contains(server)) {
                metrics.increment("unknown_server");
                failRoute(pending, VelocityErrorCode.UNKNOWN_SERVER, server, world);
                return;
            }
            Optional<VelocitySessionCatalog.Session> session = catalog.session(server);
            if (!transport.isConnected(server) || session.isEmpty()) {
                metrics.increment("server_offline");
                failRoute(pending, VelocityErrorCode.SERVER_OFFLINE, server, world);
                return;
            }
            if (world != null && !session.get().worlds().contains(world)) {
                UUID queryEnvelope = sendEnvelope(server,
                    new VelocityEnvelopes.WorldQuery(world), true);
                if (queryEnvelope == null) {
                    metrics.increment("world.query.failed");
                    failRoute(pending, VelocityErrorCode.WORLD_QUERY_FAILED,
                        server, world);
                    return;
                }
                PendingWorldQuery query = new PendingWorldQuery(
                    pending, server, world, queryEnvelope);
                pending.query = query;
                pendingQueries.put(queryEnvelope, query);
                query.timer = scheduler.schedule(() -> onWorldQueryTimeout(query),
                    config.worldQueryTimeout().toMillis(), TimeUnit.MILLISECONDS);
                return;
            }
            try {
                VelocityEnvelopes.Deliver deliver = new VelocityEnvelopes.Deliver(
                    pending.messageId, pending.origin, pending.channel, pending.type,
                    world, pending.message);
                pending.payloads[pending.index] = VelocityEnvelopes.encode(deliver);
            } catch (VelocityPayloadException invalid) {
                if (invalid.code() == VelocityErrorCode.PAYLOAD_TOO_LARGE) {
                    metrics.increment("payload_too_large");
                }
                failRoute(pending, invalid.code(), server, world);
                return;
            }
            pending.index++;
        }
        finishPreflight(pending);
    }

    private void finishPreflight(PendingRoute pending) {
        if (pending.resolved || closed) {
            return;
        }
        int count = pending.destinations.size();
        VelocityDeliveryLedger.Reservation reservation;
        try {
            reservation = ledger.reserve(count, count);
        } catch (VelocityDeliveryLedger.LedgerException full) {
            if (full.code() == VelocityErrorCode.QUEUE_FULL) {
                metrics.increment("queue_full.outbound");
            } else {
                metrics.increment("overloaded.results");
            }
            failRoute(pending, full.code(), null, null);
            return;
        }
        List<VelocityDeliveryLedger.ResultSlotToken> tokens;
        try {
            tokens = ledger.commit(reservation);
            if (tokens.size() != count) {
                throw new VelocityDeliveryLedger.LedgerException(
                    VelocityErrorCode.INTERNAL_ERROR, "result token count mismatch");
            }
        } catch (VelocityDeliveryLedger.LedgerException failure) {
            try {
                if (reservation.state() == VelocityDeliveryLedger.ReservationState.OPEN) {
                    ledger.rollback(reservation);
                }
            } catch (VelocityDeliveryLedger.LedgerException ignored) {
                // Already rolled back by commit/expiry.
            }
            failRoute(pending, failure.code(), null, null);
            return;
        }

        RouteReply ack = new RouteReply(true, null, null, null, null);
        pending.cache.reply = ack;
        pending.resolved = true;
        pendingRoutes.remove(pending.key, pending);
        List<UUID> requestEnvelopeIds = List.copyOf(pending.cache.pendingRequests);
        pending.cache.pendingRequests.clear();
        for (UUID envelopeId : requestEnvelopeIds) {
            sendRouteReply(pending.origin, envelopeId, ack);
        }
        metrics.increment("route.accepted");

        // ACK has been handed to the transport first; then arm deliveries.
        for (int i = 0; i < count; i++) {
            VelocityRoutes.Destination destination = pending.destinations.get(i);
            String target = destination.server();
            String world = destination.worldOrNull();
            long now = clock.getAsLong();
            VelocityRetryTracker retry = new VelocityRetryTracker(
                config.retry(), false);
            byte[] payload = pending.payloads[i].clone();
            PendingDelivery delivery = new PendingDelivery(
                pending.origin, pending.messageId, target, world, payload,
                tokens.get(i), retry);
            pendingDeliveries.add(delivery);
            sendDeliveryAttempt(delivery);
        }
    }

    private void failRoute(PendingRoute pending, VelocityErrorCode code,
                           String target, String world) {
        if (pending.resolved) {
            return;
        }
        pending.resolved = true;
        pendingRoutes.remove(pending.key, pending);
        cancelQuery(pending);
        VelocityEnvelopes.Stage stage = VelocityEnvelopes.Stage.ROUTE;
        RouteReply reply = new RouteReply(false, code, target, world, code.name());
        pending.cache.reply = reply;
        List<UUID> requestEnvelopeIds = List.copyOf(pending.cache.pendingRequests);
        pending.cache.pendingRequests.clear();
        for (UUID envelopeId : requestEnvelopeIds) {
            sendNack(pending.origin, envelopeId, stage, code, target, world, code.name());
        }
        logger.debug("velocity proxy route rejected origin={0} messageId={1} target={2} code={3}",
            pending.origin, pending.messageId, target, code);
    }

    private void resolveRouteFailure(String origin, RouteCache cache, UUID messageId,
                                     VelocityKeys.ProxyRouteKey key,
                                     VelocityErrorCode code, String target, String world) {
        RouteReply reply = new RouteReply(false, code, target, world, code.name());
        cache.reply = reply;
        for (UUID envelopeId : cache.pendingRequests) {
            sendNack(origin, envelopeId, VelocityEnvelopes.Stage.ROUTE,
                code, target, world, code.name());
        }
        cache.pendingRequests.clear();
        logger.debug("velocity proxy route failed origin={0} messageId={1} code={2}",
            origin, messageId, code);
    }

    private void sendRouteReply(String origin, UUID replyTo, RouteReply reply) {
        if (reply.ack()) {
            sendAck(origin, replyTo, VelocityEnvelopes.Stage.ROUTE,
                reply.target(), reply.world(), false, VelocityEnvelopes.Counts.ZERO);
        } else {
            sendNack(origin, replyTo, VelocityEnvelopes.Stage.ROUTE,
                reply.code(), reply.target(), reply.world(), reply.detail());
        }
    }

    private void cancelQuery(PendingRoute pending) {
        PendingWorldQuery query = pending.query;
        if (query != null) {
            pending.query = null;
            pendingQueries.remove(query.queryEnvelopeId);
            cancel(query.timer);
        }
    }

    // ------------------------------------------------------------------
    // DELIVER retries and terminal outcome/RESULT creation
    // ------------------------------------------------------------------

    private void sendDeliveryAttempt(PendingDelivery delivery) {
        if (delivery.terminal || closed) {
            return;
        }
        if (!transport.isConnected(delivery.target)
                || catalog.session(delivery.target).isEmpty()) {
            metrics.increment("server_offline");
            finishDelivery(delivery, "TIMED_OUT", VelocityErrorCode.SERVER_OFFLINE);
            return;
        }
        long now = clock.getAsLong();
        // The pre-serialized DELIVER payload is sent verbatim; each attempt
        // gets a fresh frame header (envelopeId and nonce).
        UUID envelopeId = sendRawEnvelope(delivery.target, VelocityFrameType.DELIVER,
            true, delivery.payload);
        if (envelopeId != null) {
            deliveryAttempts.put(envelopeId, delivery);
        }
        metricAttempt(delivery.retry, "deliver", now);
        delivery.retry.onAttempt(now, 0.5);
        scheduleDelivery(delivery, now);
    }

    private void scheduleDelivery(PendingDelivery delivery, long now) {
        cancel(delivery.timer);
        if (delivery.terminal) {
            return;
        }
        long windowEnd = delivery.retry.startedAt() < 0
            ? saturatedAdd(now, config.retry().windowMillis())
            : saturatedAdd(delivery.retry.startedAt(), config.retry().windowMillis());
        if (now >= windowEnd || delivery.retry.timedOut(now)) {
            timeoutDelivery(delivery);
            return;
        }
        boolean attemptLeft = delivery.retry.hasAttemptLeft(now);
        long next = attemptLeft ? delivery.retry.nextAttemptAt() : windowEnd;
        long wake = Math.min(next, windowEnd);
        long delay = Math.max(1L, wake - now);
        delivery.timer = scheduler.schedule(() -> onDeliveryTimer(delivery),
            delay, TimeUnit.MILLISECONDS);
    }

    private synchronized void onDeliveryTimer(PendingDelivery delivery) {
        if (closed || delivery.terminal) {
            return;
        }
        long now = clock.getAsLong();
        long windowEnd = saturatedAdd(delivery.retry.startedAt(),
            config.retry().windowMillis());
        if (now >= windowEnd || delivery.retry.timedOut(now)) {
            timeoutDelivery(delivery);
            return;
        }
        if (delivery.retry.hasAttemptLeft(now)
                && now >= delivery.retry.nextAttemptAt()) {
            metrics.increment("retry.deliver");
            sendDeliveryAttempt(delivery);
        } else {
            scheduleDelivery(delivery, now);
        }
    }

    private void timeoutDelivery(PendingDelivery delivery) {
        VelocityErrorCode code = !transport.isConnected(delivery.target)
            || catalog.session(delivery.target).isEmpty()
            ? VelocityErrorCode.SERVER_OFFLINE : VelocityErrorCode.DELIVERY_FAILED;
        metrics.increment("timeout.delivery");
        finishDelivery(delivery, "TIMED_OUT", code);
    }

    private void finishDelivery(PendingDelivery delivery, String outcome,
                                VelocityErrorCode code) {
        if (delivery.terminal) {
            return;
        }
        delivery.terminal = true;
        cancel(delivery.timer);
        pendingDeliveries.remove(delivery);
        deliveryAttempts.values().removeIf(value -> value == delivery);
        try {
            ledger.completeQueuedSlots(1);
        } catch (VelocityDeliveryLedger.LedgerException failure) {
            metrics.increment("ledger.error.complete_queue");
        }
        UUID resultId = UUID.randomUUID();
        try {
            ledger.storeResult(delivery.token, resultId, delivery.messageId,
                delivery.target, delivery.world, outcome, code);
        } catch (VelocityDeliveryLedger.LedgerException failure) {
            try {
                ledger.releaseResultSlot(delivery.token);
            } catch (VelocityDeliveryLedger.LedgerException releaseFailure) {
                // The ledger was closed or the reservation already expired.
            }
            metrics.increment("ledger.error.store_result");
            logger.warn("velocity proxy result store failed messageId={0} code={1}",
                delivery.messageId, failure.code());
            return;
        }
        long now = clock.getAsLong();
        VelocityRetryTracker retry = new VelocityRetryTracker(
            config.retry(), config.resultsWindow().toMillis(), true);
        long expiresAt = saturatedAdd(now, config.resultsWindow().toMillis());
        ResultState state = new ResultState(resultId, delivery.messageId,
            delivery.origin, delivery.target, delivery.world, outcome, code,
            retry, expiresAt);
        results.put(resultId, state);
        metrics.increment("result." + outcome);
        logger.debug("velocity proxy result origin={0} target={1} messageId={2} outcome={3} code={4}",
            delivery.origin, delivery.target, delivery.messageId, outcome, code);
        sendResultAttempt(state);
    }

    // ------------------------------------------------------------------
    // RESULT / RESULT_ACK
    // ------------------------------------------------------------------

    private void sendResultAttempt(ResultState state) {
        if (state.terminal || closed) {
            return;
        }
        long now = clock.getAsLong();
        if (now >= state.expiresAtMillis) {
            expireResult(state);
            return;
        }
        UUID sent = sendEnvelope(state.origin, new VelocityEnvelopes.Result(
            state.resultId, state.messageId, state.target, state.world,
            state.outcome, state.code), true);
        if (sent != null) {
            state.lastEnvelopeId = sent;
        }
        state.retry.onAttempt(now, 0.5);
        long next = Math.min(state.retry.nextAttemptAt(), state.expiresAtMillis);
        long delay = Math.max(1L, next - now);
        state.timer = scheduler.schedule(() -> onResultTimer(state),
            delay, TimeUnit.MILLISECONDS);
    }

    private synchronized void onResultTimer(ResultState state) {
        if (closed || state.terminal) {
            return;
        }
        long now = clock.getAsLong();
        if (now >= state.expiresAtMillis) {
            expireResult(state);
            return;
        }
        if (now >= state.retry.nextAttemptAt()) {
            metrics.increment("retry.result");
            sendResultAttempt(state);
        } else {
            long delay = Math.max(1L,
                Math.min(state.retry.nextAttemptAt(), state.expiresAtMillis) - now);
            state.timer = scheduler.schedule(() -> onResultTimer(state),
                delay, TimeUnit.MILLISECONDS);
        }
    }

    private void expireResult(ResultState state) {
        if (state.terminal) {
            return;
        }
        state.terminal = true;
        cancel(state.timer);
        results.remove(state.resultId);
        ledger.pruneExpiredResults();
        metrics.increment("RESULT_EXPIRED_UNACKED");
        logger.debug("velocity proxy result expired unacked resultId={0} origin={1}",
            state.resultId, state.origin);
    }

    private void resendAliveResults(String origin, UUID messageId, String target,
                                    RouteCache cache) {
        for (ResultState state : new ArrayList<>(results.values())) {
            if (state.terminal || !state.origin.equals(origin)) {
                continue;
            }
            if (messageId != null && !state.messageId.equals(messageId)) {
                continue;
            }
            if (target != null && !state.target.equals(target)) {
                continue;
            }
            long now = clock.getAsLong();
            if (now >= state.expiresAtMillis) {
                expireResult(state);
                continue;
            }
            UUID sent = sendEnvelope(state.origin, new VelocityEnvelopes.Result(
                state.resultId, state.messageId, state.target, state.world,
                state.outcome, state.code), true);
            if (sent != null) {
                state.lastEnvelopeId = sent;
                metrics.increment("result.duplicate_resend");
            }
        }
    }

    private void handleAck(String sourceServer, VelocityEnvelopes.Ack ack) {
        if (!"delivery".equals(ack.stage())) {
            metrics.increment("ack.unexpected." + ack.stage());
            return;
        }
        PendingDelivery delivery = deliveryAttempts.get(ack.replyTo());
        if (delivery == null || delivery.terminal) {
            metrics.increment("LATE_ACK");
            return;
        }
        if (!sourceServer.equals(delivery.target)
                || ack.target() == null
                || !ack.target().equals(delivery.target)) {
            metrics.increment("ack.invalid_target");
            return;
        }
        if (!Objects.equals(ack.world(), delivery.world)) {
            metrics.increment("ack.invalid_world");
            return;
        }
        metrics.increment("ack.delivery");
        if (ack.counts().failed() != 0 || ack.counts().discarded() != 0) {
            finishDelivery(delivery, "REJECTED", VelocityErrorCode.DELIVERY_FAILED);
            return;
        }
        finishDelivery(delivery, ack.duplicate() ? "DUPLICATE" : "DELIVERED", null);
    }

    private void handleNack(String sourceServer, VelocityEnvelopes.Nack nack) {
        if ("delivery".equals(nack.stage())) {
            PendingDelivery delivery = deliveryAttempts.get(nack.replyTo());
            if (delivery == null || delivery.terminal) {
                metrics.increment("late_nack.delivery");
                return;
            }
            if (!sourceServer.equals(delivery.target)) {
                metrics.increment("nack.invalid_target");
                return;
            }
            metrics.increment("nack.delivery");
            finishDelivery(delivery, "REJECTED", nack.code());
            return;
        }
        if ("query".equals(nack.stage())) {
            PendingWorldQuery query = pendingQueries.remove(nack.replyTo());
            if (query == null || query.route.resolved) {
                metrics.increment("late_nack.query");
                return;
            }
            if (!sourceServer.equals(query.server)) {
                metrics.increment("nack.invalid_target");
                return;
            }
            cancel(query.timer);
            query.route.query = null;
            metrics.increment("nack.query");
            failRoute(query.route, VelocityErrorCode.WORLD_QUERY_FAILED,
                query.server, query.world);
            return;
        }
        metrics.increment("nack." + nack.stage());
    }

    private void handleResultAck(String sourceServer,
                                 VelocityEnvelopes.ResultAck ack) {
        ResultState state = results.get(ack.resultId());
        if (state == null || state.terminal
                || !state.origin.equals(sourceServer)
                || !state.messageId.equals(ack.messageId())
                || !state.target.equals(ack.target())
                || !Objects.equals(state.world, ack.world())) {
            metrics.increment("LATE_RESULT_ACK");
            return;
        }
        VelocityDeliveryLedger.ResultAckResult ledgerResult =
            ledger.acknowledgeResult(ack.resultId());
        if (ledgerResult != VelocityDeliveryLedger.ResultAckResult.ACKNOWLEDGED) {
            metrics.increment("LATE_RESULT_ACK");
            return;
        }
        state.terminal = true;
        cancel(state.timer);
        results.remove(ack.resultId());
        metrics.increment("result.ack");
        logger.debug("velocity proxy result ack resultId={0} origin={1}",
            ack.resultId(), sourceServer);
    }

    // ------------------------------------------------------------------
    // Server disconnection and shutdown
    // ------------------------------------------------------------------

    private synchronized void processDisconnected(String server) {
        if (closed) {
            return;
        }
        metrics.increment("server.disconnected");
        catalog.disconnect(server);
        for (PendingWorldQuery query : new ArrayList<>(pendingQueries.values())) {
            if (query.server.equals(server)) {
                pendingQueries.remove(query.queryEnvelopeId);
                cancel(query.timer);
                query.route.query = null;
                failRoute(query.route, VelocityErrorCode.WORLD_QUERY_FAILED,
                    query.server, query.world);
            }
        }
        for (PendingRoute route : new ArrayList<>(pendingRoutes.values())) {
            if (route.origin.equals(server)) {
                failRoute(route, VelocityErrorCode.CLIENT_DISCONNECTED, null, null);
            }
        }
        for (PendingDelivery delivery : new ArrayList<>(pendingDeliveries)) {
            if (delivery.target.equals(server)) {
                finishDelivery(delivery, "TIMED_OUT", VelocityErrorCode.SERVER_OFFLINE);
            }
        }
        logger.debug("velocity proxy server disconnected server={0}", server);
    }

    @Override
    public void close() {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            for (PendingWorldQuery query : pendingQueries.values()) {
                cancel(query.timer);
            }
            pendingQueries.clear();
            pendingRoutes.clear();
            for (PendingDelivery delivery : pendingDeliveries) {
                cancel(delivery.timer);
            }
            pendingDeliveries.clear();
            deliveryAttempts.clear();
            for (ResultState state : results.values()) {
                cancel(state.timer);
            }
            results.clear();
        }
        inbound.shutdownNow();
        scheduler.shutdownNow();
        try {
            transport.close();
        } catch (RuntimeException failure) {
            logger.warn("velocity proxy transport close failed: {0}",
                failure.getClass().getSimpleName());
        }
        routeDedup.close();
        ledger.close();
        catalog.clear();
        codec.clearReplayCache();
        codec.close();
        try {
            inbound.awaitTermination(2, TimeUnit.SECONDS);
            scheduler.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void cancel(ScheduledFuture<?> future) {
        if (future != null) {
            future.cancel(false);
        }
    }

    private static long saturatedAdd(long base, long delta) {
        return base > Long.MAX_VALUE - delta ? Long.MAX_VALUE : base + delta;
    }

    private static void metricAttempt(VelocityRetryTracker retry, String name, long now) {
        if (retry.attempts() > 0) {
            Metrics.recordSyncSent("velocity-proxy", "retry-" + name);
        }
    }

    // ------------------------------------------------------------------
    // Low-level outbound helpers
    // ------------------------------------------------------------------

    private UUID sendEnvelope(String target, VelocityEnvelopes.Envelope envelope,
                              boolean request) {
        byte[] payload;
        try {
            payload = VelocityEnvelopes.encode(envelope);
        } catch (VelocityPayloadException invalid) {
            metrics.increment("payload.encode_failed");
            metrics.increment("error." + invalid.code().name());
            return null;
        }
        return sendRawEnvelope(target, envelope.frameType(), request, payload);
    }

    private UUID sendRawEnvelope(String target, VelocityFrameType type,
                                 boolean request, byte[] payload) {
        try {
            VelocityFrame frame = codec.create(type, request, !request, payload);
            byte[] encoded = codec.encode(frame);
            transport.send(target, encoded);
            metrics.increment("frames.sent");
            metrics.increment("frames.sent." + type.name());
            return frame.envelopeId();
        } catch (TransportException failure) {
            metrics.increment("frames.send_failed");
            metrics.increment("frames.send_failed." + type.name());
            if (failure.getMessage() != null
                    && failure.getMessage().startsWith("SERVER_OFFLINE")) {
                metrics.increment("no_carrier");
            }
            return null;
        } catch (RuntimeException failure) {
            metrics.increment("frames.send_failed");
            return null;
        }
    }

    private void sendAck(String target, UUID replyTo, VelocityEnvelopes.Stage stage,
                         String ackTarget, String world, boolean duplicate,
                         VelocityEnvelopes.Counts counts) {
        sendEnvelope(target, new VelocityEnvelopes.Ack(
            replyTo, stage.wire(), ackTarget, world, duplicate, counts), false);
        metrics.increment("ack." + stage.wire());
    }

    private void sendNack(String target, UUID replyTo, VelocityEnvelopes.Stage stage,
                          VelocityErrorCode code, String nackTarget, String world,
                          String detail) {
        if (target == null || target.isBlank()) {
            return;
        }
        String safeDetail = detail == null ? code.name() : detail;
        if (safeDetail.length() > 512) {
            safeDetail = safeDetail.substring(0, 512);
        }
        sendEnvelope(target, new VelocityEnvelopes.Nack(
            replyTo, stage.wire(), code, nackTarget, world, safeDetail), false);
        metrics.increment("nack." + stage.wire());
        metrics.increment("error." + code.name());
    }
}
