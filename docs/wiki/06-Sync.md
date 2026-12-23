# Sync System

## Overview

The sync layer bridges Minecraft chat and typed server events to external
platforms. A `sync-bus` implementation publishes each sink's action surface,
delivers `message.send` to every registered backend, delivers the rendered
`message.deliver` envelope to the selected backends and executes native actions
per backend; each sink can also push inbound messages back through the neutral
pipeline.

```
Minecraft event
      │
      ▼
SyncEventProcessor  (channel selection, translation gating)
      │
      ▼
MessageDispatch ──► host pipeline (format, translate, iFlow)
      │
      ▼
SyncBus.deliver(envelope)  ──► message.deliver (LCM)
      ├─► DiscordSink
      ├─► TelegramSink
      ├─► HttpSink
      ├─► TcpSink / UdpSink
      ├─► Velocity federation (proxy/client)
      ├─► WebSocketSink
      └─► BukkitSink / FabricSink ──► LocalDelivery (host)
```

`sync-bukkit` and `sync-fabric` are full sinks, not only event listeners. They
publish the `bukkit`/`fabric` backends, so `sync.bukkit` and `sync.fabric` are
valid `outputs` targets. Their physical delivery goes through the host
`LocalDelivery` port: the sink receives the rendered envelope and the host
delivers each unit to its recipient. A local sink rejects `message.send` with
`Unsupported` because the local path needs the per-recipient units; without the
port it returns `HostFailure` instead of pretending success.

## Configuration paths

Each sync package owns a directory under `config/`. The flat `sync/` directory
is an editor-project convention; the runtime never reads it.

| Sink | Canonical file |
|------|----------------|
| Bus | `config/sync-bus/config.yml` |
| Discord | `config/sync-discord/config.yml` |
| Telegram | `config/sync-telegram/config.yml` |
| HTTP/webhook | `config/sync-http/config.yml` |
| TCP | `config/sync-socket/tcp.yml` |
| UDP | `config/sync-socket/udp.yml` |
| Velocity proxy | `config/sync-velocity-proxy/config.yml` |
| Velocity backend | `config/sync-velocity-client/config.yml` |
| WebSocket | `config/sync-websocket/config.yml` |
| Bukkit events | `config/sync-bukkit/config.yml` |
| Fabric events | `config/sync-fabric/config.yml` |

All files declare `config-version: 1.0` at the root. A file without it is
rejected with `version de configuracion no identificada (archivo editado o
corrupto?)`; the sink reports the error and does not start.

## Discord

```yaml
# config/sync-discord/config.yml
enabled: true
token: "YOUR_BOT_TOKEN"
channel: 123456789012345678
format: "{sender}: {content}"
transport: jda                 # jda | jdk
intents:
  - GUILD_MESSAGES
  - MESSAGE_CONTENT
config-version: 1.0
```

Create a bot at <https://discord.com/developers/applications>, enable the
`MESSAGE_CONTENT` intent and invite it with read/send permissions. `channel` is
the Discord snowflake used for inbound/outbound chat.

## Telegram

```yaml
# config/sync-telegram/config.yml
enabled: true
token: "YOUR_BOT_TOKEN"
chatId: -1001234567890        # Negative for groups
config-version: 1.0
```

Create the bot with BotFather and add it to the target group. The current parser
reads `enabled`, `token` and `chatId`; there is no Telegram command bridge in the
integrated core.

## HTTP/webhook

```yaml
# config/sync-http/config.yml
enabled: true
outboundUrl: "https://your-server.com/hook"
inboundPort: 8080
inboundPath: "/hook"
bind: "127.0.0.1"
authToken: ""
hmacSecret: ""
config-version: 1.0
```

`outboundUrl` receives POSTed messages. The inbound listener binds to
`bind:inboundPort` and serves `inboundPath`. `authToken` and `hmacSecret` are
optional validation secrets; use TLS at the reverse proxy when exposing the
endpoint publicly.

## TCP/UDP

```yaml
# config/sync-socket/tcp.yml
enabled: true
remoteHost: "127.0.0.1"
remotePort: 9093
localPort: 9094
config-version: 1.0
```

```yaml
# config/sync-socket/udp.yml
enabled: false
remoteHost: "127.0.0.1"
remotePort: 9093
localPort: 9094
config-version: 1.0
```

TCP is ordered and at-least-once; UDP is best-effort and unordered. Both use the
neutral message serialization. Keep the ports open only on trusted networks.

