# TextFormatter Suite — Source Code Map

> **Purpose**: This is the entry point for exploring the TextFormatter Suite source code. It maps the real module structure, responsibilities, dependencies, and entry points so you can navigate the codebase efficiently.

---

## 1. Architecture at a Glance

```
TextFormatter Suite
│
├── core/
│   ├── api               → core-api: interfaces, SPI, domain types
│   ├── kernel            → kernel: module loading & dependency resolution
│   ├── render            → core-render: render contracts and adapters
│   ├── runtime           → suite-runtime: composition root
│   ├── pipeline          → host: neutral pipeline, dispatch, configuration
│   ├── logger            → logger
│   └── transport         → transport: HTTP and codecs
│
├── manager/
│   ├── spi               → manager-spi: package metadata and manifests
│   ├── core              → manager-core: installer and package database
│   └── apt               → manager-apt: repositories and resolver
│
├── host/
│   ├── bukkit            → host-bukkit: Bukkit/Paper bootstrap (Java 21)
│   ├── fabric            → host-fabric: Fabric bootstrap (Java 21)
│   └── velocity          → host-velocity: Velocity proxy bootstrap (Java 21)
│
├── sync/
│   ├── bus               → sync-bus
│   ├── common            → sync-common (DEPENDENCY)
│   ├── bukkit            → sync-bukkit: Bukkit/Paper event capture + in-world
│   ├── fabric            → sync-fabric: Fabric event capture + in-world
│   ├── velocity/core     → sync-velocity-core: neutral Velocity protocol/security core + engines
│   ├── velocity/proxy    → sync-velocity-proxy: proxy federation role (Platform velocity)
│   ├── velocity/client   → sync-velocity-client: backend velocity sink role
│   ├── discord/{core,jda,jdk} → sync-discord, -jda, -jdk
│   ├── telegram          → sync-telegram
│   ├── http              → sync-http
│   ├── websocket         → sync-websocket
│   └── socket            → sync-socket
│
├── packages/
│   ├── textformatter, messages
│   ├── translation/{chattranslator,gtranslate,ltranslate,coretranslator}
│   ├── iflow/{hub,16,32,wasm,firewall}
│   └── presets, observability, extension-api, tester
│
├── tools/web-editor
└── harness/{loadtest,performance,example-extension,fixtures}
```

**Key architectural principles observed in code:**
- `core-api` has **zero dependencies** on other modules — it defines contracts only
- `kernel` depends only on `core-api` — loads modules via SPI
- `host` is the **neutral pipeline** — dispatch, config and message catalog; it does not depend on features or `kernel`
- `suite-runtime` is the composition root — it builds the pipeline from installed packages and owns package lifecycle
- Platform adapters (`host-bukkit`, `host-fabric`, `host-velocity`) depend only on `core-api`, `core-render`, `suite-runtime` and their SDK
- Event capture lives in downloadable `sync-bukkit`/`sync-fabric` packages, not in the host JAR
- Commands live in the neutral `api.command` tree; the hosts only register the root adapter (F4d)
- Sync modules depend on `core-api`; technology adapters add `transport`, JDA or a platform SDK
- Feature libraries that do not cross an API boundary are `DEPENDENCY` packages (`snakeyaml`, `json`, `gson`, `java-websocket`, `chicory`, `prometheus`, `spring-expression`, `jackson-databind`, `jda`); Adventure stays on the host because `core-render` exposes its types
- Host shadow JARs contain only the bootstrap/runtime; `verifyShadowJarHasNoFeatures` fails the build if a feature leaks in
- `modulePackage` builds a reproducible ZIP plus `.sha256`; `thirdPartyPackages` builds dependency ZIPs; `moduleRepository` writes `packages.list` and `SHA256SUMS` for a public base URL
- **No circular dependencies** between core modules

---

## 2. Directory Map

