# Federación de chat Velocity — especificación técnica

> **Estado:** diseño aprobado (2026-12-18). Es la especificación de la próxima implementación; no
> describe código ya existente. Deroga la implementación actual de `sync-velocity` y
> `sync-velocity-core`, que se reemplaza completa en régimen pre-1.0 sin adaptadores ni doble
> lector. Decisión estructural en `docs/workdir/ADR.md` (ADR-039).

## 1. Objetivo y límites

`sync-velocity` deja de ser un sink metido en el proxy. Pasa a ser una **federación de chat entre
servidores**: el proxy es plano de control y enrutamiento; cada backend captura, entrega y valida
su propio mundo.

- El **proxy** solo autentica, mantiene catálogo de servidores/mundos, resuelve rutas y reenvía. No
  captura chat, no formatea, no entrega a jugadores y no decide si un mundo existe por sí mismo.
- El **backend** captura chats locales por el pipeline existente, publica sus mundos, envía al
  proxy y, al recibir un reenvío, valida de nuevo el mundo y entrega localmente sin volver a emitir
  por `sync.velocity`.
- El **catálogo de mundos del proxy es descubrimiento**, no autoridad final. La autoridad final es
  el backend destino, que valida en el momento de entregar.
- La semántica de transporte es **at-least-once con deduplicación idempotente en proceso**. No se
  promete exactly-once. La entrega con ACK perdido se define en §8.
- **Ordering.NONE.** No se declara FIFO por destino, canal ni servidor. No hay orden garantizado
  entre mensajes distintos; solo se conserva la identidad y la semántica at-least-once. Si en el
  futuro se implementa y prueba una garantía de orden, se revisa el contrato en una decisión nueva.
- No hay difusión implícita, ni ruta por defecto, ni `*`, ni `dynamicDiscovery`, ni fallback a todos
  los servidores o jugadores. Todo destino ausente, apagado, sin mundo o ambiguo produce error
  explícito.

Fuera de alcance de v1: firma de paquetes (ADR-003/ADR-029), cifrado del plugin-message (Velocity ya
transporta por conexión de servidor; el HMAC autentica e integra), fragmentación de frames,
persistencia de dedup entre reinicios y entrega exactly-once.

## 2. Artefactos y fronteras

| Artefacto | Tipo | Responsabilidad | Prohibiciones |
|---|---|---|---|
| `velocity-host` (`src/velocity-host`) | Host adaptador, plugin Velocity `textformatter-suite-velocity` | Único artefacto que importa `com.velocitypowered`; arranca `SuiteRuntime`; implementa `PlatformPorts`, `VelocityProxyTransport` y servicios de proxy; traduce `ProxyInitializeEvent`/`ProxyShutdownEvent` | No enruta, no conoce canales, no formatea, no decide mundos, no contiene protocolo ni rutas |
| `sync-velocity-core` (`src/sync-velocity-core`) | Dependencia neutral (`DEPENDENCY`, `Platform: common`) | Protocolo `velocity-sync/1`, frame, HMAC, envelope, catálogo, resolución de rutas, dedup, reintentos, errores, métricas y motores de rol sin SDK | No importa Velocity, Paper/Bukkit, Fabric, host ni features |
| `sync-velocity-proxy` (`src/sync-velocity-proxy`) | Paquete `PACKAGE`, `Platform: velocity` | Rol proxy: activa el motor de federación en `velocity-host`; provee capacidad `velocity-proxy`; requiere `VelocityProxyTransport` | No importa SDK de Velocity; no entrega chat local |
| `sync-velocity-client` (`src/sync-velocity-client`) | Paquete `PACKAGE`, `Platform: common` | Rol backend: publica sink `velocity` (`sync-sink`), captura egresos del bus, registra/consulta mundos, recibe y entrega local | No importa bibliotecas de plataforma; no contiene rutas globales ni catálogo de otros servidores |
| `sync-bukkit`, `sync-fabric` | Adaptadores de plataforma existentes | Implementan los puertos backend `VelocityBackendTransport` y `VelocityWorldDirectory` con la API nativa; registran listeners de mundos y plugin-message | No importan `sync-velocity-*`; solo `core-api` y `sync-common` |

`velocity-host` es el equivalente de `spigot-host`/`fabric-host` en Velocity (ADR-019, ADR-025): un
adaptador delgado sobre `SuiteRuntime`. El host no depende de `sync-velocity-proxy` en compilación;
el paquete se instala/activa por el Manager y resuelve el puerto por servicio. Si el puerto no
existe, la activación falla explícita; no queda un rol inerte.

El proxy **no es un backend de jugadores**. `velocity-host` registra los servicios neutrales que
`SuiteRuntime` exige, pero no simula entrega local:

- `ChatDelivery` de proxy falla explícitamente para cualquier entrega local
  (`SyncResult.HostFailure` o excepción controlada); nunca devuelve `Ok`.
- `ActorDirectory` expone solo la población local del proxy, que no es autoridad de entrega de los
  backends; no inventa jugadores remotos.
- `PermissionChecker` es fail-closed para operaciones de entrega local.
- No se registra un sink local de chat en el proxy.

Si el pipeline intenta una entrega local en el proxy, el resultado es un fallo explícito. No hay
no-op que convierta esa capacidad inexistente en éxito.

`sync-velocity` es la familia funcional formada por `sync-velocity-core` + `sync-velocity-proxy` +
`sync-velocity-client`. La configuración de cada rol vive en su directorio de módulo (§10).

La implementación actual se elimina sin compatibilidad: `src/sync-velocity` (plugin que mezclaba
host y sink), `VelocitySink`, `SyncVelocityActivator` basado en `VelocityConnectionFactory`,
`VelocityConnection`, `VelocityConnectionFactory`, `VelocitySettings`, el default `* -> chat.hub`,
`dynamicDiscovery` y el YAML viejo. El código nuevo no reutiliza esos tipos ni formatos.

## 3. Puertos neutrales (`core-api`)

Los contratos de frontera se publican en `me.majhrs16.suite.api.velocity`:

