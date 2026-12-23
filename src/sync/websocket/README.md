# sync-websocket — WebSocket Sync Server

> **Purpose**: Implements `SyncConnector` SPI as a **WebSocket server** for real-time cross-server message sync. Provides endpoints `/ws/chat`, `/ws/events`, `/ws/sync`, `/ws/logs` with subscription management, auth token, rate limiting, and log streaming.

---

## 1. Responsibilities

- **WebSocket server** — binds to configurable address/port (default 127.0.0.1:9092)
- **Subscription management** — clients subscribe to paths (`/ws/chat`, `/ws/events`, `/ws/sync`, `/ws/logs`)
- **Native action surface** — `path.broadcast`, `client.info`, `client.close`, `client.subscribe` and `client.unsubscribe`, executed through the sink and mapped to an explicit `SyncResult`
- **Auth token required** — rejects connections without valid token (config `token`)
- **Rate limiting** — fixed-window 100 msg/s per connection (recovers under sustained load)
- **Message framing** — uses `MessageCodec` for JSON encoding
- **Log streaming** — `/ws/logs` endpoint streams server logs
- **Module registration** — `SyncWebSocketActivator` registers the sink with the running bus

---

## 2. Non-Responsibilities

- **No WebSocket client** — server only
- **No message routing** — the iFlow engine decides what to sync
- **No platform-specific code** — pure Java, uses `org.java_websocket`

---

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | `SyncConnector`, `SyncBus`, `SyncListener`, `Message`, `SuiteLogger`, `Metrics` facade |
| `sync-common` | Compile | `WebSocketSyncConfig` YAML reader (`DEPENDENCY` package) |
| `transport` | Compile | `MessageCodec` for JSON encoding (`DEPENDENCY` package) |
| `org.java-websocket` | Compile | WebSocket server implementation (host classpath until F8) |
| `gson` / `org.json` | Compile | JSON handling (host classpath until F8) |

---

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| module runtime | Activates `SyncWebSocketActivator` from the `sync-websocket` ZIP |
| `SyncBus` | Receives the `websocket` sink when its config is usable |
| `host-bukkit` / `host-fabric` | Legacy wiring until F4b |

---

## 5. Main Components

| Component | Role |
|-----------|------|
| `WebSocketSyncSink` | `SyncConnector` impl: `org.java_websocket.server.WebSocketServer`, subscriptions, auth, rate limiting, surface and native action dispatch |
| `WebSocketSyncConfig` | Reads `config/sync-websocket/config.yml` |
| `SyncWebSocketActivator` | Registers/unregisters the sink with the running bus |
| `SyncWebSocketModule` | Legacy kernel descriptor publishing the `sync-connector` and `websocket-server` capabilities |

---

## 6. Data Flow

```text
SyncConnector.send(message)
         ↓
MessageCodec.toJson(message) → JSON string
         ↓
WebSocketSyncSink.broadcastToPath(path, json)
         ↓
All subscribed clients receive message

SyncBus.invoke(SyncCall)
         ↓
WebSocketSyncSink.invoke(call)
         ↓
path.broadcast     → {"type":"broadcast","path":...,"payload":{...}} to subscribers
client.info        → in-memory counters and opaque connection ids (no addresses, no token)
client.close       → close one concrete connection (code 1000)
client.subscribe   → add one subscription and notify the client
client.unsubscribe → remove one subscription and notify the client
```

### Native actions

`WebSocketSyncSink.surface()` publishes the LCM plus five native actions.
`invoke()` requires a `Principal.Program` for all of them: `Principal.Official`
receives `Denied` and only reaches the LCM. A stopped sink returns
`HostFailure` without touching the network.

| Action | Kind | Arguments | Result |
|---|---|---|---|
| `path.broadcast` | `WRITE` | `path` (`STRING`, required), `payload` (`OBJECT`, required) | `Ok` with `path` and `delivered` count |
| `client.info` | `READ` | optional `path` (`STRING`) | `Ok` with connection/subscription counters and opaque `connectionIds` |
| `client.close` | `WRITE` | `client` (`STRING`, required), optional `reason` (`STRING`) | `Ok` with `client` and `closed`, or `NotFound` |
| `client.subscribe` | `WRITE` | `client` (`STRING`, required), `path` (`STRING`, required) | `Ok` with `client`, `path`, `subscribed` and `changed`, or `NotFound` |
| `client.unsubscribe` | `WRITE` | `client` (`STRING`, required), `path` (`STRING`, required) | `Ok` with `client`, `path`, `subscribed` and `changed`, or `NotFound` |