| Directory | Responsibility | Depends On | Used By |
|-----------|----------------|------------|---------|
| `core-api` | Core interfaces, SPI, domain types and cross-package contracts (Module, Actor, Channel, ChannelRegistry, Router, TranslationService, SyncConnector, MessageRenderer, CommandRegistry, etc.) | — | **All modules** |
| `kernel` | Module discovery, dependency graph, loading, SPI resolution | `core-api` | `suite-runtime`, `manager-core`, test fixtures |
| `textformatter` | Template rendering (MiniMessage), placeholders | `core-api` | `host`, `host-bukkit`, `host-fabric` |
| `iflow` | Hub de selección: descubre `IflowBackend`, publica `IflowHub` y `Router`, aplica `engine`/`fallback-on-unavailable` desde la clave `config` del módulo vía `ConfigStorage` | `core-api`, `storage-core` | `suite-runtime`, `host-bukkit`, `host-fabric` |
| `iflow-16` | VM legacy 16-bit flat 64KB + SoftMMU 4KB, bytecode `.flow` v2, `HOST` v2, fuel, `VmPolicyEngine`, `VmInterpreter`, `SoftMMU` | `core-api`, `logger` (dependency package) | `iflow` (backend), `host` legacy |
| `iflow-32` | Núcleo VM de 32 bits: ROM `FLOWROM` v4 (BIOS XIP separado, ADR-047), ISA v3, MMU paginada, bus MMIO, dispositivos y `HOST` v3; configuración por `ConfigStorage` en capa de integración; publica `IflowBackend`/`Router` en el hub | `core-api`, `storage-core`, `logger` | `iflow` (backend), `suite-runtime` |
| `iflow-wasm` | Motor WebAssembly (`.wasm`) con Chicory; contrato v3, `WasmPolicyRouter`, SHA-256 obligatorio y hot-reload; publica `IflowBackend` | `core-api`, `com.dylibso.chicory:runtime` | `iflow` (backend), `host` legacy |
| `iflow-firewall` | Motor de reglas SpEL legacy restaurado desde `933bdd3^` (`DefaultRouter`, `RuleExpressionEvaluator`, `Rule`, `TransformOp`) + validador del grafo del editor | `core-api`, `storage-core`, `spring-expression`, `jackson` | `iflow` (backend), `host` legacy, web editor |
| `coretranslator` | Expansión PlaceholderAPI legacy `%cot_*`; Bukkit-only, *deprecated*, mantenida | `core-api`, Paper API, PlaceholderAPI | `host-bukkit` (instalado por el Manager) |
| `host` | Neutral pipeline engine (`PipelineEngine`, `RecipientResolver`, `DeliveryExecutor`) and config loading; feature-free | `core-api`, `core-render`, `snakeyaml`, `gson` | `suite-runtime` |
| `messages` | Message catalog (serialized message formats) | — | `host`, `host-bukkit`, `host-fabric` |
| `transport` | Transport abstraction (Transport, HttpTransport, MessageCodec) | `core-api` | `sync-http`, `sync-socket`, `sync-discord`, `gtranslate`, `ltranslate` |
| `gtranslate` | Google Translate API provider | `core-api`, `transport` | `host`, `host-bukkit`, `host-fabric` |
| `ltranslate` | LibreTranslate API provider | `core-api`, `transport` | `host`, `host-bukkit`, `host-fabric` |
| `observability` | Prometheus metrics and health checks (HTTP `/metrics`/`/health`) | `core-api`, `storage-core`, Prometheus | `host-bukkit`, `host-fabric` |
| `presets` | Preset catalog, YAML import/export and storage-backed canonical persistence (no execution engine) | `core-api`, `storage-core`, `snakeyaml` | `suite-runtime` (paquete `PACKAGE`; comandos `presets list/apply`) |
| `manager-spi` | Package metadata, manifests, versions and repository config | `core-api` | `manager-core`, `manager-apt`, `suite-runtime`, hosts |
| `manager-core` | Package installer, local package database, durable journal, versioned layout | `core-api`, `manager-spi`, `kernel` | `manager-apt`, `suite-runtime` |
| `manager-apt` | Repository manager, dependency resolver, stage-1 cache, batch installer/facade | `core-api`, `manager-spi`, `manager-core` | `suite-runtime` |
| `extension-api` | Extension system API (Extension, ExtensionContext, ExtensionModule) with `ConfigStorage`-backed per-extension config | `core-api`, `storage-core` | `example-extension`, `host-bukkit`, `host-fabric` |
| `performance` | Hotspot detection, profiling, cache/memory optimization | `core-api` | `host-bukkit`, `host-fabric` |
| `sync-http` | HTTP webhook sync sink | `core-api`, `transport` | `host-bukkit`, `host-fabric` |
| `sync-socket` | TCP/UDP sync sinks | `core-api`, `transport` | `host-bukkit`, `host-fabric` |
| `sync-discord` | Neutral Discord sink; selects a `DiscordConnectionFactory` by config | `core-api`, `sync-common` | `host-bukkit`, `host-fabric` |
| `sync-discord-jda` | JDA `discord-transport` adapter (provides the capability) | `core-api`, JDA | `host-bukkit` |
| `sync-discord-jdk` | JDK WebSocket/REST `discord-transport` adapter | `core-api`, `transport` | optional |
| `sync-telegram` | Telegram sync sink | `core-api`, `transport` | `host-bukkit`, `host-fabric` |
| `sync-websocket` | WebSocket sync sink | `core-api` | `host-bukkit`, `host-fabric` |
| `sync-velocity-core` | Neutral federation protocol, security, dedup, retry, queue/result ledger and proxy/backend engines | `core-api`, `transport` | `sync-velocity-proxy`, `sync-velocity-client` |
| `sync-velocity-proxy` | Proxy federation role on `host-velocity`: strict config, routes, sessions, preflight, fan-out, ledger and retries | `core-api`, `sync-velocity-core` | `host-velocity` (Platform `velocity`) |
| `sync-velocity-client` | Backend federation role: publishes neutral `velocity` sink, registration/catalog, multi-world dedup, local delivery and ACK/NACK | `core-api`, `sync-velocity-core` | `host-bukkit`, `host-fabric` |
| `sync-bus` | Unified fan-out, deduplication, retries and sink lifecycle | `core-api` | `host-bukkit`, `host-fabric` |
| `sync-common` | Shared storage-backed config reader, scalar coercion and neutral event helpers (`DEPENDENCY`) | `core-api`, `storage-core` | `sync-*`, `sync-bukkit`, `sync-fabric` |
| `sync-bukkit` | Bukkit/Paper event capture + in-world domain (signs, containers, books, WORLD/RADIUS, click/hover); `PACKAGE`, Platform `spigot` | `core-api`, `sync-common`, Paper API | `host-bukkit` (instalado por el Manager) |
| `sync-fabric` | Fabric event capture + in-world domain (signs, containers, books, WORLD/RADIUS, click/hover); `PACKAGE`, Platform `fabric` | `core-api`, `sync-common`, Fabric API/Minecraft | `host-fabric` (instalado por el Manager) |
| `host-bukkit` | Bukkit/Paper bootstrap and platform ports | `core-api`, `core-render`, `suite-runtime`, Paper API | — (leaf) |
| `host-fabric` | Fabric bootstrap and platform ports | `core-api`, `core-render`, `suite-runtime`, Fabric API/Minecraft | — (leaf) |
| `host-velocity` | Velocity proxy bootstrap, neutral ports and real proxy transport | `core-api`, `core-render`, `suite-runtime`, Velocity API | — (leaf) |
| `example-extension` | Example extension implementation (`ExtensionModule` + `ModuleActivator` service) | `extension-api` | `suite-runtime` (test de integración) |
| `loadtest` | Load testing utilities | — | `host-fabric` |
| `tester` | Runtime pipeline test service behind the neutral `TestProbe`; packaged as `PACKAGE` | `core-api` | `host-bukkit` (`SpigotTestProbe`), `host-fabric` (`FabricTestProbe`), `suite-runtime` |