```java
public interface VelocityProxyTransport extends AutoCloseable {
    void start(Listener listener); // registra canal y eventos; no bloquea
    void send(String server, byte[] frame) throws TransportException;
    Set<String> registeredServers(); // nombres conocidos por Velocity, estén o no conectados
    boolean isConnected(String server);

    interface Listener {
        void onFrame(String sourceServer, byte[] frame);
        void onServerConnected(String server);
        void onServerDisconnected(String server);
    }
}

public interface VelocityBackendTransport extends AutoCloseable {
    void start(Consumer<byte[]> listener); // recibe frames del proxy
    SendStatus send(byte[] frame);         // encapsula plugin-message vía portador jugador
    boolean hasCarrier();                  // existe al menos un jugador para enviar al proxy
}

public interface VelocityWorldDirectory extends AutoCloseable {
    Set<String> loadedWorlds();            // snapshot inmutable, seguro entre hilos
    AutoCloseable subscribe(Consumer<Set<String>> listener); // cambios cargados/descargados
}
```

- `SendStatus`: `OK`, `NO_CARRIER`, `TOO_LARGE`. El adaptador no bloquea hilos de red/tick.
- `VelocityProxyTransport.onFrame` solo entrega frames cuyo origen sea un `ServerConnection` de
  Velocity y cuyo canal sea `CHANNEL`; cancela el reenvío del plugin-message y rechaza orígenes
  `Player`/cliente. El nombre de servidor proviene de `ServerConnection.getServerInfo().getName()`;
  nunca del cuerpo del frame.
- `VelocityWorldDirectory` se actualiza en el hilo del servidor y publica snapshots atómicos; la
  validación previa a entrega se hace contra el snapshot y el fallo de entrega local se reporta como
  `DELIVERY_FAILED` si el mundo desaparece en la carrera.
- El canal plugin-message es `textformatter:velocity-sync` en ambos lados. No se acepta el canal
  anterior como alias.

`Message` gana el metadato neutral opcional
`MessageOrigin(String sinkBackend, UUID remoteMessageId, String sourceServer)` en `core-api`
(`Message.Builder.origin(...)`; `origin()` vacío = local). Las responsabilidades no se mezclan:

- `sinkBackend` es el nombre del sink de sync que debe excluirse para evitar bucles (`"velocity"`
  en esta feature), no un servidor de Velocity;
- `remoteMessageId` es el UUID de extremo a extremo del mensaje federado;
- `sourceServer` es el nombre del servidor de origen informado por el proxy (`"survival"`), solo
  para trazabilidad; no se usa para decidir el sink excluido.

El stage `sync` excluye siempre el sink indicado por `origin.sinkBackend()` de los destinos
efectivos, tanto en plan heredado como declarado. Si un plan declarado solo apunta al sink de
origen, el stage no emite egreso y traza `origin-backend-suppressed`; nunca reenvía en bucle.
`MessageCodec` no transporta `origin`; el backend destino lo reconstruye desde el sobre `DELIVER`
autenticado.

`MessageCodec` se amplía para ser **lossless respecto de todos los campos que transporta**:
`Formats.formats()`, formatos de tooltips, `Actor.language()` y el canal de `Direction.SPECIFIC`,
además de los campos ya cubiertos. `MessageOrigin` y `outputPlan` quedan fuera del codec por diseño:
el origen se reconstruye desde el sobre autenticado y el plan de salida pertenece al pipeline local.
La garantía se verifica con round-trip de objetos originales y reconstruidos, incluidos formatos
vacíos, listas de distinta longitud, tooltips con formato, actores con idioma y destinatarios
`SPECIFIC` con canal no-`CHAT`.

El camino entrante de `DELIVER` no puede usar `SyncBus.deliver()`: ese método deduplica globalmente
por `message.id` y una repetición legítima de otro mundo quedaría suprimida. En el pipeline, el
stage `sync` detecta `message.origin()`, excluye `origin.sinkBackend()` y, tanto en plan heredado
como declarado, construye una lista **explícita y no vacía** de backends locales y llama a
`SyncBus.deliverTo(...)`; no usa `deliver()` para mensajes de origen. Si la lista efectiva queda
vacía, falla con `NACK DELIVERY_FAILED`/`NO_LOCAL_BACKEND` en lugar de devolver `notApplicable` o
vacío como éxito; un resultado vacío del bus también se convierte en fallo explícito. La entrega
local no depende de que `outputs` incluya un sink local: se fuerza el backend local de la plataforma
y se excluye `velocity` por `origin.sinkBackend()`.

## 4. Protocolo `velocity-sync/1`

### 4.1 Frame binario

Un frame es cabecera fija de 52 bytes + payload JSON UTF-8 + tag HMAC-SHA-256 de 32 bytes. Todos
los enteros multibyte son little-endian. UUID en bytes RFC 4122 big-endian (16 bytes).

| Offset | Tamaño | Campo |
|---:|---:|---|
| 0 | 4 | magic ASCII `TSV1` (`54 53 56 31`) |
| 4 | 1 | versión u8 = `1` |
| 5 | 1 | tipo u8 (§4.2) |
| 6 | 1 | flags u8: bit 0 = request, bit 1 = response; demás bits 0 |
| 7 | 1 | reservado u8 = `0` |
| 8 | 8 | `timestampMillis` u64 epoch Unix ms |
| 16 | 16 | `envelopeId` UUID, único por frame físico (incluye cada reintento) |
| 32 | 16 | `nonce` 16 bytes CSPRNG único por clave |
| 48 | 4 | `payloadLength` u32 LE |
| 52 | N | payload JSON UTF-8 estricto |
| 52+N | 32 | `mac` HMAC-SHA-256 sobre `"TSV1-AUTH\0" || cabecera(52) || payload` |

- Tamaño total máximo `16384` bytes; payload máximo `16300` bytes. Mayor → `PAYLOAD_TOO_LARGE`, sin
  truncar ni fragmentar. El frame debe tener exactamente `84 + payloadLength` bytes.
- JSON: objeto raíz, sin campos desconocidos, sin claves duplicadas, sin `null` donde el esquema
  exige valor, profundidad máxima 16 y strings con límites de §4.4. El campo `message` usa
  `MessageCodec`; su formato de mensaje se amplía según §3, sin cambiar el framing.
- `timestampMillis` debe estar a ±`clock-skew` (default 2 min) del reloj local.
- `nonce` se registra por ventana `2 * clock-skew + 60s` con capacidad acotada; repetido →
  `REPLAY` (si el frame pasó autenticación). Fallo de HMAC, magic, versión o tamaño se descarta y
  cuenta sin responder (anti-amplificación); no se reflejan detalles.