## Velocity

La federación ADR-039 usa módulos separados y neutrales:

- `host-velocity`: único módulo que importa `com.velocitypowered`; arranca
  `SuiteRuntime`, expone `PlatformPorts`, `VelocityProxyTransport` real y
  falla explícitamente en entrega local/permisos.
- `sync-velocity-core`: protocolo neutral (`TSV1`), HMAC-SHA-256, replay,
  envelopes estrictos, catálogo de sesiones, rutas exactas, dedup
  multi-mundo, reintentos, ledger atómico y motores proxy/backend.
- `sync-velocity-proxy`: rol proxy en `host-velocity`; valida
  `config/sync-velocity-proxy/config.yml`, atiende `REGISTER`/catálogo,
  resuelve rutas por lista explícita, hace preflight `WORLD_QUERY`, reserva
  cola, entrega con `DELIVER`, genera `RESULT` y confirma `RESULT_ACK`.
- `sync-velocity-client`: rol backend; publica el sink neutral `velocity`,
  valida `config/sync-velocity-client/config.yml`, registra su identidad y
  catálogo de mundos, deduplica por `(origin, remoteMessageId, targetWorld)`,
  despacha con `Direction.world` y solo confirma `ACK` cuando el outcome es
  `READY` con `failed==0`, `discarded==0` y un `SyncResult.Ok` local con
  resumen sin fallos ni descartes.
- Adaptadores de backend en `sync-bukkit` (`textformatter:velocity-sync`
  plugin-message) y `sync-fabric` (custom payload del mismo canal); no
  interpretan frames y validan canal, longitud y portador.

Configuración explícita mínima (los defaults completos se instalan si el
archivo no existe; el secreto solo se declara por `secret-env` o
`secret-file`, nunca en claro):

```yaml
# config/sync-velocity-proxy/config.yml
config-version: 1.0
security:
  secret-env: TEXTFORMATTERSUITE_VELOCITY_SECRET
  clock-skew: 2m
handshake-timeout: 5s
world-query-timeout: 750ms
routes:
  chat.global:
    - server: survival
      world: world_nether
    - server: creative
retry:
  window: 30s
  max-attempts: 6
  initial-delay: 250ms
  max-delay: 4s
  multiplier: 2.0
```

```yaml
# config/sync-velocity-client/config.yml
config-version: 1.0
security:
  secret-env: TEXTFORMATTERSUITE_VELOCITY_SECRET
  clock-skew: 2m
protocol:
  min-version: 1
  max-version: 1
```

Las rutas no admiten `*`, `default`, `all` ni comodines; los destinos son
listas no vacías de `server` y `world` opcional. `outputs: [sync.velocity]`
selecciona la salida del pipeline en backends; el destino no reemite por su
origen y `Ordering.NONE` sigue siendo el contrato (no hay FIFO entre
servidores/canales/destinos). El reinicio de un receptor no promete
exactly-once: la dedup en memoria se pierde tras reinicio y se documenta como
límite de v1.

## WebSocket

```yaml
# config/sync-websocket/config.yml
enabled: false
token: ""
port: 9092
bind: "127.0.0.1"
config-version: 1.0
```

The WebSocket sink accepts authenticated clients when `token` is set. It is a
neutral JSON endpoint; there is no per-path `/ws/chat` router in the integrated
core.

## Neutral contracts

`SyncConnector` declares the transport, lifecycle and published action surface:

```java
public interface SyncConnector {
    String name();
    DeliverySemantics deliverySemantics();
    Ordering ordering();
    default SyncSurface surface();           // LCM: backend.info + message.send + message.deliver
    default SyncResult invoke(SyncCall call); // explicit outcome
    default SyncResult deliver(DeliveryEnvelope envelope); // default delegates to send(message)
    void start() throws Exception;
    void stop();
    void send(Message message) throws Exception;
    void setListener(SyncListener listener);
}
```

`SyncBus` aggregates sinks and executes actions:

```java
void register(SyncConnector sink);
boolean unregister(String name);
Collection<SyncConnector> sinks();
Set<SyncSurface> surfaces();
SyncResult invoke(SyncCall call);
SyncResult invokeHost(SyncCall call, HostActionContext context);
List<SyncResult> broadcast(SyncCall call);
List<SyncResult> send(Message message);
List<SyncResult> sendTo(String backend, Message message);
List<SyncResult> deliver(DeliveryEnvelope envelope);
List<SyncResult> deliverTo(List<String> backends, DeliveryEnvelope envelope, ParallelMode mode);
void setInboundListener(SyncListener listener);
void start() throws Exception;
void stop();
```