---

## 3. Module Index

| Module | Purpose | Main Responsibility | Key Classes | Entry Points | README |
|--------|---------|---------------------|-------------|--------------|--------|
| `core-api` | Contracts & SPI | Define all platform-agnostic interfaces and shared contracts | `Module`, `ModuleActivator`, `ServiceRegistry`, `ModuleActivatedEvent`, `ActorDirectory`, `TranslationService`, `SyncConnector`, `Message`, `Channel`, `ChannelRegistry`, `Router` | — (no runtime entry) | [core-api/README.md](core/api/README.md) |
| `kernel` | Module system | Load modules, resolve deps, SPI | `ModuleLoader`, `ModuleGraph`, `ModuleDescriptor` | `ModuleLoader.load()` | [kernel/README.md](core/kernel/README.md) |
| `textformatter` | Formatting engine | Templates, placeholders | `DefaultTextFormatter`, `TemplateRenderer`, `TextFormatterActivator` | `TextFormatterActivator` | [textformatter/README.md](packages/textformatter/README.md) |
| `iflow-16` | VM legacy 16-bit flat 64KB + SoftMMU 4KB, bytecode `.flow` v2, `HOST` v2, fuel 100K, `VmPolicyEngine`, `VmInterpreter`, `SoftMMU` | `VmPolicyEngine`, `VmInterpreter`, `SoftMMU` | `Iflow16Activator` | [iflow-16/README.md](packages/iflow/16/README.md) |
| `iflow-32` | Núcleo VM v3 de 32 bits (ROM `FLOWROM` v4 con BIOS/XIP, ISA, MMU, MMIO, `HOST` v3) | `Iflow32Router`, `RomParser`, `Cpu`, `MachineMemory`, `HostAbi` | `Iflow32Activator` | [iflow-32/README.md](packages/iflow/32/README.md) |
| `iflow-wasm` | Motor WebAssembly con Chicory (W3.5, paridad ejecutable v3 con `iflow-32`) | `WasmModuleLoader`, `WasmContract`, `WasmPolicyRouter`, `IflowBackend` | `IflowWasmActivator` | [iflow-wasm/README.md](packages/iflow/wasm/README.md) |
| `iflow-firewall` | Motor SpEL legacy + grafo del editor | `DefaultRouter`, `RuleExpressionEvaluator`, `RuleConfigLoader`, `RuleGraph`, `FirewallConfig` | `IflowFirewallActivator` | — |
| `host` | Neutral pipeline | Dispatch, config, message catalog | `PipelineEngine`, `RecipientResolver`, `DeliveryExecutor`, `ConfigLoader`, `HostPaths` | `SuiteRuntime` builds the pipeline | [host/README.md](core/pipeline/README.md) |
| `chattranslator` | Translation facade | Builds the translator manager from provider services and refreshes it on module lifecycle events | `ChatTranslator`, `ChatTranslatorActivator`, `BackendConfig`, `TranslatorManager` | `ChatTranslatorActivator` | [chattranslator/README.md](packages/translation/chattranslator/README.md) |
| `coretranslator` | Legacy PAPI expansion (`%cot_*`); Bukkit-only, deprecated, maintained | Placeholder grammar over `TranslationService`/`MessageDispatch`; PAPI adapter isolated behind a Bukkit hook | `CoreTranslatorModule`, `CoreTranslatorActivator`, `CoreTranslatorPlaceholders`, `CoreTranslatorPapiExpansion` | `CoreTranslatorActivator` | [coretranslator/README.md](packages/translation/coretranslator/README.md) |
| `gtranslate` | Google Translate | Translate via Google API | `GTranslate`, `GTranslateProvider` | `GTranslateActivator` | [gtranslate/README.md](packages/translation/gtranslate/README.md) |
| `ltranslate` | LibreTranslate | Translate via LibreTranslate API | `LTranslate`, `LTranslateProvider` | `LTranslateActivator` | [ltranslate/README.md](packages/translation/ltranslate/README.md) |
| `transport` | Transport layer (dependency package) | HTTP transport, codecs | `HttpTransport`, `Transport`, `MessageCodec` | `modulePackage` (`DEPENDENCY`) | [transport/README.md](core/transport/README.md) |
| `logger` | Logging dependency package | Structured logging shared by modules | `Logger`, `LoggerUtils` | `LoggerModule` (`DEPENDENCY`) | [logger/README.md](core/logger/README.md) |
| `observability` | Metrics & health | Prometheus, health checks, endpoints | `Observability`, `MetricsCollector`, `HealthCheckRegistry`, `MetricsEndpoint` | `ObservabilityModule` | [observability/README.md](packages/observability/README.md) |
| `presets` | Preset catalog | YAML preset import/export, built-in definitions and canonical file persistence | `PresetManager`, `Preset`, `FilePresetTarget`, `PresetsActivator`, `PresetsModule` | `PresetsActivator` | [presets/README.md](packages/presets/README.md) |
| `manager-spi` | Manager SPI | Package metadata, manifest/version parsing, repository config | `PackageEntry`, `ManifestParser`, `Version`, `PlatformCompatibility` | — | [manager-spi/README.md](manager/spi/README.md) |
| `manager-core` | Package installer | Local ZIP installation, package database, durable journal, versioned layout | `PackageInstaller`, `LocalPackageDatabase`, `PackageJournal`, `PackageLayout` | — | [manager-core/README.md](manager/core/README.md) |
| `manager-apt` | Repository/APT layer | Repositories, dependency resolution, download cache, batch commit | `ManagerFacade`, `RepositoryManager`, `DependencyResolver`, `AptInstaller`, `PackageCache` | — | [manager-apt/README.md](manager/apt/README.md) |
| `extension-api` | Extension system | Extension lifecycle & context | `Extension`, `ExtensionContext`, `ExtensionModule` | — | [extension-api/README.md](packages/extension-api/README.md) |
| `host-bukkit` | Bukkit/Paper plugin | Thin platform adapter | `TextFormatterSuitePlugin`, `SpigotPlatformPorts`, `SpigotActorDirectory`, `SpigotChatDelivery` | `TextFormatterSuitePlugin.onEnable()` | [host-bukkit/README.md](host/bukkit/README.md) |
| `host-fabric` | Fabric mod | Thin platform adapter | `TextFormatterSuiteMod`, `FabricPlatformPorts`, `FabricActorDirectory`, `FabricChatDelivery` | `TextFormatterSuiteMod.onInitialize()` |
| `host-velocity` | Velocity proxy host | Thin platform adapter | `VelocityHostPlugin`, `VelocityPlatformPorts`, `VelocityActorDirectory`, `VelocityProxyTransportAdapter`, `VelocityChatDelivery` | `VelocityHostPlugin.onProxyInitialize()` | [host-velocity/README.md](host/velocity/README.md) |
| `sync-bukkit` | Bukkit/Paper event capture | Platform package | `SyncBukkitActivator`, `BukkitChatListener`, `SyncBukkitConfig` | `SyncBukkitActivator` | [sync-bukkit/README.md](sync/bukkit/README.md) |
| `sync-fabric` | Fabric event capture | Platform package | `SyncFabricActivator`, `FabricEventListener`, `FabricDeathTracker` | `SyncFabricActivator` | [sync-fabric/README.md](sync/fabric/README.md) |

