package me.majhrs16.suite.syncvelocity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Proxy-side session and world catalog state.
 *
 * <p>At most one active session per server; revisions are monotone per session
 * and older/equal catalogs are ignored. The authoritative world check still
 * happens on the backend at delivery time.</p>
 */
public final class VelocitySessionCatalog {

    public record Session(String server, UUID sessionId, long revision,
                          Set<String> worlds) {
        public Session {
            worlds = Set.copyOf(worlds);
        }
    }

    private final LongSupplier clock;
    private final Map<String, Session> sessions = new LinkedHashMap<>();

    public VelocitySessionCatalog(LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public synchronized VelocityEnvelopes.RegisterAck register(
            String sourceServer, VelocityEnvelopes.Register register)
            throws VelocityPayloadException {
        String server = VelocityEnvelopes.name(sourceServer, "server");
        if (register.maxVersion() < 1 || register.minVersion() > 1) {
            throw new VelocityPayloadException(VelocityErrorCode.UNSUPPORTED_VERSION,
                "protocol version 1 not in range");
        }
        if (!"v1".equals(register.messageCodec())) {
            throw new VelocityPayloadException(VelocityErrorCode.UNSUPPORTED_CAPABILITY,
                "unsupported message capability");
        }
        Session existing = sessions.get(server);
        if (existing != null) {
            if (!existing.sessionId().equals(register.sessionId())) {
                throw new VelocityPayloadException(VelocityErrorCode.CONFLICT,
                    "server already has an active session");
            }
            return new VelocityEnvelopes.RegisterAck(
                existing.sessionId(), server, clock.getAsLong());
        }
        sessions.put(server, new Session(
            server, register.sessionId(), register.revision(), Set.copyOf(register.worlds())));
        return new VelocityEnvelopes.RegisterAck(
            register.sessionId(), server, clock.getAsLong());
    }

    public synchronized boolean applyCatalog(String sourceServer,
                                              VelocityEnvelopes.WorldCatalog catalog)
            throws VelocityPayloadException {
        Session session = requireSession(sourceServer, catalog.sessionId());
        if (Long.compareUnsigned(catalog.revision(), session.revision()) <= 0) {
            return false;
        }
        sessions.put(session.server(), new Session(
            session.server(), session.sessionId(), catalog.revision(),
            Set.copyOf(catalog.worlds())));
        return true;
    }

    public synchronized VelocityEnvelopes.WorldReport worldReport(
            String sourceServer, UUID sessionId, UUID replyTo, String world)
            throws VelocityPayloadException {
        Session session = requireSession(sourceServer, sessionId);
        String checkedWorld = VelocityEnvelopes.world(world, "world");
        return new VelocityEnvelopes.WorldReport(
            replyTo, checkedWorld, session.worlds().contains(checkedWorld),
            session.revision());
    }

    /**
     * Applies an authoritative {@code WORLD_REPORT} result to the discovery
     * snapshot of the source session. The report never overrides the final
     * backend validation, but keeps later route preflight from querying a
     * world that was just confirmed loaded or unloaded.
     */
    public synchronized void applyWorldReport(String sourceServer, String world,
                                              boolean loaded, long revision)
            throws VelocityPayloadException {
        Session session = sessions.get(sourceServer);
        if (session == null) {
            throw new VelocityPayloadException(VelocityErrorCode.NOT_REGISTERED,
                "session is not registered");
        }
        String checked = VelocityEnvelopes.world(world, "world");
        java.util.Set<String> worlds = new java.util.LinkedHashSet<>(session.worlds());
        if (loaded) {
            worlds.add(checked);
        } else {
            worlds.remove(checked);
        }
        long nextRevision = Long.compareUnsigned(revision, session.revision()) > 0
            ? revision : session.revision();
        sessions.put(session.server(), new Session(
            session.server(), session.sessionId(), nextRevision, worlds));
    }

    public synchronized Optional<Session> session(String server) {
        return Optional.ofNullable(sessions.get(server));
    }

    public synchronized Optional<Set<String>> loadedWorlds(String server) {
        Session session = sessions.get(server);
        return session == null ? Optional.empty() : Optional.of(session.worlds());
    }

    public synchronized Optional<Session> disconnect(String server) {
        return Optional.ofNullable(sessions.remove(server));
    }

    public synchronized Set<String> activeServers() {
        return Set.copyOf(sessions.keySet());
    }

    public synchronized void clear() {
        sessions.clear();
    }

    private Session requireSession(String sourceServer, UUID sessionId)
            throws VelocityPayloadException {
        Session session = sourceServer == null ? null : sessions.get(sourceServer);
        if (session == null || !session.sessionId().equals(sessionId)) {
            throw new VelocityPayloadException(VelocityErrorCode.NOT_REGISTERED,
                "session is not registered");
        }
        return session;
    }
}