- Versión distinta de 1: se descarta si no se puede autenticar; si se autentica con formato de
  cabecera conocido, `NACK UNSUPPORTED_VERSION`.
- La clave HMAC es el material crudo de `Secret`; no se convierte a `String` ni se registra.
  Comparación con `MessageDigest.isEqual` sobre el tag.

### 4.2 Tipos y cuerpos

| Valor | Tipo | Dirección | Cuerpo JSON |
|---:|---|---|---|
| 1 | `REGISTER` | backend → proxy | `{"sessionId":"<uuid>","minVersion":1,"maxVersion":1,"worlds":{"revision":<u64>,"names":["world",...]},"capabilities":{"messageCodec":"v1"}}` |
| 2 | `REGISTER_ACK` | proxy → backend | `{"sessionId":"<uuid>","server":"survival","proxyTimeMillis":<u64>}` |
| 3 | `WORLD_CATALOG` | backend → proxy | `{"sessionId":"<uuid>","revision":<u64>,"worlds":["world",...]}` |
| 4 | `WORLD_QUERY` | proxy → backend | `{"world":"world_nether"}` |
| 5 | `WORLD_REPORT` | backend → proxy | `{"replyTo":"<envelopeId>","world":"world_nether","loaded":false,"revision":<u64>}` |
| 6 | `ROUTE` | backend → proxy | `{"messageId":"<uuid>","channel":"chat.global","type":"CHAT","message":{...}}` |
| 7 | `DELIVER` | proxy → backend | `{"messageId":"<uuid>","origin":"survival","channel":"chat.global","type":"CHAT","targetWorld":"world_nether"\|null,"message":{...}}` |
| 8 | `ACK` | bi-direccional | `{"replyTo":"<envelopeId>","stage":"route"\|"delivery","target":"survival"\|null,"world":"..."\|null,"duplicate":false,"counts":{"considered":0,"delivered":0,"queued":0,"failed":0,"discarded":0}}` |
| 9 | `NACK` | bi-direccional | `{"replyTo":"<envelopeId>"\|null,"stage":"register"\|"catalog"\|"query"\|"route"\|"delivery","code":"<CODE>","target":"..."\|null,"world":"..."\|null,"detail":"..."}` |
| 10 | `RESULT` | proxy → origen | `{"resultId":"<uuid>","messageId":"<uuid>","target":"survival","world":"..."\|null,"outcome":"DELIVERED"\|"DUPLICATE"\|"REJECTED"\|"TIMED_OUT","code":"<CODE>"\|null}` |
| 11 | `RESULT_ACK` | origen → proxy | `{"replyTo":"<envelopeId>","resultId":"<uuid>","messageId":"<uuid>","target":"survival","world":"..."\|null}` |

- `REGISTER` es el primer frame válido de un backend en una conexión/sesión. El proxy obtiene
  `sourceServer` de la conexión y lo asigna como `server`; el payload no puede fijar identidad.
  Si `minVersion..maxVersion` no incluye 1, `capabilities.messageCodec != "v1"`, falta un campo o
  hay valores inválidos: `NACK stage=register`. Si ya había sesión para ese servidor, la nueva
  sesión solo se acepta si reemplaza una sesión cuyo servidor se desconectó; en otro caso
  `NACK CONFLICT`.
- `WORLD_CATALOG` lleva snapshot completo de mundos cargados. `revision` es monótona creciente por
  sesión (empieza en 1 en `REGISTER`). El proxy ignora revisiones `<=` la actual de la misma
  sesión; `>` reemplaza el snapshot. Un catálogo sin `REGISTER` de esa sesión → `NACK NOT_REGISTERED`.
- `WORLD_QUERY` se responde siempre con `WORLD_REPORT`, con `loaded` según el snapshot actual del
  backend; `replyTo` es el `envelopeId` del `WORLD_QUERY`. Si el backend no está registrado,
  `NACK NOT_REGISTERED`.
- `ROUTE`: `messageId` es el UUID estable de extremo a extremo; el backend no envía `origin` ni
  destino. El proxy lo deriva de la conexión y de la tabla de rutas. `channel` es la clave exacta de
  ruta; `type` es el tipo de `Message` y debe coincidir con `message.type`.
- `DELIVER`: `origin` es el servidor real de origen; `targetWorld` es `null` si la ruta no fijó
  mundo. `message.id` debe ser igual a `messageId`; si no, `NACK INVALID_PAYLOAD`.
- `ACK`/`NACK` de `ROUTE`: `replyTo` es el `envelopeId` del `ROUTE`; `stage=route`; `ACK` confirma
  que la ruta fue aceptada y encolada para entrega, no que ya se entregó. Cada destino produce
  después un `RESULT` al origen con el desenlace final.
- `ACK`/`NACK` de `DELIVER`: `stage=delivery`; `replyTo` es el `envelopeId` del `DELIVER`. El
  `ACK` puede traer `duplicate:true`, indicando que no se volvió a entregar y se devuelve el
  resultado ya registrado. `counts` solo es significativo en `ACK delivery`; si el pipeline local
  no reporta contadores, se envían `0` y no se inventan éxitos.
- `RESULT` es el desenlace final por destino lógico `(target, world)` que el proxy envía al
  servidor de origen para cada `messageId` aceptado. `resultId` es estable durante todos los
  reintentos de ese mismo resultado. El origen responde `RESULT_ACK` con `replyTo` igual al
  `envelopeId` del `RESULT`; si el `RESULT_ACK` se pierde, el proxy reenvía el mismo `RESULT`
  (mismo `resultId`, nuevo `envelopeId`/`nonce`) y el origen deduplica por `resultId` y vuelve a
  responder `RESULT_ACK` sin repetir efectos. Si el origen ya no está conectado, el resultado se
  conserva hasta `results.window` y se registra la métrica; no se encola indefinidamente.

### 4.3 Códigos de error