---

## Threading Model

- **Event threads and offload:** Spigot chat arrives on the async chat thread; join/quit/death and
  Fabric events are offloaded by `sync-bukkit`/`sync-fabric` to the module `Scheduler` backed by
  `RuntimeScheduler`. In-world listeners still call the pipeline from their platform event callback.
- **`RuntimeScheduler`:** one daemon `suite-runtime-scheduler` thread shared by module-scoped
  `Scheduler` views. Deactivating a module cancels its tasks; closing the runtime stops the pool.
- **`PipelineEngine`:** `MessageDispatch.dispatch` is synchronous. With `engine.parallel=false`
  (default) or one recipient, all phases run on the caller thread. With `parallel=true` and more
  than one recipient, `delivery` fans out to `pipeline-engine-worker` (core 4, max 32, queue 1000,
  `CallerRunsPolicy`); `dispatch` still waits for every recipient (10 s per future). `close()` takes
  the write lock and waits for in-flight dispatches.
- **`TranslationExecutor`:** dedicated daemon pool (core 4, max 16, queue 1000, `AbortPolicy`) plus a
  single timeout scheduler; default timeout 30 s. `TranslationService` caches results and
  deduplicates in-flight calls.
- **`DeliveryExecutor`:** single daemon `msg-delivery-sleep-scheduler` for `sleepMillis` and
  `RATE_LIMIT` backoff. `ChatDelivery` implementations marshal to the server thread when needed
  (`Bukkit.isPrimaryThread` or `server.execute`). Queue capacity is bounded; overflow is explicit.