Every surface must contain the least common multiple: `backend.info` (`READ`,
5 s), `message.send` (`WRITE`, 15 s) and `message.deliver` (`WRITE`, 15 s, not
idempotent). The backend namespace must equal the sink name. `SyncCall` carries
backend, local action, neutral arguments (`SyncValueType`), `Principal`,
idempotency key and audit reason; the canonical name is `backend.action`.
`DeliveryEnvelope` carries the original `Message` and the recipient-specific
`DeliveryUnit`s already rendered by `format`; `message.deliver` transports it as
a `DELIVERY_REF` argument. `SyncResult` is explicit (`Ok`, `Denied`,
`Unsupported`, `InvalidArgument`, `NotFound`, `Conflict`, `RateLimited`,
`Timeout`, `HostFailure`): an unsupported action is never a silent no-op.

`send`/`sendTo` are typed conveniences over `message.send`; `deliver`/`deliverTo`
are typed conveniences over `message.deliver`. `deliver` deduplicates by message
id inside the dedup window; `deliverTo` does not, because an explicit directed
call is the caller's decision. Neither is a second delivery route.
`broadcast(SyncCall)` is exclusive to the LCM: it replaces the call backend with
each registered surface and returns `Unsupported` per backend for a native
action, so it can never become a destructive mass operation.

Delivery semantics belong to each sink: `BEST_EFFORT` (UDP), `AT_LEAST_ONCE`
(TCP, WebSocket, HTTP) and `EXACTLY_ONCE` (Velocity with acknowledgements; local
sinks also report exactly-once). Idempotent deliveries retry with capped
exponential backoff; `message.deliver` is not idempotent and is attempted once,
because a retry would duplicate the local delivery. Every action is bounded by
its declared timeout and the bus ceiling (30 s); a timeout, full queue or crash
is reported as `Timeout`/`HostFailure`, not as success.

Authority is fail-closed: `Principal.Official` may only invoke the LCM, and
`Principal.Program` runs only what the operator grants for its SHA-256 in
`config/iflow/grants.yml`. A grant lists exact capabilities or a trailing
wildcard (`sync.discord.*`, `module.textformatter.*`); the program must also
declare the exact action in its image, and the effective authority is the
intersection. `DESTRUCTIVE` and `MODERATION` additionally require
`allow-destructive: true`. Each grant carries `calls-per-minute` (a sliding
60-second window) and `max-payload-bytes`: an exhausted budget returns
`RateLimited`, an oversized payload returns `Denied`. A missing, ambiguous or unreadable grant denies the
action. `sync-discord`, `sync-telegram`, `sync-http`, `sync-websocket`,
`sync-socket` and the local sinks (`sync-bukkit`/`sync-fabric` through
`LocalSyncSink`) publish and execute native actions for granted programs. An unknown native action returns `Unsupported`;
an adapter that is not connected returns `HostFailure`. Every attempt appends
one line to `<data>/config/iflow/audit.log` with the program hash, backend,
action, actor, redacted argument hash, status and duration; secret and
undeclared argument values are never written.

### Agnostic host action: `textformatter.channel.set`

Host actions have no surface: the bus resolves a `HostActionHandler` by its
canonical name and validates the call against the handler's `SyncActionSpec`.
`textformatter.channel.set` is `WRITE`, takes `channel` (`CHANNEL_REF`) and
returns the working `Message` with the new channel. It is not part of the LCM,
so `Principal.Official` is always denied. A third-party program reaches it
through `sync_invoke("textformatter", "channel.set", ...)` when the operator
grants `module.textformatter.channel.set`; without that capability the program
is denied. The handler validates that the channel
exists and that the emitter may send and the recipient may receive: an unknown
channel is `NotFound`, a missing permission is `Denied`, and a missing handler
is `Unsupported`. The engine detects the channel change and runs exactly one
secondary routing pass; a second mutation is `DECISION_CONFLICT`. The dedicated
`set_channel` import of the iFlow ABI v3 was removed, with no alias or second
reader (ADR-034).

### Native Discord actions