`UNKNOWN_SERVER` (no existe en Velocity o no está registrado en la configuración del proxy),
`SERVER_OFFLINE` (registrado pero desconectado o sin sesión de suite activa), `UNKNOWN_WORLD`
(mundo no cargado en el backend destino), `NO_ROUTE` (canal sin ruta), `AMBIGUOUS_ROUTE` (destino
duplicado/ambiguo), `NOT_REGISTERED`, `CONFLICT`, `UNSUPPORTED_VERSION`,
`UNSUPPORTED_CAPABILITY`, `INVALID_FRAME`, `INVALID_PAYLOAD`, `UNAUTHENTICATED`, `REPLAY`,
`PAYLOAD_TOO_LARGE`, `OVERLOADED`, `QUEUE_FULL`, `RESERVATION_EXPIRED`, `NO_CARRIER`,
`WORLD_QUERY_TIMEOUT`, `WORLD_QUERY_FAILED`, `DELIVERY_FAILED`, `NO_LOCAL_BACKEND`,
`CLIENT_DISCONNECTED`, `INTERNAL_ERROR`.

### 4.4 Límites de validación

- `server`, `origin`, `target`: 1..64 bytes UTF-8; sin caracteres de control, sin espacios en
  extremos; el nombre debe existir literalmente en Velocity o en la tabla de rutas.
- `channel`, `type`: 1..128 bytes UTF-8; `channel` no vacío y sin comodines (`*`, `?`) en claves de
  ruta.
- `world`: 1..128 bytes UTF-8; ausencia = `null`; cadena vacía inválida.
- `names`/`worlds`: máximo 4096 elementos, sin duplicados; `detail`: máximo 512 bytes y nunca
  incluye secretos ni el mensaje.
- UUID válido; `revision` > 0; `minVersion <= maxVersion`; `counts` no negativos.
- Cualquier campo extra, tipo incorrecto o límite excedido → `INVALID_FRAME`/`INVALID_PAYLOAD`.

## 5. Ciclo de vida y catálogo

1. `velocity-host` arranca `SuiteRuntime` en `ProxyInitializeEvent`, registra `PlatformPorts`,
   `VelocityProxyTransport` y servicios de host, y arranca el runtime. El host no conoce la feature.
2. Al activarse `sync-velocity-proxy`, resuelve `VelocityProxyTransport`; si falta, falla
   explícitamente. Inicia el motor, suscribe `Listener` y valida configuración.
3. Cada backend arranca `SuiteRuntime`, adapta su plugin-message y su directorio de mundos, y
   activa `sync-velocity-client`. El cliente publica el sink `velocity` en el bus y envía
   `REGISTER` por el transporte. Si no hay portador de jugador, la sesión queda `PENDING_CARRIER` y
   reintenta `REGISTER` cuando aparece un jugador; no se marca registrado hasta `REGISTER_ACK`.
4. `REGISTER` fija `sessionId`, `revision` inicial y catálogo. El backend envía `REGISTER` con
   reintentos dentro de `handshake-timeout`; el proxy acepta como máximo una sesión activa por
   servidor. `REGISTER_ACK` fija el nombre asignado `server` en el backend.
5. Cambios de mundos: el adaptador publica un snapshot nuevo y el cliente incrementa `revision` y
   envía `WORLD_CATALOG` completo. Un catálogo enviado antes de `REGISTER_ACK` se rechaza o se
   guarda solo en la sesión `PENDING`; nunca se mezcla con otra sesión.
6. Desconexión de servidor en Velocity: el proxy elimina servidor, catálogo y pendientes de esa
   sesión; cualquier `DELIVER` en vuelo a ese servidor se resuelve `SERVER_OFFLINE`/`TIMED_OUT` y se
   reporta `RESULT`. En el backend, pérdida del proxy o `stop()` deja el sink en estado `DOWN` y
   todo `send` falla con `IOException`/`SyncResult.HostFailure`; no hay cola infinita ni éxito falso.
7. `stop()`/unload: se desuscribe el transporte, se detiene la aceptación de frames, se cancelan
   reintentos, se cierran colas y ejecutores en orden acotado, se limpian dedup/nonces y se cierra
   `Secret` (se zeroiza). El cierre no deja listeners ni hilos del módulo.
8. Un backend en estado `PENDING_CARRIER`, `DOWN` o sin `REGISTER_ACK` no procesa `DELIVER`:
   responde `NACK NOT_REGISTERED` o `CLIENT_DISCONNECTED` según corresponda; nunca entrega a medias.

## 6. Resolución de rutas y entrega

La configuración de rutas vive **solo en el proxy**. El backend no repite rutas ni conoce
servidores ajenos; solo manda el canal del mensaje. `outputs` del pipeline decide si el mensaje sale
por `sync.velocity`.

Para cada `ROUTE` autenticado:

1. Verifica `sessionId`/`sourceServer` registrados y `messageId` no vacío.
2. `message.type` debe coincidir con el tipo real decodificado; `channel` debe existir en
   `routes` (coincidencia exacta, sin comodines ni default). Si no: `NACK NO_ROUTE`.
3. Cada ruta es una lista no vacía de destinos `{server, world?}`. La configuración rechaza al
   cargar rutas vacías, servidores vacíos, mundos vacíos y pares `(server, world)` duplicados.
   Si en runtime una ruta resuelve a un destino duplicado/ambiguo: `NACK AMBIGUOUS_ROUTE`.
4. Preflight de todos los destinos antes de encolar ninguno. Si un destino falla, no se entrega a
   ningún otro y se responde `NACK stage=route` con el primer código determinista en orden de
   configuración:
   - servidor inexistente en `VelocityProxyTransport.registeredServers()` o no configurado:
     `UNKNOWN_SERVER`;
   - servidor registrado pero desconectado/sin sesión activa: `SERVER_OFFLINE`;
   - mundo solicitado no listado en el catálogo de la sesión: se envía `WORLD_QUERY` con
     `world-query-timeout` (default 750 ms). `WORLD_REPORT loaded=true` actualiza catálogo y
     continúa; `loaded=false`: `UNKNOWN_WORLD`; timeout: `WORLD_QUERY_TIMEOUT`; fallo de
     transporte: `WORLD_QUERY_FAILED`. Si el catálogo ya lo lista, no se consulta; el destino
     vuelve a validar antes de entregar.