- **`DefaultSyncBus`:** global executor (core 2, max 8, bounded queue, `CallerRunsPolicy`), single
  daemon scheduler for retries/timeouts/dedup cleanup, and a cached invocation pool bounded by
  action timeouts. Per-sink queues have fixed capacity.
- **Adapters/editor:** debug, metrics, WebSocket/TCP/UDP and hot-reload threads are separate daemon
  helpers, not part of the pipeline path. The web editor runs in Node/browser and has no JVM thread
  model.

## 4. Where Should I Start?

### Understand Startup & Bootstrap
```
→ src/core/runtime/README.md
  → SuiteRuntime.java (suite-runtime)
  → TextFormatterSuitePlugin.java (host-bukkit)
  → TextFormatterSuiteMod.java (host-fabric)
  → VelocityHostPlugin.java (host-velocity)
  → PipelineEngine.java (host)
```

### Understand Message Formatting Pipeline
```
→ src/packages/textformatter/README.md#data-flow
  → DefaultTextFormatter.java
  → TemplateRenderer.java
  → ChannelRegistry.java
```

### Understand Message Routing (iflow-16 / iflow-32)
```
→ src/packages/iflow/hub/README.md (hub and selection)
  → src/packages/iflow/16/README.md#data-flow (legacy 16-bit engine)
    → VmPolicyEngine.java
    → VmInterpreter.java / SoftMMU.java
    → VmConfigLoader.java (policy.flow v2)
  → src/packages/iflow/32/README.md (32-bit v3 core, FLOWROM v4 BIOS/XIP, hub backend)
```

### Understand Wasm Policy Engine (iflow-wasm)
```
→ src/packages/iflow/wasm/README.md
  → WasmModuleLoader.java (Chicory parse/instantiate)
  → W1: ADR de imports/exports y capabilities
  → W3: WasmPolicyEngine + Router/route stage
  → W3.5: IflowEngineParityTest + SyncBridgeParityTest
```

### Understand Translation
```
→ src/packages/translation/gtranslate/README.md / src/packages/translation/ltranslate/README.md
  → GTranslateProvider.java / LTranslateProvider.java (implement TranslationService)
  → TranslationService SPI in core-api
```

### Understand Configuration
```
→ src/core/pipeline/README.md#configuration
  → ConfigLoader.java, HostConfig.java
  → HostPaths.java (canonical layout)
```

### Understand Sync / Cross-server Communication
```
→ src/core/transport/README.md
  → Transport.java, HttpTransport.java, MessageCodec.java
→ src/sync/http/README.md, sync-socket/README.md, sync-discord/README.md, etc.
  → SyncConnector implementations
```