| Action | Kind | Arguments | Adapters |
|---|---|---|---|
| `discord.channel.create` | `WRITE` | `guild`, `name`, optional `topic` | JDA, JDK |
| `discord.channel.delete` | `DESTRUCTIVE` | `channel`, optional `reason` | JDA, JDK |
| `discord.channel.permission.overwrite` | `MODERATION` | `channel`, `target`, `targetType`, optional `allow`, optional `deny`, optional `reason` | JDA, JDK |
| `discord.channel.voice.create` | `WRITE` | `guild`, `name` | JDA, JDK |
| `discord.message.delete` | `DESTRUCTIVE` | `channel`, `message`, optional `reason` | JDA, JDK |
| `discord.message.edit` | `WRITE` | `channel`, `message`, `content` | JDA, JDK |
| `discord.member.ban` | `MODERATION` | `guild`, `user`, optional `reason`, optional `deleteMessageSeconds` | JDA, JDK |
| `discord.member.info` | `READ` | `guild`, `user` | JDA, JDK |
| `discord.role.assign` | `MODERATION` | `guild`, `user`, `role`, optional `reason` | JDA, JDK |
| `discord.role.list` | `READ` | `guild` | JDA, JDK |
| `discord.audit.list` | `READ` | `guild`, optional `limit` | JDA, JDK |

Native ids are neutral strings (Discord snowflakes). `reason` is sent as the
Discord audit-log reason. In `channel.permission.overwrite`, `targetType` is
`role` or `member`; `allow` and `deny` are unsigned decimal permission
bitfields (omitted means `0`). `channel.delete` accepts text and voice channels.
`member.info` returns `id`, `username`, `nickname` and sorted `roles`; `role.list`
returns roles sorted by `position` then `id`; `audit.list` accepts `limit`
1–100 (default 50) and returns the audit-log entries.

### Native Telegram actions

| Action | Kind | Arguments |
|---|---|---|
| `telegram.chat.title.set` | `WRITE` | `chat`, `title` |
| `telegram.chat.description.set` | `WRITE` | `chat`, `description` |
| `telegram.chat.permission.set` | `MODERATION` | `chat`, `permissions`, optional `useIndependentChatPermissions` |
| `telegram.chat.leave` | `DESTRUCTIVE` | `chat` |
| `telegram.message.delete` | `DESTRUCTIVE` | `chat`, `message` |
| `telegram.message.edit` | `WRITE` | `chat`, `message`, `text` |
| `telegram.message.pin` | `WRITE` | `chat`, `message`, optional `disableNotification` |
| `telegram.message.unpin` | `WRITE` | `chat`, `message` |
| `telegram.chat.member.ban` | `MODERATION` | `chat`, `user`, optional `revokeMessages` |
| `telegram.chat.member.unban` | `MODERATION` | `chat`, `user`, optional `onlyIfBanned` |
| `telegram.chat.member.restrict` | `MODERATION` | `chat`, `user`, `permissions`, optional `untilDate`, optional `useIndependentChatPermissions` |

`chat` is a numeric chat id or an `@channel` username, `user` and `message` are
positive Telegram ids. `permissions` is an object of Telegram `ChatPermissions`
boolean flags (`can_send_messages`, `can_pin_messages`, etc.).
`chat.description.set` accepts 0–255 characters; an empty string clears the
description. `untilDate` is a non-negative Unix timestamp and `0` applies the
restrictions permanently. Native actions always require an explicit `chat`; the
configured `chatId` is only the `message.send` destination. Telegram reports a
missing message or chat as HTTP 400, so a `not found` description maps to
`NotFound` and any other 400 maps to `InvalidArgument`; 401/403 and 5xx map to
`HostFailure`, 409 to `Conflict` and 429 to `RateLimited` with
`retry_after` converted to milliseconds.

### Native HTTP actions

| Action | Kind | Arguments |
|---|---|---|
| `http.webhook.send` | `WRITE` | `payload` (`OBJECT`, required), optional `method` (`STRING`), optional `headers` (`OBJECT`) |
| `http.endpoint.info` | `READ` | none |