5. **Reserva atómica, commit y `ACK stage=route`.** Tras el preflight, el proxy prepara y
   serializa todos los frames `DELIVER` en memoria; si alguno falla (`PAYLOAD_TOO_LARGE`,
   `INVALID_PAYLOAD`), responde `NACK stage=route` y no reserva ni encola nada. Después adquiere
   bajo un único lock de la cola de salida una reserva por cada destino lógico
   (`(messageId, targetServer, targetWorld)`) y una plaza de resultado pendiente por destino en el
   almacén de resultados. La capacidad libre se calcula como
   `capacity - queued - reserved`; la adquisición descuenta todas las plazas de una sola vez
   (`tryReserve(n)`). Si no hay capacidad para todas, no se adquiere ninguna, no se envía `ACK` y
   se responde `NACK stage=route code=QUEUE_FULL` (resultados: `OVERLOADED`).
   - Cada reserva es un lease con estado `RESERVED`, clave de entrega y `reservation-timeout`
     (default 2 s), creado y consumido por el mismo hilo de control. El commit es una transición
     local bajo el lock de la cola: valida que todos los leases siguen `RESERVED`, no expiraron y
     que no se canceló la operación; convierte **todos** los leases en entradas `QUEUED` en una
     sola sección crítica (`RESERVED -> QUEUED`). No puede fallar por capacidad porque las plazas
     ya estaban descontadas. Solo después del commit completo se envía `ACK stage=route` al origen
     y se despierta al emisor; si el envío del `ACK` falla o se pierde, el origen reintenta
     `ROUTE`, el proxy responde el `ACK` cacheado y no vuelve a encolar entregas.
   - Si el commit falla antes de completar la transición (lease vencido, cancelado por
     `stop()`/descarga, o violación de invariante), se revierte todo: los leases vuelven a
     `RESERVED -> FREE`, se liberan las plazas de resultado, no queda ninguna entrada `QUEUED`, no
     se envía `ACK` y se responde `NACK stage=route code=RESERVATION_EXPIRED` (o
     `INTERNAL_ERROR` si es una violación de invariante). Nunca se deja una ruta aceptada con
     cola parcialmente encolada.
   - Las plazas `QUEUED` permanecen ocupadas durante reintentos y se liberan solo al desenlace
     terminal (ACK, NACK o timeout), al cancelar la entrega o al apagar. Las reservas no
     convertidas se liberan al revertir, al vencer o al apagar. Fallos posteriores al commit
     —transporte sin portador, desconexión del destino, cola local que no acepta— se reflejan de
     forma individual en el `RESULT` del destino; no se convierten en fallo global falso ni en
     entrega parcial silenciosa. Solo se envía al destino; el origen no recibe eco salvo que
     aparezca explícitamente en la ruta.
6. Cada destino valida HMAC, sesión, `messageId`, `targetWorld` y decodifica `MessageCodec`.
   - `targetWorld != null`: el backend comprueba `VelocityWorldDirectory.loadedWorlds()` contiene
     exactamente el mundo; si no, `NACK UNKNOWN_WORLD` sin entregar. Si existe, fija la dirección
     de entrega a `Direction.world(targetWorld)` (el mundo de la ruta reemplaza la audiencia
     original; no se intersectan permisos ni radios).
   - `targetWorld == null`: conserva la `Direction` original.
   - Construye `Message` con
     `origin = MessageOrigin("velocity", messageId, origin)` y plan de salida heredado
     (`OutputPlan.inherit()`), y llama a `MessageDispatch.dispatchAndReport` en un hilo de entrega
     del módulo, nunca en el hilo de red/tick. El stage `sync` aplica el camino de origen de §3:
     excluye el sink `velocity` por `origin.sinkBackend()`, usa `deliverTo` con destinos locales
     explícitos (nunca `deliver()`) y fuerza el backend local de la plataforma aunque `outputs` no
     lo nombre; otros sinks configurados siguen su política normal y el sink local entrega la
     audiencia resuelta.
   - `ACK delivery` se emite solo si se cumplen **todas** estas condiciones:
     1. el pipeline local termina en `READY`;
     2. `failed == 0` y `discarded == 0` en el resultado local;
     3. existe un outcome local exitoso (`SyncResult.Ok`) del sink local de la plataforma.
     `queued` cuenta como aceptación por la cola local, no como visto por el jugador. Cero
     destinatarios es éxito con `counts.considered=0`, no error. Los demás sinks no invalidan una
     entrega local correcta: son responsabilidades independientes.
     Ausencia del backend local, `NO_PIPELINE`, `INVALID`, outcome local ausente o fallido, mundo
     descargado en carrera o cola local llena → `NACK DELIVERY_FAILED`/`NO_LOCAL_BACKEND`/
     `OVERLOADED`; nunca se responde `ACK` falso.
7. El proxy registra el `ACK`/`NACK` de cada destino y emite `RESULT` al origen; reintenta
   `DELIVER` solo mientras no reciba ninguno de los dos y reintenta `RESULT` hasta recibir
   `RESULT_ACK` o agotar `results.window` (§8).

## 7. Configuración

Sin secretos en claro. `config-version: 1.0` obligatorio en la raíz de cada archivo; clave
desconocida o versión distinta falla al cargar.

### 7.1 Proxy — `config/sync-velocity-proxy/config.yml`

```yaml
config-version: 1.0
security:
  secret-env: TEXTFORMATTERSUITE_VELOCITY_SECRET   # exclusivo con secret-file
  # secret-file: secret.key                       # relativo al directorio del módulo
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
dedup:
  window: 10m
  max-entries: 100000
results:
  window: 10m
  max-entries: 100000
queues:
  inbound-capacity: 4096
  outbound-capacity: 10000
  reservation-timeout: 2s
```

- `routes` es obligatorio y no vacío; no se admite `*`, `default`, `all` ni clave implícita.
  Cada destino solo admite `server` y `world` opcional; campos extra fallan.
- `security`: exactamente una fuente (`secret-env` o `secret-file`), material de al menos 32 bytes
  UTF-8; se lee a `char[]`/`Secret` y se cierra al apagar. `secret: <texto>` no existe como clave.