### Add a New Formatter / Template Feature
```
→ src/packages/textformatter/README.md#extension-points
  → Implement TextFormatter interface
  → Register via TextFormatterModule
  → Use Template/TemplateRenderer for MiniMessage
```

### Add a New Sync Transport
```
→ src/core/transport/README.md
  → Implement Transport interface
  → Implement SyncConnector (core-api SPI)
  → Create module (e.g., SyncXxxModule) registering SyncConnector
  → Add to host-bukkit/host-fabric/host-velocity dependencies where applicable
```

### Add a New Platform Adapter
```
→ src/core/pipeline/bukkit/README.md or src/core/pipeline/fabric/README.md
  → Implement PlatformPorts and the adapter-owned services
    (ActorDirectory, ChatDelivery, PlaceholderResolver, ...)
  → Register them in SuiteRuntime before start()
  → Start SuiteRuntime and register only the root command adapter
  → Keep command trees and event capture out of the host
```

---

## 5. Important Entry Points

### Platform Entry Points
| Platform | Entry Point | Responsibility |
|----------|-------------|----------------|
| **Bukkit/Paper** | `TextFormatterSuitePlugin.onEnable()` | Create `PlatformPorts`, register adapter services, start `SuiteRuntime` |
| **Fabric** | `TextFormatterSuiteMod.onInitialize()` | Create `PlatformPorts`, register adapter services, start `SuiteRuntime` |

### Bootstrap & Initialization
| Component | Location | Responsibility |
|-----------|----------|----------------|
| `SuiteRuntime` | `suite-runtime` | Composition root: installs packages, builds the `PipelineEngine`, loads the configured `CommandRoot`, publishes commands and `MessageDispatch` |
| `DefaultConfigInstaller` | `suite-runtime` | First-boot defaults: host files in `config/suite/`, module files in `config/<module>/`, legacy migration |
| `PipelineEngine` | `host` | Runs the ordered pipeline, resolves recipients and delivers messages |
| `ModuleLoader` | `kernel` | Discovers and loads `Module` implementations via SPI |
| `ModuleGraph` | `kernel` | Resolves module dependency graph |

### Service Registration
| Service | Registration Point |
|---------|-------------------|
| `ActorDirectory` | Platform adapter registers it in `SuiteRuntime` before `start()` (`SpigotActorDirectory`, `FabricActorDirectory`) |
| `TranslationService` | `chattranslator` package registers the facade/service; `gtranslate`/`ltranslate` packages register `TranslatorProvider` |
| `ModuleActivatedEvent` / `ModuleDeactivatedEvent` | `ModuleHost` publishes them; modules subscribe through their scoped `EventBus` |
| `SyncConnector` | Each sync package registers its `SyncConnector` implementation |
| `Router` | The active iFlow engine package registers it |
| `RecipientResolver` / `DeliveryExecutor` | `SuiteRuntime` builds them from the active pipeline |
| `ConfigValidator` | Removed; each package validates its own configuration |

### Command Registration
| Platform | Registration |
|----------|--------------|
| Root | `config/suite/commands.yml` (`root`/`aliases`) → `CommandRootConfig` → `RuntimeCommandRegistry` |
| Neutral | `api.command` tree owned by `RuntimeCommandRegistry`; modules register root-relative paths through `ModuleContext.commands()` |
| Bukkit | `SuiteRuntime.registerCommands()` → `SpigotPlatformPorts` → `CommandMap` (root adapter only) |
| Fabric | `SuiteRuntime.registerCommands()` → `FabricPlatformPorts` → Brigadier (root adapter only) |
| Reload | `SuiteRuntime.reloadCommandRoot()` / `/suite reload` → re-register root or `RESTART_REQUIRED` |

### Event/Listener Registration
| Platform | Registration |
|----------|--------------|
| Bukkit | Event capture belongs to `sync-bukkit` (F4c); the host has no chat listeners |
| Fabric | Event capture belongs to `sync-fabric` (F4c); the host has no chat listeners |

---

## 6. Architectural Boundaries

| Boundary | Allowed Direction | Forbidden Direction | Notes |
|----------|-------------------|---------------------|-------|
| `core-api` → * | `core-api` is depended upon by all | Nothing depends on `core-api` internally | Pure contracts and shared value types; no feature dependencies |
| `kernel` → `core-api` | `kernel` uses `core-api` SPI | `core-api` must not depend on `kernel` | Module loading mechanism |
| `host` → core contracts | `host` consumes neutral contracts only | Core modules must not depend on `host` | Feature-free pipeline |
| Platform adapters → `suite-runtime` | `host-bukkit`/`host-fabric`/`host-velocity` depend on `core-api`/`core-render`/`suite-runtime` | Adapters must not import features, `host`, `kernel` or `manager` | Bootstrap-only adapters |
| Sync modules → `core-api` + `transport` | Sync modules implement `SyncConnector` SPI | `core-api` must not depend on sync modules | Transport abstraction |
| `manager-apt`/`manager-core` → `manager-spi` | Implementations depend on the SPI | SPI must not depend on implementations | Standard API/impl separation |

