# host-velocity — bootstrap Velocity

> **Purpose**: adaptador de plataforma para el proxy Velocity. Crea los puertos
> neutrales, registra `VelocityProxyTransport` y los servicios de host, y
> arranca `SuiteRuntime`. No implementa federación, rutas, canales, mundos ni
> entrega local.

---

## 1. Responsibilities

- **Entry point** — `VelocityHostPlugin` con `@Plugin(id="textformatter-suite-velocity")`,
  constructor inyectado `(ProxyServer, @DataDirectory Path)` y eventos
  `ProxyInitializeEvent`/`ProxyShutdownEvent`.
- **Platform ports** — `VelocityPlatformPorts` implementa `info`, `send`,
  `findActor`, `onlineActors`, `hasPermission` y `registerCommand`. `deliver`
  falla explícitamente: el proxy no es backend de jugadores.
- **Transporte real** — `VelocityProxyTransportAdapter` registra el canal
  `textformatter:velocity-sync`, acepta únicamente frames cuyo origen real sea
  un `ServerConnection`, ignora clientes y canales ajenos, y valida el envío a
  servidores conectados. Propaga `TransportException` si no puede enviar.
- **Servicios de host**:
  - `VelocityActorDirectory` — solo población local del proxy; consultas de
    mundo vacías; no inventa jugadores remotos.
  - `VelocityChatDelivery` — `deliver`, `deliverConsole` y `playSound` lanzan
    `UnsupportedOperationException`; `hasSound` es `false`.
  - `PermissionChecker` — fail-closed para toda operación.
  - `VelocityPlaceholderResolver` — sin PlaceholderAPI en proxy; devuelve el
    texto sin cambios y declara `available() == false`.
- **Bootstrap** — registra `ChatDelivery`, `ActorDirectory`, `PermissionChecker`,
  `UserLanguageStore`, `PlaceholderResolver`, `PluginLogger`, `PlatformHandle` y
  `VelocityProxyTransport` antes de `runtime.start()`; después registra la raíz
  de comandos neutral.
- **Configuración** — `DefaultConfigInstaller` instala los defaults base de
  `config/suite/` (`config.yml`, `commands.yml`, `messages.yml`) sin sobrescribir
  archivos existentes.

## 2. Non-responsibilities

- **Sin features** — no importa `syncvelocity`, textformatter, iflow, mensajes,
  presets, tester ni sinks.
- **Sin protocolo ni rutas** — el frame, HMAC, dedup, catálogo, reintentos y
  reservas y motores viven en `sync-velocity-core`; el rol proxy se publica con
  el paquete `sync-velocity-proxy`.
- **Sin sink local** — no existe entrega local en el proxy ni éxito simulado.
- **Sin E2E real** — compila y supera tests automatizados; la prueba en
  servidores Velocity/Paper/Fabric reales queda para después de `1.0.0`.

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | Puertos neutrales (`PlatformPorts`, `VelocityProxyTransport`, etc.) |
| `core-render` | Compile | `ChatDelivery` y Adventure |
| `suite-runtime` | Compile | Composition root y `DefaultConfigInstaller` |
| `adventure-api` | Compile | Componentes de feedback |
| `velocity-api` | CompileOnly/Test | SDK de Velocity, único importado por este módulo |
| `javax.inject` | CompileOnly/Test | Inyección del constructor de plugin |

## 4. Main Components

| Component | Role |
|-----------|------|
| `VelocityHostPlugin` | Ciclo de vida, registro de servicios y arranque/parada |
| `VelocityPlatformPorts` | `PlatformPorts` sobre Velocity y comandos |
| `VelocityProxyTransportAdapter` | Transporte real proxy↔servidores |
| `VelocityActorDirectory` | Población local del proxy |
| `VelocityChatDelivery` | Fallo explícito de entrega local |
| `VelocityPlaceholderResolver` | Placeholder neutro sin soporte externo |

## 5. Tests

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew :src:host-velocity:test --no-daemon
```

Cubren arranque/parada del host, registro de servicios, rechazo de entrega
local y permisos fail-closed, comandos, directorio local, autenticación por
`ServerConnection`, canales ajenos, orígenes cliente, ciclo de conexión de
servidores, envío/errores explícitos y limpieza del transporte.

## 6. Related modules

- [host](../pipeline/README.md)
- [suite-runtime](../../core/runtime/README.md)
- [core-api](../../core/api/README.md)
- [sync-velocity-core](../../sync/velocity/core/README.md)