`webhook.send` sends the neutral `OBJECT` payload as the JSON body to the
configured webhook. `method` defaults to `POST` and accepts `POST`, `PUT`,
`PATCH` or `DELETE`; `headers` is an object of string values with valid HTTP
header names, no case-insensitive duplicates, and no restricted transport
headers (`Connection`, `Content-Length`, `Expect`, `Host`, `Transfer-Encoding`,
`Upgrade`). `Content-Type` defaults to `application/json` and can be overridden
through `headers`. Invalid method or headers return `InvalidArgument` without
network access. `endpoint.info` describes the local inbound endpoint and the
outbound target without exposing secrets: no token, no HMAC secret, and no path
or query from the webhook URL. HTTP statuses map to explicit results: 2xx →
`Ok`, 400 → `InvalidArgument`, 401/403 → `HostFailure`, 404 → `NotFound`, 409 →
`Conflict`, 429 → `RateLimited` (`Retry-After` in seconds converted to
milliseconds) and anything else → `HostFailure`. A `Timeout` comes from
`HttpTimeoutException`. A stopped sink returns `HostFailure` without touching
the network.

### Native WebSocket actions

| Action | Kind | Arguments |
|---|---|---|
| `websocket.path.broadcast` | `WRITE` | `path` (`STRING`, required), `payload` (`OBJECT`, required) |
| `websocket.client.info` | `READ` | optional `path` (`STRING`) |
| `websocket.client.close` | `WRITE` | `client` (`STRING`, required), optional `reason` (`STRING`) |
| `websocket.client.subscribe` | `WRITE` | `client` (`STRING`, required), `path` (`STRING`, required) |
| `websocket.client.unsubscribe` | `WRITE` | `client` (`STRING`, required), `path` (`STRING`, required) |

`path.broadcast` accepts `/ws/chat`, `/ws/events` and `/ws/sync`; `/ws/logs` is
reserved for the diagnostics channel. The payload is wrapped in
`{"type":"broadcast","path":...,"payload":{...}}`, limited to 64 KiB, and sent
to every open subscriber of that path; the result reports the delivered count.
`client.info` reports the sink name, running flag, bound port, total clients,
the sorted opaque `connectionIds` (`client-N`, reset on each start) and
subscriber counts per endpoint, never client addresses or the auth token.
`client.close` closes one concrete connection with code 1000 and the optional
reason (default `Closed by action`, max 123 UTF-8 bytes), removes it from
subscriptions and returns `Ok` with `client`/`closed`; unknown or closed ids
return `NotFound`. `client.subscribe`/`client.unsubscribe` manage one
connection's subscription and send the matching `subscribed`/`unsubscribed`
JSON notice when state changes; the result reports `subscribed` and `changed`.
Invalid arguments return `InvalidArgument` without sending, unknown ids return
`NotFound`, a stopped sink returns `HostFailure`, and `Principal.Official`
receives `Denied`.

### Native TCP and UDP actions

| Backend | Action | Kind | Arguments |
|---|---|---|---|
| `tcp` | `tcp.endpoint.info` | `READ` | none |
| `tcp` | `tcp.connection.probe` | `READ` | none |
| `tcp` | `tcp.listener.reopen` | `WRITE` | none |
| `udp` | `udp.endpoint.info` | `READ` | none |
| `udp` | `udp.datagram.metrics` | `READ` | none |

`endpoint.info` reports the configured remote host/port, the bound inbound port
and whether the listener is open, without credentials. `connection.probe` opens
and closes a TCP connection to the remote listener with a 4 s connect timeout,
sends no message, and returns `Ok` with `reachable` and latency or `HostFailure`
when the remote is unreachable. `listener.reopen` forces the TCP inbound
listener to close and rebind in place, dropping active inbound connections;
a fixed port is reused and `0` picks a new ephemeral port. Its `Ok` value
reports the new listener state plus `previousInboundPort`; a failed bind leaves
the sink stopped and returns `HostFailure`. `datagram.metrics` reports
`datagramsSent`, `bytesSent`, `sendErrors`, `datagramsReceived`,
`bytesReceived`, `messagesDelivered`, `messagesDropped`, `invalidDatagrams` and
`receiveErrors`, reset on each successful start. Blank or malformed datagrams
are counted as invalid without stopping the receive loop. A stopped sink returns
`HostFailure` and `send(Message)` throws `IOException` instead of sending
through a closed socket.

### Native local actions

Both local backends publish the same neutral actions under their own namespace
(`bukkit.<action>` and `fabric.<action>`):