> ℹ️ **Current boundary**: `host` no longer depends on `kernel` or feature modules. `suite-runtime` owns package discovery and pipeline assembly.

---

## 7. Major Flows

### Startup Flow (Shared)
```
Platform Entry Point (Plugin.onEnable / Mod.onInitialize)
         ↓
PlatformPorts + adapter services registered
         ↓
SuiteRuntime.start()
         ↓
PackageRuntime installs/activates packages and hot-upgrades active ones
         ↓
ServiceRegistry: ChannelRegistry, TranslationService, Router, renderers, ChatDelivery
         ↓
SuiteRuntime builds the pipeline engine and publishes MessageDispatch
         ↓
runtime.registerCommands() → platform root command
         ↓
Ready
```

### Message Processing Flow
```
Minecraft Chat Event (PlayerChatEvent / Fabric equivalent)
         ↓
Platform Adapter (SpigotChatDelivery / FabricChatDelivery)
         ↓
MessageDispatch → PipelineEngine.dispatch()
         ↓
route stage [iflow] → VM executes `.flow` bytecode, applies rules/transforms/rate limits via HOST services
         ↓
format stage [textformatter] → TemplateRenderer + placeholders + <tr> translation via TranslationService (chattranslator)
         ↓
sync stage [sync-bus] → SyncConnector.send() [for each registered sink] → HTTP, Discord, TCP, etc.
         ↓
Platform-specific delivery → ChatDelivery.deliver()
```

### Configuration Flow
```
Config File (YAML)
         ↓
ConfigLoader.load() → HostConfig
         ↓
Packages load their own canonical config (config/<package>/...)
         ↓
SuiteRuntime builds the pipeline engine with the active stages
         ↓
ConfigSchemaGenerator (host) → generates web-editor schema
```

### Module Loading Flow
```
ModuleLoader.scanClasspath() → finds META-INF/services/me.majhrs16.suite.api.Module
         ↓
Instantiates each Module
         ↓
ModuleGraph.build() → resolves Requirement/Capability
         ↓
Topological sort → initialization order
         ↓
Module.initialize() called in order
```

---

## 8. Code Ownership Map (Conceptual)

| Area | Primary Module | Key Files |
|------|----------------|-----------|
| **Configuration** | `host` | `ConfigLoader`, `HostConfig`, `HostPaths`, `ConfigSchemaGenerator` |
| **Module System** | `kernel` | `ModuleLoader`, `ModuleGraph`, `ModuleDescriptor` |
| **Formatting** | `textformatter` | `DefaultTextFormatter`, `TemplateRenderer` |
| **Shared channel/routing contracts** | `core-api` | `api/channel/Channel`, `api/channel/ChannelRegistry`, `api/iflow/Router` |
| **Routing/Rules (VM)** | `iflow-16` / `iflow-32` | `VmPolicyEngine`, `VmInterpreter`, `SoftMMU`, `VmConfigLoader` (v2); `Iflow32Router`, `RomParser`, `Cpu`, `MachineMemory`, `HostAbi` (v3, FLOWROM v4) |
| **Translation** | `chattranslator` + `gtranslate`/`ltranslate` | `ChatTranslator`/`TranslationService`; `GTranslateProvider`/`LTranslateProvider` implement `TranslatorProvider` |
| **Sync/Transport** | `transport` + sync modules | `Transport`, `HttpTransport`, `SyncConnector` implementations |
| **Observability** | `observability` | `MetricsCollector`, `HealthCheckRegistry`, `MetricsEndpoint` |
| **Host pipeline / debug** | `host` + `suite-runtime` | `PipelineEngine`, `ConfigLoader`, `DebugEndpoint` (opt-in desde `SuiteRuntime`) |
| **Presets** | `presets` | `PresetManager`, `Preset` |
| **Platform: Bukkit** | `host-bukkit` | `TextFormatterSuitePlugin`, `SpigotPlatformPorts`, `SpigotActorDirectory`, `SpigotChatDelivery` |
| **Platform: Fabric** | `host-fabric` | `TextFormatterSuiteMod`, `FabricPlatformPorts`, `FabricActorDirectory`, `FabricChatDelivery` |
| **Platform: Velocity** | `host-velocity` | `VelocityHostPlugin`, `VelocityPlatformPorts`, `VelocityActorDirectory`, `VelocityProxyTransportAdapter`, `VelocityChatDelivery` |
| **Module Manager** | `manager-apt` | `ManagerFacade`, `RepositoryManager`, `DependencyResolver`, `AptInstaller` |
| **Extensions** | `extension-api` | `ExtensionModule`, `Extension`, `ExtensionContext` |