`path.broadcast` accepts `/ws/chat`, `/ws/events` and `/ws/sync`. `/ws/logs`
is reserved for the diagnostics channel (`sendLog`) and is not reachable
through the action surface. The payload is wrapped in a self-describing
envelope and limited to 64 KiB. Invalid paths, a missing or non-object
payload, non-string keys, non-finite numbers and unsupported value types
return `InvalidArgument` without sending anything.

`client.info` reports the sink name, running flag, bound port, total clients,
the sorted opaque `connectionIds` and the subscriber count per endpoint (or for
one endpoint when `path` is given). Ids are `client-N` values assigned per
start; `client.close` and the remote subscription actions accept only these
ids. `client.close` closes one open connection with code 1000 and the optional
reason (default `Closed by action`, maximum 123 UTF-8 bytes), detaches it from
subscriptions and returns `NotFound` for an unknown or already closed id. The
remote subscribe/unsubscribe actions update one connection's subscription and
send the existing `subscribed`/`unsubscribed` JSON notice when the state
changes; `changed` is `false` for an idempotent repeat. A later broadcast only
reaches the remaining subscribers. None of these actions exposes client
addresses, the token or another client's subscription paths.

### Lifecycle

`start()` builds a fresh `WebSocketServer`, waits until the selector thread is
ready and fails explicitly when the token is missing, the bind fails or the
startup times out. `stop()` closes the clients, clears subscriptions and
releases the server. `org.java_websocket` does not allow starting the same
server twice, so a bus restart creates a new instance instead of reusing the
closed one; `WebSocketSyncSinkTest.restartsAfterStop` guards that regression.
The configured port `0` binds an ephemeral port, which is only used by tests.

**Config** (`config/sync-websocket/config.yml`):
```yaml
enabled: true
port: 9092
bind: "127.0.0.1"   # default localhost for security
token: "secret"     # REQUIRED - no token = refused to start
```

The activator reads the file from its module config directory. An enabled file
without token is skipped with a log line; the package still activates.

```bash
./gradlew :src:sync-websocket:test
```

`PackageRuntimeTest.installsSyncWebSocketPackageAndRegistersConfiguredSink`
installs the real `sync-common`, `transport`, `sync-bus` and `sync-websocket`
packages on a free port, verifies the sink is registered, then unloads it and
checks that the running bus is empty.

`WebSocketSyncSinkTest` covers the published surface, a real client receiving
`path.broadcast` and routed `send` messages, `client.info` counters and opaque
ids without secrets, closing one selected connection while the other remains
usable, remote subscribe/unsubscribe with protocol notices and idempotent
repeats, `NotFound` for unknown clients, invalid management arguments,
`Denied` for `Principal.Official`, `Unsupported`, a stopped sink, a missing
token and the `stop()` → `start()` restart regression.

---

## 7. Entry Points

| Entry Point | Location | Called By |
|-------------|----------|-----------|
| `SyncWebSocketActivator` | `SyncWebSocketActivator.java` | Module runtime |
| `SyncWebSocketModule` | `SyncWebSocketModule.java` | Legacy kernel descriptor |

---

## 8. Extension Points

- **Custom endpoints** — add paths to `SyncWebSocketServer.onOpen()`
- **Message filtering** — extend subscription logic per-path
- **Metrics** — uses the neutral `Metrics.recordSyncSent("websocket", ...)` facade; the observability package installs the Prometheus sink when active

---

## 9. Exploration Path

```
1. WebSocketSyncSink.java           → SyncConnector implementation (server, surface, lifecycle)
2. WebSocketSyncSink.SyncWebSocketServer → WebSocket server logic (inner class)
3. WebSocketSyncConfig.java         → Module config schema
4. SyncWebSocketActivator.java      → Package lifecycle and bus registration
```

---

## 10. Related Modules

- [core-api](../../core/api/README.md) — `SyncConnector`, `SyncBus`, `SyncListener`, `Message` SPIs, `Metrics` facade
- [sync-common](../common/README.md) — YAML reader and config paths (`DEPENDENCY`)
- [sync-bus](../bus/README.md) — Fan-out bus that owns the sink
- [transport](../../core/transport/README.md) — `MessageCodec` (for framing)
- [sync-socket](../socket/README.md) — TCP/UDP sync (similar pattern)

---

## 11. Security Fixes (Audit 2026-09-28)

| Fix | Issue | Location |
|-----|-------|----------|
| **V-01** | Bind 0.0.0.0 + optional auth | Now binds `127.0.0.1` by default; requires token (refuses start if empty) |
| **B-06** | Rate limit never recovers under load | Fixed-window rate limiting (per-connection, resets every second) |
| **M-10** | Port sanitization bug | Constructor uses sanitized `this.port` in `InetSocketAddress` |