- Validación: `retry.max-attempts >= 1`, `retry.initial-delay > 0`, `max-delay >= initial-delay`,
  `multiplier >= 1`, `retry.window > 0`, `dedup.window >= retry.window + 60s`,
  `dedup.max-entries >= 1`, `results.window >= retry.window + 60s`, `results.max-entries >= 1`,
  `reservation-timeout > 0`, colas `>= 1`. Un valor inválido deja el módulo sin activar y falla
  explícito; no se aplican defaults silenciosos fuera de los valores mostrados al instalar.
  En el backend no existe `reservation-timeout`; `results.window` también debe ser
  `>= retry.window + 60s` para su dedup de `RESULT`.
- `retry.window` es el plazo máximo desde el primer envío de una operación para recibir ACK/NACK;
  al agotarse, se emite `RESULT TIMED_OUT`/`NACK` según el caso y se registra la métrica.

### 7.2 Backend — `config/sync-velocity-client/config.yml`

```yaml
config-version: 1.0
security:
  secret-env: TEXTFORMATTERSUITE_VELOCITY_SECRET
  clock-skew: 2m
protocol:
  min-version: 1
  max-version: 1
retry:
  window: 30s
  max-attempts: 6
  initial-delay: 250ms
  max-delay: 4s
  multiplier: 2.0
dedup:
  window: 10m
  max-entries: 100000
results:
  window: 10m
  max-entries: 100000
queues:
  inbound-capacity: 4096
  outbound-capacity: 10000
  delivery-capacity: 4096
  delivery-workers: 2
```

- El backend no tiene `routes` ni lista de servidores. Solo publica su sesión y su catálogo.
- El sink se llama `velocity`; el pipeline lo selecciona con `outputs: [sync.velocity]` en
  `config/suite/config.yml`. Si el sink no está activo o el transporte no tiene portador, el envío
  devuelve fallo explícito al pipeline; no se descarta en silencio.
- `delivery-workers` acota los hilos que ejecutan `MessageDispatch`; la cola de entrega está
  acotada por `queues.delivery-capacity`. Al llenarse: `NACK OVERLOADED`/`QUEUE_FULL` sin entrega.

## 8. Reintentos, ACK perdido y deduplicación

- **Dedup backend:** clave `(origin, messageId, targetWorld)` con `targetWorld` ausente tratado
  como token distinto de cualquier mundo (dos rutas al mismo servidor con mundos distintos, o
  `null` y `world`, son entregas distintas). El backend nunca debe deduplicar solo por
  `(origin, messageId)`. Al recibir un `DELIVER` nuevo se registra estado
  `IN_FLIGHT` antes de entregar. Al terminar con éxito pasa a `DELIVERED` y se guarda el `ACK`
  (incluidos contadores y `duplicate=false`/`true`); al fallar se guarda `FAILED` y el `NACK`.
  Duplicado concurrente espera el resultado de la misma clave y devuelve el mismo resultado; nunca
  hay dos entregas simultáneas para la misma clave.
- **Dedup proxy:** clave `(originServer, messageId)` para `ROUTE`. Guarda la respuesta
  `ACK/NACK stage=route`; un `ROUTE` reintentado por ACK perdido devuelve exactamente esa respuesta
  y **no** vuelve a resolver ni a encolar `DELIVER`. Los `DELIVER` se identifican por la clave de
  entrega `(origin, messageId, targetServer, targetWorld)`; el proxy puede reintentar cada destino
  con el mismo `messageId` sin confundir dos mundos del mismo servidor.
- **ACK perdido backend→proxy:** si el proxy recibe `ACK delivery` pero el `RESULT` al origen se
  pierde, el proxy reintenta el `RESULT` con el mismo `resultId` hasta recibir `RESULT_ACK` (o
  agotar `results.window`). Si el origen no recibió el `RESULT`, el `RESULT_ACK` no llega y el
  proxy lo reenvía; el origen deduplica por `resultId` en `results.window`, registra una sola vez
  el resultado y responde siempre `RESULT_ACK`. Un `ROUTE` duplicado del origen devuelve el
  `ACK stage=route` cacheado sin reenviar entregas, y además reenvía inmediatamente todos los
  `RESULT` de ese `messageId` que sigan sin `RESULT_ACK`. Si el `RESULT_ACK` se pierde, el
  reintento del proxy obtiene otro `RESULT_ACK`; si el backend perdió el ACK de vuelta, el proxy
  reintenta `DELIVER`, el backend encuentra `DELIVERED` y responde `ACK duplicate=true` sin volver
  a entregar.
- **`RESULT_ACK` perdido:** si el `RESULT` llega al origen y este lo procesa pero el `RESULT_ACK`
  se pierde, el proxy puede reenviar el mismo `RESULT`; el origen no repite efectos (solo registra
  y confirma) porque la clave de dedup de resultados es `resultId`, no `messageId`.
- **Identidad inmutable de `RESULT`:** `resultId` se genera una sola vez cuando un destino lógico
  `(messageId, targetServer, targetWorld)` alcanza un desenlace terminal (`DELIVERED`, `DUPLICATE`,
  `REJECTED` o `TIMED_OUT`) y nunca cambia de `outcome`/`code` ni de `resultId`; cada reenvío usa
  un `envelopeId`/`nonce` nuevos y el mismo cuerpo lógico. El proxy reserva una plaza en el
  almacén de resultados junto con cada plaza de cola antes del `ACK route`; por tanto un resultado
  terminal siempre tiene sitio para registrarse. El almacén está acotado por `results.max-entries`
  y limpia primero entradas vencidas; si tras limpiar sigue lleno, se rechaza la ruta nueva con
  `OVERLOADED` sin aceptar ni entregar. Cada resultado expira a los `results.window` desde su
  creación, sin renovar el plazo con cada reintento.
- **Expiración sin `RESULT_ACK`:** mientras no haya `RESULT_ACK`, el proxy reintenta `RESULT` con
  el backoff de `retry` (sin límite de `max-attempts`, limitado solo por `results.window`). Al
  vencer `results.window` sin confirmación se elimina la entrada, se libera la plaza, se registra
  `RESULT_EXPIRED_UNACKED` y se deja de reintentar; un `RESULT_ACK` posterior se ignora como
  `LATE_RESULT_ACK`. Un `ROUTE` duplicado posterior devuelve el `ACK route` cacheado y solo reenvía
  resultados vivos sin confirmar: **un resultado vencido no se regenera ni se reenvía**. La
  garantía que se pierde es la de observabilidad/confirmación del desenlace en el emisor: el
  emisor no puede asumir éxito ni fallo si nunca recibió el `RESULT`; la entrega al destino sigue
  siendo at-least-once y, agotada también `dedup.window`, un nuevo `ROUTE` con el mismo
  `messageId` se trata como mensaje nuevo y puede entregarse otra vez. El origen deduplica los
  `RESULT` recibidos por `resultId` durante su propio `results.window`; un `RESULT` tardío nunca
  reejecuta la entrega, solo registro/métrica.