| Action | Kind | Arguments | Result |
|---|---|---|---|
| `local.info` | `READ` | none | backend, surface and delivery metadata |
| `player.list` | `READ` | none | online players (`uuid`, `name`, `world`) |
| `player.info` | `READ` | `player` | one online player or `NotFound` |
| `player.message` | `WRITE` | `player`, `text` | `Ok` or `NotFound` |
| `player.kick` | `DESTRUCTIVE` | `player`, optional `reason` | `Ok` or `NotFound` |
| `console.command` | `DESTRUCTIVE` | `command` | `Ok` or `HostFailure` |
| `scoreboard.set` | `WRITE` | `objective`, `entry`, `value` | `Ok` or `NotFound` |
| `scoreboard.objectives` | `READ` | none | objectives ordered by name (`name`, `displayName`) |
| `scoreboard.scores` | `READ` | `objective` | scores ordered by entry (`entry`, `value`) or `NotFound` |
| `event.info` | `READ` | none | bound event or `NotFound` |
| `event.cancel` | `WRITE` | none | `Ok`, `NotFound` or `Unsupported` |

`local.info` reports the backend name, surface version, whether the host
registered the `LocalDelivery` port, and the declared delivery semantics and
ordering. It takes no arguments, is idempotent and works before `start()` because
the local sink opens no connection. It never exposes the port or an envelope.
`player.list` returns online players; `player.info`, `player.message` and
`player.kick` accept a player name or UUID and return `NotFound` when offline.
`console.command` runs on the server console. `scoreboard.set` updates an existing
objective; `scoreboard.objectives` lists main-scoreboard objectives sorted by
name; `scoreboard.scores` lists the recorded entries and values for one objective
sorted by entry, returning `NotFound` when the objective does not exist. Fabric
cannot cancel an already dispatched chat event, so `fabric.event.cancel` returns
`Unsupported`. All actions require `Principal.Program` grants; `Principal.Official`
receives `Denied`, and `message.send` returns `Unsupported` because the local path
requires `message.deliver`.


## Outputs and local delivery

A message can select its `sync` targets through `outputs`, as described in
[Configuration](02-Configuration.md):

```yaml
outputs:
  - sync.discord
  - sync.tcp
  - sync.bukkit
outputs-parallel: true
```

`sync` delivers in declared order and reports one outcome per target.
`sync.bukkit` and `sync.fabric` are local targets: they receive the rendered
envelope and the host delivers it to players and the console through
`LocalDelivery`. When `outputs` lists only remote targets, local delivery is
omitted; when `outputs` is absent, the full fan-out includes `bukkit` and
`fabric`. `outputs: []` disables every output, including the local one. A local
delivery failure is reported as a partial output failure, never as a total
success. Event cancellation is not an output decision: use `DROP`/`REJECT` in
the iFlow policy.

## Inbound messages

A sink invokes its `SyncListener` with a neutral `Message`. The bus forwards it to
the host pipeline, which applies normal channel permissions, translation and
routing. Inbound sources should set a stable `source`/actor id so the host can
avoid loops when the same message is relayed back.

## Commands and diagnostics

The integrated command tree exposes `/suite reload`, `/suite list`,
`/suite state`, `/suite install`, `/suite remove`, `/suite upgrade` and
`/suite repo`. There are no `/suite sync ...` commands.

Use `/suite state` to see whether the sync packages are active. Restart the
server after editing `config/sync-*/` files; `/suite reload` only reloads
`config/suite/commands.yml`. `SyncBus` exposes counters such as
`getTotalBroadcast()`, `getTotalDropped()`, `getTotalRetries()` and
`getTotalDeduped()` for adapters and tests.

## Troubleshooting

| Issue | Cause | Solution |
|-------|-------|----------|
| Discord not sending | Invalid token, missing intent or permission | Check token, `MESSAGE_CONTENT`, read/send permissions |
| Telegram not receiving | Wrong `chatId` | Use the group id (negative) |
| HTTP webhook failing | Bind/port or TLS | Check `bind`, `inboundPort`, `inboundPath` and reverse proxy |
| Velocity not syncing | Secret mismatch, missing adapter, invalid route/config or proxy/backend down | Check the same `secret-env`/`secret-file` value in proxy and backends, exact routes, `config-version: 1.0`, active host adapters and role metrics/logs; no real E2E is claimed before `1.0.0` |
| WebSocket disconnecting | Auth or network | Check `token`, `bind` and firewall |
| Sink ignored after edit | Flat path | Move the file to `config/sync-*/`; flat `sync/` is not read |
| Config rejected | Missing `config-version` | Add `config-version: 1.0` at the root |