---

## 9. Discrepancies & Known Issues

> ℹ️ **Current boundary**: `host` is feature-free and does not depend on `kernel`; package discovery and lifecycle live in `suite-runtime`/`kernel`.

> ℹ️ **Velocity federation**: old `sync-velocity-core` sink/plugin and legacy `* -> chat.hub` config were removed (ADR-039). Neutral ports live in `core-api` (`VelocityProxyTransport`, `VelocityBackendTransport`, `VelocityWorldDirectory`), `MessageCodec` is lossless, and `sync-velocity-core` implements protocol/security/dedup/retry/ledger plus proxy/backend engines. `host-velocity` is the only module importing `com.velocitypowered`; it bootstraps `SuiteRuntime`, exposes neutral proxy ports/services and the real origin-authenticated transport while rejecting local delivery and failing permissions closed. `sync-velocity-proxy` and `sync-velocity-client` are packaged roles with strict separate configuration and neutral backend adapters in `sync-bukkit`/`sync-fabric`. Real E2E on Velocity/Paper/Fabric remains after `1.0.0`.

> ⚠️ **Duplicate MessageCodec**: Both `transport` and `sync-http`/`sync-socket`/`sync-discord` have `MessageCodec` classes. The `transport` one is the base abstraction; sync modules have their own (possibly for historical reasons).

> ℹ️ **Dependency coordinates**: `host-fabric` and `host-bukkit` both consume the suite modules as Gradle project dependencies. Maven coordinates only appear in external dependency examples, not in the host build.

---

## 10. Quick Reference: Key Files to Read First

| Goal | First File | Then |
|------|------------|------|
| Understand overall architecture | `src/README.md` (this file) | Module READMEs |
| Understand module loading | `kernel/src/main/java/me/majhrs16/suite/kernel/ModuleLoader.java` | `ModuleGraph.java` |
| Understand formatting | `textformatter/src/main/java/me/majhrs16/suite/textformatter/DefaultTextFormatter.java` | `TemplateRenderer.java`, `core-api/src/main/java/me/majhrs16/suite/api/channel/ChannelRegistry.java` |
| Understand routing (VM) | `iflow-16/src/main/java/me/majhrs16/suite/iflow/vm/engine/VmPolicyEngine.java` | `VmInterpreter.java`, `SoftMMU.java`; v3 core in `iflow-32/` |
| Understand bootstrap | `suite-runtime/src/main/java/me/majhrs16/suite/runtime/SuiteRuntime.java` | `PipelineEngine.java`, `RecipientResolver.java`, `DeliveryExecutor.java` |
| Understand Spigot integration | `host-bukkit/src/main/java/me/majhrs16/suite/spigothost/TextFormatterSuitePlugin.java` | `SpigotActorDirectory.java`, `SpigotChatDelivery.java` |
| Understand Fabric integration | `host-fabric/src/main/java/me/majhrs16/suite/fabrichost/TextFormatterSuiteMod.java` | `FabricActorDirectory.java`, `FabricChatDelivery.java` |
| Understand translation | `gtranslate/src/main/java/me/majhrs16/suite/gtranslate/GTranslateProvider.java` | `core-api/src/main/java/me/majhrs16/suite/api/spi/TranslationService.java` |
| Understand sync | `transport/src/main/java/me/majhrs16/suite/transport/Transport.java` | Any `sync-*/SyncConnector.java` |
| Understand config | `host/src/main/java/me/majhrs16/suite/host/config/ConfigLoader.java` | `HostConfig.java`, `HostPaths.java` |

---

## 11. Validation Checklist

- [x] All modules in `settings.gradle` covered
- [x] Dependencies match `build.gradle` files
- [x] Entry points verified in source code
- [x] No invented modules or responsibilities
- [x] Platform-specific vs shared code clearly separated
- [x] Links use relative paths to existing files
- [x] Discrepancies documented explicitly

---

*Generated from actual repository state. Last updated: 2026-10-31 (F4b/F4c/F4d closed: feature-free hosts, `PlatformHandle`, downloadable `sync-bukkit`/`sync-fabric` packages, shared neutral event helpers in `sync-common`, platform-filtered package activation, and the neutral `api.command` tree with no host command tree).*