- **Ciclo de reservas de cola:** la plaza de cola y la de resultado viven en el mismo lock. Una
  reserva `RESERVED` no cuenta como envío hasta el commit; el commit exitoso la transforma en
  `QUEUED` y la mantiene ocupada hasta el desenlace terminal; el rollback o vencimiento de
  `reservation-timeout` la devuelve a libre sin `ACK`. Si `stop()`/descarga interrumpe el commit,
  se hace rollback de todas las reservas de la ruta, se responde `NACK RESERVATION_EXPIRED` si el
  canal sigue disponible y no queda ninguna entrega parcial. Un lease nunca se reutiliza entre
  rutas ni se libera dos veces.
- **Backend entrega y muere antes de guardar `DELIVERED`:** no hay persistencia en v1; tras
  reinicio la dedup se pierde y el reintento puede volver a entregar. Se documenta como límite
  exactly-once: no se promete supresión de duplicados a través de un reinicio del receptor. Para
  superar ese límite en el futuro será obligatorio persistir de forma transaccional la intención y
  el resultado, no bastará un archivo de dedup suelto.
- **Reintentos:** programador de un solo hilo por rol; cada envío pendiente usa backoff exponencial
  con jitter acotado: `initial-delay * multiplier^(n-1)` limitado a `max-delay`, máximo
  `max-attempts` o hasta `retry.window`. Los reenvíos de `RESULT` no usan `max-attempts` y siguen
  hasta `RESULT_ACK` o `results.window` (§ arriba). Cada intento es un frame físico nuevo
  (`envelopeId` y `nonce` nuevos) con el mismo `messageId`/`resultId`. `NACK` no se reintenta; `ACK` de ruta detiene el
  reintento de `ROUTE`, pero el proxy mantiene reintentos de cada `DELIVER` hasta ACK/NACK o
  `retry.window`. Un ACK tardío tras timeout se acepta solo dentro del dedup; si llega después de
  expirar la ventana se registra como `LATE_ACK` y no revive la operación.
- **Ventana:** `dedup.window` de ambos roles debe ser `>= retry.window + 60s`; por defecto 10 min
  frente a 30 s. La dedup no evicta entradas no expiradas para hacer sitio: si
  `dedup.max-entries` está lleno se limpian expiradas y, si sigue lleno, se rechaza el mensaje
  nuevo con `OVERLOADED`/`QUEUE_FULL` sin entregar. Las entradas se eliminan solo por TTL o al
  apagar.
- **Colas:** todas las colas de entrada/salida son acotadas. Al llenarse se rechaza explícitamente
  (NACK/`SyncResult.HostFailure`/métrica), nunca se descarta en silencio ni se bloquea el hilo de
  red/tick. `outbound-capacity` mide frames pendientes por rol; `inbound-capacity` frames en espera
  de procesar.

## 9. Seguridad y origen

- HMAC-SHA-256 sobre cabecera y payload con clave `Secret` de al menos 32 bytes; comparación
  constante; nonce y timestamp contra replay; `envelopeId` y `messageId` no sustituyen la
  autenticación.
- El proxy ignora cualquier `origin` o `server` del payload y usa `ServerConnection` de Velocity
  como origen real. Rechaza tráfico de jugador/cliente en el canal y cancela su reenvío.
- El backend solo acepta frames del canal configurado que pasen HMAC y timestamp; el único emisor
  legítimo es el proxy. Un backend no puede inyectar frames con origen falso porque el proxy
  sobrescribe el origen desde la conexión y el receptor confía en la firma del proxy.
- Los secretos se cargan a `Secret`, no se escriben en logs, ni en `toString`, ni en errores; se
  cierran/zeroizan al apagar. La configuración no admite secreto literal.
- Un backend comprometido con la clave compartida puede originar tráfico autenticado, pero no
  suplantar otro servidor ante el proxy (el origen real es la conexión). La rotación de clave y
  secretos por servidor quedan fuera de v1; no se aceptan dos claves activas simultáneas.
- Límites de frame/payload, JSON estricto, colas acotadas y dedup acotada evitan agotamiento
  trivial de memoria/CPU. Un frame no autenticado nunca produce respuesta de error.

## 10. Hilos, métricas y observabilidad

- Hilos de red/tick de Velocity, Bukkit y Fabric solo copian bytes y encolan; el motor proxy usa un
  ejecutor de control de un hilo más el planificador de reintentos; el motor backend usa un hilo
  emisor y `delivery-workers` para `MessageDispatch`. Nada de `synchronized` sobre el hilo de tick.
- El host y los adaptadores no interpretan frames; no hay lógica de feature en `velocity-host`,
  `sync-bukkit` ni `sync-fabric`.
- Métricas mínimas por rol: frames recibidos/enviados por tipo, fallos HMAC, replay, dedup
  hit/miss, `UNKNOWN_SERVER`, `SERVER_OFFLINE`, `UNKNOWN_WORLD`, `NO_ROUTE`, `WORLD_QUERY_TIMEOUT`,
  ACK/NACK por stage, `RESULT` por outcome, `RESULT_ACK`/reintentos de `RESULT`, reintentos,
  timeouts, cola llena, `NO_CARRIER`, `PAYLOAD_TOO_LARGE`, `DELIVERY_FAILED`. Se exponen por el
  servicio de métricas del módulo; logs
  estructurados con `origin`, `target`, `messageId`, `code` y sin contenido del mensaje ni secreto.
- No se añade endpoint HTTP ni comando mágico en esta feature; la verificación usa logs/métricas y
  el `DispatchOutcome`/`SyncResult` existentes.

## 11. Plan de implementación y pruebas

Cada fase deja código, tests de regresión, documentación y gate verde; no se avanza con stubs ni
con features activas a medias.

