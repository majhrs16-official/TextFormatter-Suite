# host-bukkit — bootstrap Bukkit/Paper

> **Purpose**: adaptador de plataforma. Crea los puertos de Bukkit, registra los
> servicios que posee el adapter y arranca `SuiteRuntime`. No construye
> features ni captura eventos de chat.

---

## 1. Responsibilities

- **Entry point** — `TextFormatterSuitePlugin extends JavaPlugin`.
- **Platform ports** — `SpigotPlatformPorts` implementa `info`, `deliver`,
  `send`, `findActor`, `onlineActors`, `hasPermission` y `registerCommand`.
- **Adapter services**:
  - `SpigotActorDirectory` — resuelve jugadores/consola y su idioma.
  - `SpigotChatDelivery` — entrega componentes Adventure y sonidos.
  - `SpigotPlaceholderResolver` — PlaceholderAPI + placeholders internos.
- **Runtime bootstrap** — crea `SuiteRuntime`, registra `ChatDelivery`,
  `ActorDirectory`, `PermissionChecker`, `UserLanguageStore`,
  `PlaceholderResolver`, `PluginLogger` y `PlatformHandle`, y llama a `runtime.start()`.
- **Default configuration** — `DefaultConfigInstaller` copia los defaults del
  host a `config/suite/` y los de cada módulo a `config/<module>/`; no migra
  archivos de la raíz plana ni sobrescribe configuración existente.
- **Root command** — `runtime.registerCommands()` registra el árbol neutral en
  el `CommandMap`; `plugin.yml` ya no declara `/suite`. La raíz y sus aliases
  se leen de `config/suite/commands.yml` (default copiado desde
  `defaults/commands.yml`); `/suite reload` re-registra el comando o informa
  `RESTART_REQUIRED`.
- **In-world adapter** — `SpigotInWorldListener` consume `InWorldService` y
  `MessageRenderer` desde el runtime.

## 2. Non-responsibilities

- **No features** — no importa `textformatter`, `chattranslator`, `iflow-*`,
  `messages`, `presets`, `tester` ni sinks.
- **No eventos de chat/join/quit/death** — pertenecen a `sync-bukkit` (F4c).
- **No bootstrap heredado** — los helpers de arranque legacy fueron
  retirados.
- **No árbol de comandos duplicado** — F4d lo eliminó.

### Empaquetado del host (ADR-042)

El shadow JAR contiene bootstrap mínimo y seed embebido de `manager-spi`,
`manager-core` y `manager-apt` en `META-INF/suite/seed/` con `SHA256SUMS`.
No incluye features descargables. El build es reproducible, fusiona
`META-INF/services`, relocaliza dependencias de terceros del host y verifica
que el seed y los hashes estén presentes y que no se cuelen features o clases
de implementación del manager en la raíz. Actualizar un paquete `host-*` o de
manager deja `RESTART_REQUIRED`; el JAR externo del host puede reemplazarse en
disco de forma atómica, pero sus clases no se cambian en caliente.

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api` | Compile | Contratos neutrales |
| `core-render` | Compile | `ChatDelivery` |
| `suite-runtime` | Compile | Composition root y `DefaultConfigInstaller` |
| `adventure-platform-bukkit` | Compile | `BukkitAudiences` |
| `adventure-api` | Compile | Componentes |
| `paper-api` | CompileOnly | SDK de Bukkit/Paper |
| `placeholderapi` | CompileOnly | PlaceholderAPI |
| `sync-bukkit` | Test only | Fixture de `InWorldHandler` para tests de listener |

## 4. Main Components

| Component | Role |
|-----------|------|
| `TextFormatterSuitePlugin` | `onEnable`/`onDisable`, puertos y arranque del runtime |
| `SpigotPlatformPorts` | `PlatformPorts` sobre Bukkit |
| `SpigotActorDirectory` | `ActorDirectory` |
| `SpigotChatDelivery` | `ChatDelivery` |
| `SpigotPlaceholderResolver` | `PlaceholderResolver` |
| `SpigotInWorldListener` | Adapter de `InWorldService` |
| `SpigotTestProbe` | `TestProbe` neutral (sin cablear todavía) |

## 5. Data Flow

```text
onEnable()
  ↓
BukkitAudiences + SpigotActorDirectory + YamlUserLanguageStore
  ↓
SpigotPlatformPorts
  ↓
new SuiteRuntime(folder, ports, logger)
  ↓
registerPlatformService(...)
  ↓
runtime.start() → activa paquetes y construye el pipeline
  ↓
runtime.registerCommands() → CommandMap
  ↓
onDisable() → runtime.close()
```

## 6. Exploration path

1. `TextFormatterSuitePlugin.java`
2. `SpigotPlatformPorts.java`
3. `SpigotChatDelivery.java`
4. `SpigotActorDirectory.java`
5. `SpigotInWorldListener.java`

## 7. Related modules

- [host](../../core/pipeline/README.md)
- [suite-runtime](../../core/runtime/README.md)
- [core-render](../../core/render/README.md)
- [host-fabric](../fabric/README.md)
