# sync-velocity-core — neutral Velocity sink

`sync-velocity-core` is the **application** side of the Velocity edge. It owns the
queue, retry policy, channel/type mapping, payload codec, metrics and health.
It contains no Velocity API types.

The Velocity API lives in the plugin adapter:

| Package | Technology | Role |
|---------|------------|------|
| [`host-velocity`](../../../../docs/prompts/diseno/velocity.md) | Velocity API 3.4 | Plataforma Velocity (planificado; contrato en `velocity.md`) |

The neutral package activates without an adapter. It listens for
`ModuleActivatedEvent`/`ModuleDeactivatedEvent` and attaches/detaches the sink
when a matching `VelocityConnectionFactory` appears or disappears.

---

## 1. Responsibilities

- Build the plugin-message payload from a neutral `Message`.
- Resolve target servers from static config, wildcard, regex or message type.
- Queue failed sends and retry with exponential backoff.
- Verify the shared secret on inbound payloads.
- Expose metrics and health.
- Publish `proxy.info`, `mapping.resolve`, `queue.purge`, `queue.inspect` and `adapter.reconnect` as native actions.
- Never import `com.velocitypowered`.

## 2. Non-responsibilities

- No Velocity channel registration or event listener.
- No Minecraft/Paper/Bukkit code.
- No routing decisions: `iflow` decides what to sync.
- No proxy lifecycle: the plugin adapter owns `ProxyInitializeEvent` and
  `ProxyShutdownEvent`.

---

## 3. Components

| Component | Role |
|-----------|------|
| `VelocitySink` | Neutral `SyncSink`: encode/decode, mapping, retry, metrics, health, surface and native action dispatch. |
| `VelocityConfig` | Loads `config/sync-velocity-core/config.yml`; no Velocity types. |
| `SyncVelocityActivator` | Resolves `SyncBus` + `VelocityConnectionFactory`, hot attach/detach. |
| `SyncVelocityModule` | Legacy kernel descriptor, kept for the kernel graph. |

Ports in `core-api` (`me.majhrs16.suite.api.velocity`):

| Type | Role |
|------|------|
| `VelocityConnection` | Adapter contract: `start`, `stop`, `servers`, `send`. |
| `VelocityConnectionFactory` | Adapter discovery by `name()`. |
| `VelocitySettings` | Channel and subchannel names. |
| `VelocityListener` | Inbound payload callback. |

---

## 4. Configuration

Canonical path: `config/sync-velocity-core/config.yml`. The flat
`sync/velocity.yml` layout is ignored.

```yaml
enabled: true
transport: velocity
channel: "textformatter:velocity"
subchannel: "textformatter"
secret: "optional-shared-secret"
servers: ["lobby", "survival"]
mapping: "* -> chat.hub; type:CHAT -> global"
dynamic-discovery: true
retry-initial-delay: 5s
retry-max-delay: 5m
retry-multiplier: 2.0
max-retries: 10
max-queue-size: 10000
queue-drain-timeout: 30s
metrics-interval: 1m
```

Mapping syntax:

- `source -> target` — exact channel match.
- `regex:pattern -> target` — regex match on channel.
- `type:CHAT -> target` — match by message type.
- `* -> target` — wildcard.
- Multiple rules separated by `;`.

`transport` must match a factory registered by an installed adapter. If it is
absent, the package stays active without a sink and logs the available names.

---

## 5. Lifecycle

```text
SyncVelocityActivator.start()
  → find SyncBus
  → load config
  → subscribe to ModuleActivatedEvent / ModuleDeactivatedEvent
  → tryAttach()
      → find VelocityConnectionFactory by name
      → new VelocitySink(connection, config, settings, logger)
      → bus.register(sink)
          → sink.start()
              → connection.start(listener)   (adapter registers channel)
```

`stop()` unsubscribes and unregisters the sink. `VelocitySink.stop()` drains the
queue, stops the adapter connection and shuts down its daemon executors.
`adapter.reconnect` restarts the existing adapter connection in place without
discarding queued retries; a failed restart leaves the transport disconnected,
reports `DOWN`/`Adapter disconnected` and returns `HostFailure`, and a later
reconnect can recover.

---

## 6. Native actions

`VelocitySink.surface()` publishes the LCM plus five native actions. `invoke()`
requires a `Principal.Program`: `Principal.Official` receives `Denied` and only
reaches the LCM. A stopped, disabled or shutting-down sink returns
`HostFailure`; `send(Message)` on a disabled sink throws `IOException` instead
of silently dropping the message.

| Action | Kind | Arguments | Result |
|---|---|---|---|
| `proxy.info` | `READ` | none | `Ok` with channel, transport, servers, queue and health |
| `mapping.resolve` | `READ` | `channel` (`STRING`, required), optional `type` (`STRING`) | `Ok` with the resolved `targets` |
| `queue.purge` | `DESTRUCTIVE` | none | `Ok` with the number of purged entries |
| `queue.inspect` | `READ` | none | `Ok` with queue size, max size and payload-free entry snapshots |
| `adapter.reconnect` | `WRITE` | none | `Ok` with the refreshed `proxy.info` fields, `reconnected` and `previousQueueSize` |

`proxy.info` never exposes the shared secret and reports `adapterConnected` from
the real transport state. `mapping.resolve` applies the same rules as `send`:
exact channel, `regex:`, `type:` and `*`, then the static server list or dynamic
discovery; `type` defaults to `CUSTOM` and a missing or blank `channel` returns
`InvalidArgument` without resolving anything. `queue.purge` drops queued retries
and reports how many entries it removed. `queue.inspect` lists each queued entry
with `server`, `retryCount`, `created`, `nextRetry` and `ready`; it never exposes
the payload or the shared secret. `adapter.reconnect` stops and starts the
adapter connection with the same inbound listener, keeps queued retries, and
returns the refreshed proxy info plus `reconnected=true` and
`previousQueueSize`; if restarting fails, the sink remains running with the
transport disconnected and the action returns `HostFailure`.

---

## 7. Tests

`VelocitySinkTest` uses `FakeConnection`; no proxy and no network:

- start/stop idempotence and restart after stop;
- disabled config does not touch the transport and rejects `send`;
- mapped send;
- retry queue, `queue.purge` and payload-free `queue.inspect`;
- `adapter.reconnect` preserving the queue, sending after reconnect, explicit
  failure with `DOWN`/`Adapter disconnected` and retry recovery;
- secret verification;
- health, metrics and `proxy.info` with `adapterConnected`;
- `mapping.resolve` with wildcard and type rules;
- surface, `Denied` for `Principal.Official`, `Unsupported` and stopped sinks;
- config validation.

`PackageRuntimeTest.installsNeutralVelocityPackageWithATransportAdapter`
installs the real package ZIP before a fake adapter package, verifies hot
attach, adapter unload and package unload.

---

## 8. Related modules

- [core-api](../../../core/api/README.md) — ports and suite contracts
- [sync-bus](../../bus/README.md) — sink lifecycle and fan-out
- [sync-common](../../common/README.md) — YAML/config path helpers
- [host-velocity](../../../../docs/prompts/diseno/velocity.md) — plataforma Velocity (planificada)