1. **Contratos y limpieza.** `core-api`: puertos `VelocityProxyTransport`,
   `VelocityBackendTransport`, `VelocityWorldDirectory`, `MessageOrigin` y exclusión por origen en
   stage `sync`; `MessageCodec` lossless para formatos, tooltips, idioma de actor y canal de
   `Direction.SPECIFIC`; eliminar tipos viejos `VelocityConnection*`/`VelocitySettings` y el sink
   actual. Tests de contrato y `checkArchitecture` (neutrales sin SDK; `velocity-host` sin features).
   Regresiones obligatorias: round-trip de `MessageCodec` con objetos original/reconstruido,
   supresión por `origin.sinkBackend` en plan heredado y declarado, `deliverTo` con lista vacía como
   fallo y sin dedup global, y servicios de proxy que fallan localmente.
2. **Protocolo y seguridad.** `sync-velocity-core`: encoder/decoder estricto, límites, HMAC,
   nonce, timestamp, códigos, envelopes, catálogo, resolución de rutas, dedup y reintentos. Tests:
   goldens byte a byte, round-trip, mutaciones de cabecera/JSON, HMAC inválido, replay, skew,
   oversized, campos extra, ACK perdido, `RESULT`/`RESULT_ACK` perdidos, expiración de `RESULT`,
   reintento/dedup, dos mundos del mismo servidor, `null` y mundo como claves distintas, reserva
   atómica de cola, vencimiento/rollback de reserva, cola llena y shutdown.
3. **Host Velocity.** `velocity-host` con `SuiteRuntime`, `PlatformPorts` de proxy, bootstrap
   `ProxyInitializeEvent`/`ProxyShutdownEvent`, `VelocityProxyTransport` real, configuración del
   host y empaquetado reproducible. Tests con fakes de API Velocity y arranque/parada del host,
   incluido que cualquier entrega local en el proxy falla explícitamente y nunca produce `ACK`.
4. **Rol proxy.** `sync-velocity-proxy`: `REGISTER`/catálogo, preflight de rutas, errores exactos,
   `WORLD_QUERY`, fan-out por destinos, reserva atómica antes de `ACK route`, `RESULT`/
   `RESULT_ACK`, métricas, recarga/desactivación. Tests de integración con transporte fake y
   `MessageCodec` real.
5. **Rol backend y adaptadores.** `sync-velocity-client`, puertos en `sync-bukkit`/`sync-fabric`,
   sink `velocity`, publicación de mundos, recepción, validación de mundo, entrega con
   `Direction.world`, origen `velocity` sin reemisión, ACK/NACK y carreras de descarga de mundo.
   Tests de loop-prevention, ACK perdido con dos backends reales de prueba y predicado de ACK:
   `READY`, `failed==0`, `discarded==0`, outcome local exitoso; `NO_PIPELINE`/`INVALID`/ausencia
   de backend local y fallo local producen NACK.
6. **Distribución y documentación.** Nuevas publicaciones, `package.list` de los tres artefactos,
   defaults, `settings.gradle`, cobertura, READMEs, `docs/wiki/06-Sync.md`, FAQ y guía de
   migración corregidos (sin afirmar soporte antes de estar implementado). Retirar la wiki/config
   que instala `sync-velocity-core` viejo en backends y el canal/default actuales.
7. **Verificación.** Unit tests de protocolo/seguridad/dedup/retry, integración proxy↔dos backends
   con plugin-message fake, pruebas de configuración inválida, y gate completo
   `./gradlew build checkArchitecture checkLocks --no-daemon`, `cd src/web-editor && npm run check`
   si aplica, `git diff --check`. El E2E real con Velocity/Paper/Fabric se ejecuta después de
   `1.0.0` (ADR-034/E2E.1), no se declara verde antes.

## 12. Criterios de aceptación

- No queda código del plugin/sink viejo ni default `* -> chat.hub` ni `dynamicDiscovery`.
- `velocity-host` es el único módulo que importa `com.velocitypowered`; `sync-velocity-core` es
  neutral y compartido; los roles proxy/backend no contienen SDK de plataforma.
- `velocity-host` no simula entrega local: `ChatDelivery`/`PermissionChecker` fallan de forma
  explícita y ninguna entrega local del proxy produce `ACK`.
- `MessageCodec` conserva `Formats.formats()`, formatos de tooltips, `Actor.language()` y el canal
  de `Direction.SPECIFIC`; el round-trip compara objetos originales y reconstruidos.
- El camino entrante usa `deliverTo` con una lista explícita no vacía, no `deliver()` con dedup
  global por `message.id`; una lista vacía se rechaza y nunca se interpreta como éxito.
- El `ACK delivery` exige `READY`, `failed==0`, `discarded==0` y un outcome local exitoso; `queued`
  cuenta como aceptación y cero destinatarios es éxito. Los demás sinks no invalidan la entrega
  local. `NO_PIPELINE`, `INVALID`, ausencia del backend local o fallo local producen NACK.
- No se declara FIFO por destino, canal ni servidor: `Ordering.NONE` es el contrato vigente.
- Un chat de A a `chat.global` llega solo a los destinos configurados; `world` restringe en el
  backend destino; `UNKNOWN_SERVER`, `SERVER_OFFLINE`, `UNKNOWN_WORLD`, `NO_ROUTE` y ruta ambigua
  producen error explícito sin entrega ni difusión.
- El destino nunca reemite por `sync.velocity`; el origen no recibe eco automático.
- ACK perdido no duplica entrega dentro del proceso; la ventana de dedup cubre toda la ventana de
  reintentos; dos destinos del mismo servidor con mundos distintos se entregan ambos porque la
  clave backend incluye `targetWorld`; `RESULT` se confirma con `RESULT_ACK` y se reintenta sin
  duplicar efectos; reservas de cola atómicas tienen commit/rollback y vencimiento explícitos; la
  expiración de `RESULT` sin ACK está definida y documenta la garantía perdida; reinicio del
  receptor no promete exactly-once y está documentado.
- El secreto es `Secret`, nunca aparece en logs/config clara; el origen es el de la conexión
  Velocity; replay/HMAC/timestamp inválidos se rechazan.
- Configuración inválida, cola llena, falta de portador o puerto ausente fallan explícitamente; no
  hay stubs, no-ops ni estados de éxito falsos.
