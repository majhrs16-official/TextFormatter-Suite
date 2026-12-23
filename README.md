# TextFormatter Suite

> **Actualmente en desarrollo intenso — No apto para producción**
>
> Este proyecto evoluciona activamente. Las APIs, funcionalidades, configuraciones y mecanismos internos pueden cambiar sin aviso previo. No hay garantías de estabilidad, compatibilidad hacia atrás ni soporte para entornos de producción. La documentación refleja el estado real del código y las pruebas a fecha de hoy, no el estado ideal al que aspira el proyecto.

---

## Qué es TextFormatter Suite

TextFormatter Suite es una **plataforma modular de formateo, traducción y routing de chat para servidores Minecraft**, construida sobre una arquitectura hexagonal (ports & adapters) real. Reemplaza al proyecto monolítico anterior **ChatTranslator** reorganizando sus capacidades en 44 módulos Gradle que se comunican a través de contratos SPI (ServiceLoader) definidos en `core-api`.

**Problema que resuelve:** Los plugins de chat tradicionales mezclan formateo, traducción, permisos, sincronización cross-server y lógica de negocio en una única base de código acoplada a la plataforma (Bukkit/Fabric). TextFormatter Suite separa estas responsabilidades en módulos reemplazables, testeables en aislamiento y desplegables selectivamente.

**Enfoque:** Núcleo Java (JDK 17/21; contratos neutrales sin SDK de plataforma, con codecs YAML/JSON aislados en `storage`) + adaptadores de plataforma delgados (`host-bukkit`, `host-fabric`) que implementan los puertos del núcleo. Los módulos de funcionalidad (`textformatter`, `iflow-16`, `iflow-32`, `iflow-wasm`, `iflow-firewall`, `gtranslate`, `ltranslate`, `sync-*`, `transport`, `observability`, `presets`, `manager-spi`, etc.) dependen de `core-api` y, cuando aplica, de contratos compartidos (`storage-core`, `transport`, `messages`).

**Lo que NO es:**
- Un plugin único "todo en uno" listo para descargar y usar
- Una biblioteca estable con API versionada semánticamente publicada en Maven Central
- Un reemplazo directo de ChatTranslator v4 sin migración de configuración
- Un proyecto con releases oficiales, binarios publicados o garantías de soporte

---

## Estado de las funcionalidades (verificación honesta)

| Funcionalidad | Estado | Evidencia |
|---------------|--------|-----------|
| **Arquitectura hexagonal (core-api + SPI)** | ✅ Implementada y probada | `storage-core`/`core-api` son contratos neutrales sin SDK de plataforma; `core-api` expone `api.config` de `storage-core`; los puntos de extensión usan ServiceLoader; tests de kernel/module loading pasan |
| **Motor de formateo MiniMessage (`textformatter`)** | ✅ Implementada y probada | `TemplateRenderer`, `MiniEscape` (2 chars: `<`, `\`), `ChannelRegistry`, `<tr>` tags; 70 tests |
| **Motor de reglas iFlow (VM)** | ✅ l16 soportada; l32 integrada (V4 cerrado, VM-2 ADR-047) | `iflow-16`: VM 16-bit flat 64KB + SoftMMU 4KB, bytecode `.flow` v2, `HOST` v2 y fuel (435 tests). `iflow-32`: VM v3 de 32 bits con ROM `FLOWROM` v4 (BIOS XIP separado de ROM de programas, ADR-047), ISA/MMU/`HOST` v3, quantum y watchdog, V3-2 multicore, V4 completo (loader + hub/Router, bus de eventos V4-2, V4-3a.1, V4-3b, V4-4 y aceptación V4), scheduler guest con timer IRQ 0 y round-robin (`GuestSchedulerTest`), backend `.flowasm` v3 `iflow-as -f iflow-32` (370 tests) |
| **Traducción Google (gtranslate)** | ✅ Implementada y probada | Web scraping con UA rotation, rate limit, concatena todos segmentos; 32 tests |
| **Traducción LibreTranslate (ltranslate)** | ✅ Implementada y probada | Self-hosted/público, long-poll, tokens `char[]`; 38 tests |
| **Sync Discord** | ✅ Implementada y probada | Gateway v10 neutral + adaptadores JDK/JDA, intents, embeds; tokens `char[]`; 17 + 6 + 4 tests |
| **Sync Telegram** | ✅ Implementada y probada | Bot long-poll con watermark offset; tokens `char[]`; 14 tests |
| **Sync HTTP (webhook + REST)** | ✅ Implementada y probada | `HttpServer` JDK, inbound/outbound; 24 tests |
| **Sync TCP/UDP** | ✅ Implementada y probada | Raw sockets, JSON línea/datagrama, `MessageCodec`; 14 tests |
| **Sync WebSocket** | ✅ Implementada y probada | SO_REUSEADDR, auth token, subscripciones, log streaming; 7 tests |
| **Velocity federation (ADR-039)** | ✅ Implementada y con tests automatizados | `host-velocity` (bootstrap/transporte real), `sync-velocity-proxy` y `sync-velocity-client` (frame `TSV1`, HMAC/replay, catálogo/rutas exactas, dedup multi-mundo, ledger atómico, RESULT/ACK/NACK y sink backend) con tests de motor/configuración; sin E2E real, posterior a `1.0.0` |
| **Sync Bus (pipeline unificado)** | ✅ Implementada y probada | `DefaultSyncBus`: deduplicación global, aislamiento por sink, retry/backoff, métricas; 18 tests de ciclo y entrega |
| **Spigot/Paper adapter (`host-bukkit`)** | ✅ Implementada y probada | Plugin `TextFormatterSuite`: bootstrap neutral, comandos con raíz configurable, fat-jar shadow; **compila con Paper API 1.21.4** |
| **Fabric adapter (`host-fabric`)** | ⚠️ Compila (no probado en servidor real) | **COMPILA**: Fabric 1.21 + Fabric API 0.100.5, Brigadier, `ServerMessageEvents`, `ServerPlayConnectionEvents`, `ServerTickEvents`, death detection tick-based, claim mode configurable; **no probado en servidor real** |
| **Module Manager (runtime)** | ✅ Núcleo y hot upgrade probados | Repositorios HTTP/file, resolver SemVer y dependencias, SHA-256 obligatorio, JARs versionados, classloader aislado, activación/desactivación real, hot upgrade con journal y detección de hilos/recursos/registros filtrados; un fallo de activación deja `ACTIVATION_FAILED` sin rollback de archivos; paquetes `DEPENDENCY` de terceros; `packages.list` es la metadata autoritativa; **no hay GitHub Releases públicos** (ver `PLAN.md`) |
| **Observabilidad** | ✅ Implementada y probada | `/metrics` (Prometheus), Health checks (JVM, threads, sinks); 30 tests. `/debug/*` (auth por token, 127.0.0.1) vive en `host` y solo se arranca opt-in desde `SuiteRuntime` |
| **Presets** | ✅ Catálogo y aplicación probados | Standard/RPG/Staff/Minimal, import/export YAML, aplicación real a `config/suite/` y `config/<module>/`, recarga de módulos activos mediante `/suite presets apply`; sin motor de ejecución |
| **In-world (signs, chests, books)** | ✅ Compila y con test de contrato | WORLD/RADIUS, botones click/hover, caché + glosario; **compila con Paper API 1.21.4**, 14 tests, no probado en servidor |
| **Extensiones (SDK)** | ✅ Implementada y probada | `ExtensionModule`, `Extension`, `ExtensionContext`, `ModuleActivator`, Capability system, ejemplo cargado por `ModuleHost`; tests de contrato e integración |
| **Web Editor** | ⚠️ Funcional con deuda visual/funcional | Tests unitarios (StateStore, model, validate, version labels) + harnesses integración (canvas, preview, import/export ZIP, i18n EN/ES, undo/redo, docking); `npm run check` verde, pero la UI **no se considera estable** |
| **Config schema v2.2 (single-source)** | ✅ Sincronizado | `ConfigPath` enum → `paths.json`/`js/paths.js`/`js/model.js` via `ConfigSchemaGenerator`; `verifySchema` en CI (56 paths) |
| **Dependency Verification** | ✅ Activa con excepciones documentadas | 45 lockfiles (root + 44 subproyectos), `verification-metadata.xml` con 627 componentes, `checkLocks` bloqueante; 29 módulos desactivan la verificación en sus classpaths de test porque AssertJ 3.25.3 no está en el metadato, y los classpaths de `host-fabric` quedan fuera porque Loom remapea artefactos localmente |
| **Security Sprint 3** | ✅ Controles implementados | Tokens en `Secret`/`char[]` con cierre explícito, MiniEscape 2 chars (`<`, `\`), PAPI dynamic check, SSRF (`getAllByName` + rechazo de `userinfo`), HTTPS obligatorio y origen validado en repositorios de paquetes, `SafeConstructor` en 6 cargas YAML, path traversal APT y límites de recursos; SpEL aislado en `iflow-firewall` con sandbox (ADR-001); sin hallazgos P0/P1 abiertos en la auditoría vigente |
| **Tests E2E pipeline completo** | ❌ Pendiente | Chat → iFlow → format → delivery en servidor real; 12 tests E2E unitarios existen pero requieren servidor real para validación completa |
| **GitHub Releases / publicación** | ❌ Denegado por decisión | No se publicarán releases ni tags mientras el proyecto siga en desarrollo; distribución vía source/build local. Ver [`docs/workdir/PLAN.md`](docs/workdir/PLAN.md) |
| **gradle.lockfile portable** | ⚠️ Parcial | Lockfiles existen pero reproducibilidad cross-platform no verificada exhaustivamente |

**Criterio usado:** "Implementada y probada" = código integrado + tests automatizados pasando (unit + integración donde aplica). "Compila" = build exitoso, sin tests de integración en entorno real. "Pendiente" = identificado en plan/docs pero sin implementación verificable.

---

## Métricas del proyecto (evolución real)

El repositorio **se mide a sí mismo**. [`tools/project-metrics/`](tools/project-metrics/README.md)
genera ~30 métricas a lo largo del tiempo —cortes diarios, no por commit— cruzando
el histórico de git con la narrativa de las sesiones de chat, más una **rúbrica de
madurez de 12 familias** (0–100). El renderizado es PNG estático (Pillow) y todo se
reproduce en local desde el código:

```bash
cd tools/project-metrics && ./run_all.sh   # regenera las 9 imágenes de docs/metrics/
```

Las gráficas de abajo corresponden al último corte medido (**2026-12-19**: 72 cortes
con commit sobre 128 días naturales). Métricas, filtros, rúbrica y juez, en
[`tools/project-metrics/README.md`](tools/project-metrics/README.md).

### Rúbrica de madurez (12 familias)

![Las 12 familias de madurez en el tiempo](docs/metrics/rubrica_familias.png)

*Un panel por familia, en corte diario y con escala fija 0–100. Los días sin commit
arrastran el último valor conocido (la madurez es un estado, no actividad). Las
familias de **documentación** e **implementación real** llevan veredicto cualitativo,
producido por el agente de OpenCode mediante el skill
[`juzgar-rubrica`](.opencode/skills/juzgar-rubrica/SKILL.md); el resto son proxies
deterministas.*

![Matriz módulo × familia](docs/metrics/rubrica_matriz.png)

*Matriz módulo × familia en el último corte. La fila `TOTAL (proyecto)` es la única
que lleva el veredicto cualitativo.*

### Actividad: repositorio y conversación

![15 métricas del repositorio](docs/metrics/panel_git.png)

*15 métricas del repositorio: commits, líneas, LOC, tests, API pública, deuda.*

![15 métricas de la narrativa](docs/metrics/panel_chat.png)

*15 métricas de la narrativa: mensajes, razonamiento, llamadas a herramientas, tokens.*

![Correlación git ↔ chat](docs/metrics/panel_actividad.png)

*Cruce de las dos capas: qué parte del código viene de trabajo conversado.*

> Los paneles marcan 8 **hitos** (inicio, chats base, auditorías, split modular…) y
> sombrean dos **eras**: el monolito `src/suite` y el endurecimiento de iFlow.

### Código por módulo

![LOC de fuente por módulo](docs/metrics/modules_src_loc.png)

*LOC de fuente por módulo (top 15) a lo largo del tiempo. El acantilado de `suite`
hasta el 15-sep es la reorganización de monolito a módulos.*

![LOC de test por módulo](docs/metrics/modules_test_loc.png)

*LOC de test por módulo (top 12): qué módulos tienen pruebas propias.*

![LOC por módulo y semana](docs/metrics/heatmap_modulos.png)

*LOC por módulo y semana.*

![Primer corte frente al último](docs/metrics/crecimiento.png)

*Primer corte (2026-08-14) frente al último (2026-12-19), con factor de crecimiento por
eje. En la fila `deuda (todo+stubs)` menos es mejor.*

---

## Enfoque, alcance y objetivos

| Objetivo | Descripción |
|----------|-------------|
| **Separación real de responsabilidades** | Cada capacidad (formateo, routing, traducción, sync, observabilidad) es un módulo independiente con contrato SPI propio |
| **Independencia de plataforma** | `core-api` y módulos funcionales son JDK-puro; solo `host-bukkit`/`host-fabric` dependen de APIs de Minecraft |
| **Extensibilidad sin fork** | Nuevos proveedores de traducción, sinks de sync, formateadores, reglas = implementar SPI + registrar en META-INF/services |
| **Testabilidad** | Núcleo testeable sin servidor Minecraft; tests de integración con mocks; 1441 tests JVM en 42 módulos y suite JS unitaria (verificación local 2026-11-05) |
| **Seguridad por defecto** | Tokens en `char[]`, MiniEscape completo, sin motor de expresiones inline, SSRF protection, SafeConstructor YAML |
| **Reproducibilidad** | Gradle lockfiles + verification metadata para supply chain integrity |

**Fuera de alcance (explícitamente):**
- Base de datos / persistencia propia (usa YAML files + Module Manager para módulos)
- UI de administración en juego más allá de `/suite` commands
- Soporte para versiones antiguas de Minecraft (< 1.20.6 Spigot, < 1.21 Fabric)
- Garantías de compatibilidad binaria entre versiones SNAPSHOT
- Panel de control web / dashboard (solo web-editor de configuración estático)

---

## Catálogo de módulos (44 módulos Gradle)

### Núcleo y contratos
| Módulo | Propósito | Estado |
|--------|-----------|--------|
| `core-api` | Contratos SPI + modelo de dominio (`Module`, `Message`, `TranslationService`, `SyncConnector`, `ActorDirectory`, `TranslatorProvider`, semver, capabilities); reexpone `api.config` de `storage-core` | ✅ Probado |
| `storage-core` | Contrato neutral de configuración: `ConfigDocument`, puertos `StorageCodec`/`StorageService`/`ConfigStorage`, `StorageFormat` y `api.config` (secciones, valores, esquema, validación y versión) | ✅ Probado |
| `storage` | Implementación de persistencia: codecs YAML/JSON estrictos, bootstrap `config/storage/config.yml`, rutas canónicas, escritura atómica, export/import y layout sin doble backend | ✅ Probado (YAML y JSON por consumidor: runtime, `textformatter`, `chattranslator`, `sync-*`, `observability`, `iflow-firewall`, `iflow`, `presets`, `extension-api` e `iflow-32`; E2E real pendiente) |
| `core-render` | Puertos neutrales de renderizado y entrega con Adventure (`MessageComponentRenderer`, `ChatDelivery`); mantiene `core-api` sin dependencias externas | ✅ Compila (sin tests propios) |
| `kernel` | Module loading, dependency graph (Tarjan), SPI resolution, `Environment` | ✅ Probado (17 tests) |
| `logger` | Logger centralizado (niveles, flags DEBUG, integración con `SuiteLogger`) | ✅ Probado (20 tests) |
| `host` | Composition root: `PipelineEngine`, `RecipientResolver`, `DeliveryExecutor`, `ConfigLoader` (enum `ConfigPath`), `ConfigValidator` | ✅ Probado |
| `suite-runtime` | Runtime neutral: resuelve el grafo, carga/activa/desactiva módulos, compone el pipeline, registra comandos y configuración | ✅ Probado (103 tests) |
| `messages` | i18n centralizado EN/ES, `MessagesCatalog` singleton | ✅ Probado (5 tests) |

### Formateo y routing
| Módulo | Propósito | Estado |
|--------|-----------|--------|
| `textformatter` | MiniMessage engine, `TemplateRenderer`, `ChannelRegistry`, `<tr>` translation, `MiniEscape` | ✅ Probado (70 tests) |
| `iflow` | Hub de selección: publica `IflowHub`/`Router` y elige un backend entre `iflow-firewall`, `iflow-16`, `iflow-32` e `iflow-wasm` con fallback priorizado; nunca cruza entre las dos líneas VM. `iflow-32` publica backend desde V4 | ✅ Probado (35 tests) |
| `iflow-16` | VM legacy de 16 bits y 64 KB, SoftMMU 4 KB, bytecode `.flow` v2, `HOST` v2 y fuel; línea independiente seleccionable por el hub | ✅ Probado (435 tests) |
| `iflow-32` | VM v3 de 32 bits: ROM `FLOWROM` v4 con ROM de programas (`0x0000_0000–0x00EF_FFFF`, solo datos supervisores) y BIOS XIP (`0x00F0_0000–0x00FF_FFFF`, R/X supervisor inmutable), ISA v3, MMU paginada, bus MMIO, dispositivos, ABI `HOST` v3, quantum de preempción, watchdog configurable, `CORE_COUNT`/`COREID`/`SYSINFO`, atómicas, PIC por core, IPI y `TARGET`; `MachineMemory`/`CoreMemory`/`MachineRuntime`, journal concurrente por `MIDENT`, backend `.flowasm` v3, kernel guest con loader dinámico, bus de eventos en userspace y router V4. V4 completo: V4-3a.1 (`PIDENT` u32, bus + N políticas sin tope de 64/63, tablas y frames dinámicos), V4-3b (paralelismo entre eventos), V4-4 y aceptación V4; VM-2 (ADR-047) con parser v4, rechazo explícito de v3 y tests de XIP/MMU; scheduler guest con timer IRQ 0 y round-robin | ✅ Integrado (370 tests) |
| `iflow-firewall` | Motor de reglas SpEL legacy restaurado (`DefaultRouter`, `RuleExpressionEvaluator`, `Rule`, `TransformOp`) + validador del grafo del editor; backend seleccionable por el hub, puede coexistir instalado con `iflow-16`, `iflow-32` e `iflow-wasm` | ✅ Probado (46 tests) |
| `iflow-wasm` | Motor WebAssembly (`.wasm`) con Chicory; W0–W3 cerrados (loader, ABI `iflow.*`, `PolicySession`, `WasmPolicyEngine`, `WasmPolicyRouter`, SHA-256 y hot-reload) y W3.5 con matriz ejecutable de paridad v3 | ✅ W0–W3.5 (61 tests) |
| `presets` | Presets predefinidos (standard, rpg, staff, minimal), import/export YAML, aplicación a la configuración canónica y recarga de módulos activos; sin motor de ejecución | ✅ Catálogo y aplicación probados (23 tests) |

### Traducción
| Módulo | Propósito | Estado |
|--------|-----------|--------|
| `chattranslator` | Fachada de traducción: `ChatTranslator`, `TranslatorManager` y prioridad contexto > config > auto; `textformatter` la consume para resolver `<tr>`; no publica etapa de pipeline | ✅ Probado (30 tests) |
| `coretranslator` | Expansión PlaceholderAPI legacy `%cot_*` (`translate`, `lang`, `set/get`, `new/send/broadcast/clone`, `sendDiscord`); Bukkit-only, *deprecated*, sin shim ni `suite-common-legacy` | ✅ Probado (13 tests) |
| `gtranslate` | Google Translate provider (web scraping, UA rotation, rate limit, concatena segmentos) | ✅ Probado (32 tests) |
| `ltranslate` | LibreTranslate provider (self-hosted/público, long-poll, tokens `char[]`) | ✅ Probado (38 tests) |

### Transporte y sincronización
| Módulo | Propósito | Estado |
|--------|-----------|--------|
| `transport` | `Transport` abstraction, `HttpTransport` (`HttpURLConnection`), `MessageCodec`, SSRF protection (`getAllByName`, RFC 1918/3927/6598) | ✅ Probado |
| `sync-common` | Utilidades neutrales de sync: lectura vía `ConfigStorage`, coerción escalar y construcción/despacho de `Message` | ✅ Probado |
| `sync-bus` | **Nuevo**: Pipeline unificado — deduplicación global, aislamiento por sink, retry/backoff, métricas, health | ✅ Probado (18 tests) |
| `sync-discord` | Discord Gateway v10 neutral (loader, contrato de conexión, intents, embeds), tokens `char[]` | ✅ Probado (17 tests) |
| `sync-discord-jdk` | Adaptador Discord sin JDA: Gateway v10 con el cliente WebSocket del JDK y `Transport` | ✅ Probado (6 tests) |
| `sync-discord-jda` | Adaptador Discord con JDA; único paquete Discord que importa JDA | ✅ Probado (4 tests) |
| `sync-telegram` | Telegram Bot long-poll, watermark offset, tokens `char[]` | ✅ Probado (14 tests) |
| `sync-http` | Webhook + REST (`HttpServer` JDK), inbound/outbound | ✅ Probado (24 tests) |
| `sync-socket` | TCP/UDP raw sinks, JSON línea/datagrama | ✅ Probado (14 tests) |
| `sync-websocket` | WebSocket sync (SO_REUSEADDR, auth token, subs, log streaming) | ✅ Probado (7 tests) |
| `sync-velocity-core` | Núcleo neutral Velocity: frame `TSV1`, HMAC/replay, envelopes, sesiones/catálogo, dedup multi-mundo, reintentos, ledger atómico y motores proxy/backend | ✅ Probado (36 tests) |
| `host-velocity` | Bootstrap Velocity (`SuiteRuntime`, `PlatformPorts`, transporte real y servicios fail-closed) | ✅ Compilación y tests automatizados (11 tests; sin E2E) |
| `sync-velocity-proxy` | Rol proxy de federación sobre `host-velocity`: configuración estricta, rutas, preflight, fan-out, reserva y `RESULT` | ✅ Compila y motores cubiertos por tests (sin E2E real) |
| `sync-velocity-client` | Rol backend: publica sink `velocity`, registro/catálogo, dedup multi-mundo, entrega local y ACK/NACK | ✅ Compila y motores cubiertos por tests (sin E2E real) |

### Operación y extensibilidad
| Módulo | Propósito | Estado |
|--------|-----------|--------|
| `manager-spi` | Metadata de paquetes, manifiestos, versiones, configuración de repositorios y compatibilidad de plataforma | ✅ Probado |
| `manager-core` | Instalador de paquetes ZIP, base de datos local y transaction log | ✅ Probado (43 tests) |
| `manager-apt` | Repositorios, resolución de dependencias y fachada APT/dpkg | ⚠️ Núcleo probado (21 tests) |
| `extension-api` | Extension SPI: `Extension`, `ExtensionContext`, `ExtensionModule`, Capability system | ✅ Probado |
| `example-extension` | Demo de extensión como `ModuleActivator` cargada por `ModuleHost` | ✅ Probado |
| `observability` | `/metrics` (Prometheus), Health checks (JVM, threads, sinks); 30 tests | ✅ Probado (30 tests) |
| `performance` | `PerformanceProfiler`, `HotspotDetector`, `CacheOptimizer`, `MemoryOptimizer` | ✅ Probado (7 tests) |
| `loadtest` | JMH benchmarks + Gatling | ✅ Compila (35 tests) |
| `tester` | 25 tests runtime automatizados (`/suite test full|stress|concurrency`), `PerformanceProfiler` | ✅ Probado |

### Adaptadores de plataforma
| Módulo | Propósito | Estado |
|--------|-----------|--------|
| `host-bukkit` | Plugin Bukkit/Paper (`TextFormatterSuitePlugin`): `SpigotActorDirectory`, `SpigotChatDelivery`, bootstrap neutral, raíz de comandos configurable, fat-jar shadow | ✅ Compilación y tests automatizados (21 tests) |
| `host-fabric` | Mod Fabric (`TextFormatterSuiteMod`): `FabricActorDirectory`, `FabricChatDelivery`, Brigadier, Fabric events, death detection tick-based | ⚠️ Compila (10 tests Java; verificación Loom local; no probado en servidor real) |
| `host-velocity` | Plugin Velocity (`VelocityHostPlugin`): bootstrap `SuiteRuntime`, `PlatformPorts`, `VelocityProxyTransport` real, entrega local y permisos fail-closed, fat-jar shadow sin features | ✅ Compilación y tests automatizados (11 tests; sin E2E) |
| `sync-bukkit` | Captura descargable de chat/join/quit/death en Spigot/Paper + in-world (signs, contenedores, libros, WORLD/RADIUS, click/hover, caché y glosario); listeners y despacho, sin vivir dentro de `host-bukkit` | ✅ Probado (tests automatizados) |
| `sync-fabric` | Captura descargable de chat/join/quit/death en Fabric + in-world (signs, contenedores, libros, WORLD/RADIUS, click/hover, caché y glosario); callbacks y tracker de muerte, sin vivir dentro de `host-fabric` | ✅ Probado (tests automatizados) |

> **Documentación por módulo:** Cada módulo en `src/*/README.md` detalla responsabilidades, dependencias, data flow y entry points. Ver [`src/README.md`](src/README.md) para mapa completo y discrepancias conocidas.

---

## Instalación y primeros pasos

### ⚠️ No hay releases oficiales ni binarios publicados
El proyecto **no publica JARs en Maven Central, GitHub Releases ni ningún repositorio de artefactos**. La única forma verificada de obtener el plugin/mod es **compilar desde fuente**. Esta no es una limitación temporal: la publicación de releases está **descartada por decisión del proyecto** mientras siga en desarrollo; ver [`docs/workdir/PLAN.md`](docs/workdir/PLAN.md).

### Requisitos previos
- **JDK 17 y 21** (toolchain Gradle; bytecode target 17)
- **Gradle 8.13** (wrapper incluido)
- **Git**
- Servidor Minecraft para probar:
  - **Spigot/Paper**: 1.20.6+ (probado en Paper 1.20.6 real)
  - **Fabric**: 1.21 + Fabric Loader 0.16+ + Fabric API 0.100.5 (compila, no probado en servidor real)

### Compilar desde fuente (verificado)

```bash
# Clonar
git clone https://github.com/majhrs16-official/TextFormatter-Suite.git
cd TextFormatter-Suite

# Configurar JDKs (ajustar rutas a tu entorno)
export JAVA_HOME=/opt/javac/x64/21
# En gradle.properties declarar org.gradle.java.installations.paths para JDK 17 y 21

# Compilar suite completa (tests + build)
./gradlew buildAll checkLocks --no-daemon

# Generar Javadoc
./gradlew javadocAll --no-daemon

# Plugin Spigot (fat-jar en src/core/pipeline/bukkit/build/libs/)
./gradlew :src:host-bukkit:build --no-daemon

# Mod Fabric (en src/core/pipeline/fabric/build/libs/)
./gradlew :src:host-fabric:build --no-daemon

# Web Editor (validación + tests)
cd src/tools/web-editor
npm ci
npm run check          # format:check + lint + tests unitarios + integración
```

> **Estado del editor web:** la suite de tests JS pasa, pero la UI tiene deuda funcional y visual conocida; no se considera estable ni se usa como fuente de verdad de la configuración. El YAML y los tests son la referencia.

### Instalar en servidor (tras compilar)

**Spigot/Paper:**
```bash
cp src/core/pipeline/bukkit/build/libs/textformatter-suite-spigot-*.jar /ruta/servidor/plugins/
# Iniciar servidor → se genera config en plugins/TextFormatterSuite/
# Editar plugins/TextFormatterSuite/config.yml
# /suite reload
```

**Fabric:**
```bash
cp src/core/pipeline/fabric/build/libs/textformatter-suite-fabric-*.jar /ruta/servidor/mods/
# Requiere Fabric Loader + Fabric API 0.100.5 en mods/
# Iniciar servidor → se genera config en config/textformattersuite/
# Editar config/textformattersuite/config.yml
# /suite reload
```

### Verificar carga correcta
- `/suite help` lista los comandos built-in
- `/suite list` lista paquetes y `/suite state` el estado runtime
- `/suite presets list` y `/suite presets apply <id>` listan y aplican presets
- `/suite reload` recarga `config/suite/commands.yml` y re-registra la raíz
- Logs muestran el pipeline y los módulos activados

### Limitaciones conocidas antes de probar
- **Fabric**: No probado en servidor real; death detection usa tick-based polling
- **Module Manager**: No hay releases públicos; `discoverAvailableModules()` requiere repo local/HTTP configurado
- **Config**: Schema v2.2 tiene copias manuales (`paths.json`, `schema-v2.2.md`) no centralizadas
- **Sin migración automática** desde ChatTranslator v4 o configs legacy

---

## Desarrollo: IDE y terminal

### IntelliJ IDEA (verificado)
1. **File → Open** → seleccionar carpeta raíz del repo (`TextFormatter-Suite/`)
2. **Import as Gradle Project** → usar wrapper (`./gradlew`)
3. **JDK**: seleccionar JDK 21 para el proyecto (toolchain resuelve 17 para bytecode)
4. **Gradle Sync** → espera resolución de dependencias (primera vez descarga ~200MB)
5. **Módulos**: 43 subproyectos bajo `:src` aparecen en panel Gradle
6. **Tasks útiles**:
   - `:src:core-api:test` — tests núcleo
   - `:src:host-bukkit:build` — fat-jar plugin
   - `:src:host-fabric:build` — mod fabric
   - `checkLocks` — audita lockfiles
   - `javadoc` — genera docs

### Visual Studio Code (verificado)
1. Extensiones recomendadas: **Extension Pack for Java** (Microsoft), **Gradle for Java** (Microsoft)
2. **File → Open Folder** → raíz del repo
3. **Java: Configure Java Runtime** → JDK 21
4. **Gradle: Reload All Projects** (Ctrl+Shift+P → "Gradle: Reload")
5. Terminal integrado: `./gradlew tasks` lista tareas disponibles

### Terminal sin IDE (verificado)
```bash
# Compilar todo
export JAVA_HOME=/opt/javac/x64/21
./gradlew build --no-daemon

# Tests solo módulo específico
./gradlew :src:iflow-16:test --no-daemon
./gradlew :src:iflow-32:test --no-daemon
./gradlew :src:iflow-wasm:test --no-daemon

# Tests suite completa
./gradlew test --no-daemon

# Lockfiles + verification
./gradlew checkLocks --no-daemon

# Javadoc
./gradlew javadocAll --no-daemon

# Web editor
cd src/tools/web-editor && npm run check
```

> **Nota:** Con caché Gradle poblada, todo compila `--offline`. La primera build descarga dependencias (~2-5 min).

---

## Compilación y verificación

| Objetivo | Comando | Notas |
|----------|---------|-------|
| Build completo + tests | `./gradlew buildAll --no-daemon` | Incluye tests de todos los subproyectos |
| Solo tests de un módulo | `./gradlew :src:<modulo>:test --no-daemon` | 1441 tests JVM en 42 módulos y suite JS unitaria (verificación local 2026-11-05) |
| Solo build (sin tests) | `./gradlew build -x test --no-daemon` | Solo el proyecto raíz |
| Plugin Spigot (fat-jar) | `./gradlew :src:host-bukkit:build --no-daemon` | En `src/core/pipeline/bukkit/build/libs/` |
| Paquete de un módulo | `./gradlew :src:<modulo>:modulePackage --no-daemon` | ZIP reproducible + `.sha256` en `src/<modulo>/build/distributions/` |
| Paquetes de terceros | `./gradlew thirdPartyPackages --no-daemon` | Paquetes `DEPENDENCY` en `build/third-party/` |
| Repositorio de paquetes | `./gradlew moduleRepository -PrepositoryBaseUrl=https://... --no-daemon` | ZIPs, sidecars, `packages.list` y `SHA256SUMS` en `build/repository/`; la URL base es obligatoria |
| Paquetes iFlow (4 motores) | `./gradlew publishIflowEngines --no-daemon` | Publica `suite-iflow-16`, `suite-iflow-32`, `suite-iflow-firewall` y `suite-iflow-wasm` por separado en `build/repo/` |
| Mod Fabric | `./gradlew :src:host-fabric:build --no-daemon` | En `src/core/pipeline/fabric/build/libs/` |
| Javadoc | `./gradlew javadocAll --no-daemon` | En `**/build/docs/javadoc/` |
| Lockfiles auditoría | `./gradlew checkLocks --no-daemon` | 45 lockfiles, 0 missing; falla si falta alguno |
| Verificación dependencias | `gradle/verification-metadata.xml` + `--dependency-verification=strict` en CI | Activa; 627 componentes; excepciones documentadas: classpaths de test (AssertJ 3.25.3) y classpaths de `host-fabric` (artefactos remapeados por Loom) |
| Web editor check | `cd src/tools/web-editor && npm run check` | Format + lint + tests unitarios + integración |
| Web editor tests integración | `cd src/tools/web-editor && npm run test:integration` | Harnesses func/interact/click/chain/undo/diffing/bind/roms/suite |
| **Build reproducible (release)** | `BUILD_TIMESTAMP=1728000000000 ./gradlew build -Pversion=1.0.0` | JAR con `Build-Timestamp` fijo |
| **Verificar Build-Timestamp** | `unzip -p artifact.jar META-INF/MANIFEST.MF \| grep Build-Timestamp` | Debe coincidir con timestamp fijado |

---

## Cómo contribuir

La política de contribución está en [`CONTRIBUTING.md`](CONTRIBUTING.md); el trato esperado, en [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md). Para vulnerabilidades, usa [`SECURITY.md`](SECURITY.md) y **no abras un issue público**.

Resumen del flujo:

1. **Investigar**: Lee [`src/README.md`](src/README.md) para entender arquitectura, [`docs/workdir/PLAN.md`](docs/workdir/PLAN.md) para roadmap, [`docs/workdir/ADR.md`](docs/workdir/ADR.md) para decisiones previas
2. **Localizar módulo**: Usa el catálogo arriba o `src/README.md` §3 para encontrar el módulo responsable
3. **Tests primero**: Añade test unitario/integración que falle antes de fix; ejecuta `./gradlew :src:<modulo>:test`
4. **Verifica**: `./gradlew buildAll --no-daemon` + `./gradlew checkLocks --no-daemon` + `cd src/tools/web-editor && npm run check`
5. **Commits atómicos**: Un cambio lógico por commit; mensaje convencional (`fix:`, `feat:`, `docs:`, `refactor:`)
6. **No rompas contratos**: `core-api` es inmutable para consumidores; cambios requieren ADR
7. **Documenta**: Actualiza `src/<modulo>/README.md` y `docs/workdir/PLAN.md` si cambia estado/funcionalidad
8. **PR**: Abre Pull Request contra `main`; el CI está configurado para build + tests + lockfiles + schema + javadoc + web-editor. No crees tags ni ejecutes el release: la publicación está descartada.

El historial de cambios vive en Git (`git log`). No se mantiene un `CHANGELOG.md` en el árbol: las notas de versión se publican con el tag de release.

---

## Convenciones de desarrollo (observadas en el repo)

| Área | Convención |
|------|------------|
| **Organización módulos** | `src/<modulo>/` con `build.gradle` propio; composite build vía `settings.gradle` |
| **Separación responsabilidades** | `core-api` = contratos (JDK-puro); módulos funcionales dependen solo de `core-api`; adapters dependen de suite + 1 SDK plataforma |
| **Naming** | Paquetes `me.majhrs16.suite.<modulo>`; interfaces SPI en `...api.spi.*`; implementaciones en módulo correspondiente |
| **SPI / ServiceLoader** | Todos los puntos de extensión usan `META-INF/services/<interface>`; `core-api` define interfaces, módulos implementan |
| **Gestión dependencias** | `implementation project(':src:...')` para módulos internos; `compileOnly` para APIs plataforma (Paper, Fabric); `testImplementation` para tests |
| **Compatibilidad plataformas** | Código compartido en `core-api`/`host`/módulos funcionales; adaptadores en `host-bukkit`/`host-fabric` implementan `ActorDirectory`, `ChatDelivery`, `PlaceholderResolver` |
| **Tests** | JUnit 5; tests unitarios en `src/test/java`; tests integración donde aplica; `ModuleLoaderTest` requiere aislamiento classpath |
| **Documentación APIs** | Javadoc en código; module READMEs en `src/<modulo>/README.md`; ADR en `docs/workdir/ADR.md` para decisiones arquitectónicas |
| **Errores** | Excepciones checked para errores recuperables; `IllegalStateException`/`SecurityException` para violaciones de contrato; logging SLF4J vía `SuiteLogger` SPI |
| **Configuración** | Host `config/suite/` y bootstrap/manager en YAML estricto; módulos leen y escriben por `ConfigStorage` con backend YAML/JSON activo (`config/storage/config.yml`), defaults instalados por storage en primer arranque y `config-version: 1.0` obligatorio |
| **Nuevas funcionalidades** | 1) Definir SPI en `core-api` si es punto de extensión; 2) Implementar en módulo dedicado; 3) Registrar vía ServiceLoader; 4) Wiring en `host`/`host-bukkit`/`host-fabric`; 5) Tests + docs |

---

## Organización de la documentación

| Documento | Responsabilidad | Enlace |
|-----------|-----------------|--------|
| **README.md** (este archivo) | Página principal: presentación, estado, instalación, contribución, enlaces | — |
| **src/README.md** | Índice técnico: mapa módulos, dependencias, entry points, flows, discrepancias | [`src/README.md`](src/README.md) |
| **docs/workdir/PLAN.md** | Plan vivo: fases, estado actual, próxima acción, deuda conocida | [`docs/workdir/PLAN.md`](docs/workdir/PLAN.md) |
| **docs/workdir/ADR.md** | Architecture Decision Records: decisiones inmutables con contexto/fecha/consecuencias | [`docs/workdir/ADR.md`](docs/workdir/ADR.md) |
| **docs/wiki/01-Introduction.md** | Entrada wiki usuario/dev: quick start, módulos, arquitectura, guías | [`docs/wiki/01-Introduction.md`](docs/wiki/01-Introduction.md) |
| **docs/wiki/02-Configuration.md** | Guía configuración (config.yml, channels, rules, translators, sync) | [`docs/wiki/02-Configuration.md`](docs/wiki/02-Configuration.md) |
| **docs/wiki/05-iFlow-Rules.md** | ⚠️ Legacy: describe el motor de reglas antiguo (`DefaultRouter`, SpEL), restaurado en `iflow-firewall` y seleccionable desde el hub (`config/iflow/config.yml`). La VM `.flow` y Wasm no usan SpEL | [`docs/wiki/05-iFlow-Rules.md`](docs/wiki/05-iFlow-Rules.md) |
| **docs/wiki/08-Commands.md** | Referencia de comandos con raíz configurable (`commands.yml` v2) | [`docs/wiki/08-Commands.md`](docs/wiki/08-Commands.md) |
| **docs/wiki/10-Module-Manager.md** | Module Manager runtime: install/update/remove/info, repos, firmas | [`docs/wiki/10-Module-Manager.md`](docs/wiki/10-Module-Manager.md) |
| **docs/prompts/** | Material de referencia: contexto del proyecto, diseños de componentes y contratos de formato | [`docs/prompts/README.md`](docs/prompts/README.md) |
| **.opencode/skills/** | Procedimientos que el agente ejecuta por sí mismo (auditar, generar documentación) | [`docs/prompts/README.md`](docs/prompts/README.md) § Prompt frente a skill |
| **docs/prompts/diseno/iflow-cpu-implement.md** | Especificación técnica de referencia v3 de iFlow VM (32 bits), derivada de la auditoría manual 2026-10-20 (41 hallazgos `IFLOW-MAN-01..41` + 9 arquitecturales `IFLOW-MAN-46..54`: capas BIOS/kernel/router, `ExecutionContext` mutable, `MessageHostContext` acoplado, sin kernel/scheduler, `VmBus` subutilizado, `machineLock` global, mensaje como IRQ, multi-núcleo 32 bits; 4 diferidos `IFLOW-MAN-42..45`: idioma de render, `Formats` multi-entrada, redirect y `Direction.channel`; fallback neutral, little-endian único, decode jerárquico `MOV`, máquina persistente sin fuel, rate limit como política de userspace, routing tipado, contador de ciclos y journal limitado al mensaje; arquitectura ROM/BIOS/kernel/32 bits) | [`docs/prompts/diseno/iflow-cpu-implement.md`](docs/prompts/diseno/iflow-cpu-implement.md) |
| **tools/project-metrics/README.md** | Herramienta de métricas: ~30 métricas diarias, rúbrica de 12 familias, juez cualitativo | [`tools/project-metrics/README.md`](tools/project-metrics/README.md) |
| **src/<modulo>/README.md** | Codeguide por módulo: responsabilidades, deps, data flow, entry points | Ver [`src/README.md`](src/README.md) §3 |

> **Criterio de carpetas:** `docs/workdir/` guarda documentos de trabajo y `docs/prompts/` material de referencia (fuentes de verdad que se consultan). Los procedimientos —auditar, generar documentación— no son prompts: son skills en `.opencode/skills/`, y el criterio completo está en [`docs/prompts/README.md`](docs/prompts/README.md). Un prompt ya implementado que no se vaya a reutilizar se elimina; no se mantiene como histórico.

---

## Validación realizada

- [x] Advertencia "Actualmente en desarrollo intenso — No apto para producción" visible al inicio
- [x] Funcionalidades clasificadas con estados honestos y evidencia (tests, build, probado en servidor)
- [x] Propósito, enfoque, objetivos y límites explicados sin promesas futuras
- [x] Catálogo de 44 módulos reales agrupados por responsabilidad con estado
- [x] Instalación distingue: uso plugin (requiere build previo) vs desarrollo vs tests
- [x] IDE (IntelliJ, VS Code) y terminal documentados con comandos verificables
- [x] Comandos build/test/verificación contrastados contra `settings.gradle`/`build.gradle` y tareas reales
- [x] Contribución: flujo conservador sin inventar políticas inexistentes
- [x] `src/README.md` conserva su responsabilidad de mapa técnico y se enlaza
- [x] Documentación técnica extensa en archivos especializados (wiki, ADR, module READMEs)
- [x] Enlaces internos válidos y rutas relativas correctas desde GitHub
- [x] No se han inventado capacidades, releases, comandos ni requisitos
- [x] Verificación local: `build` + `checkArchitecture` + `checkLocks` (44/44), 1441 tests JVM en 42 módulos (0 fallos, 10 skipped) y suite JS unitaria (2026-11-05); el run #65 detectó metadata de verificación incompleta en un checkout limpio, se corrigió y el run #66 sobre `acd7b25` completó los cuatro jobs en verde

---

## Licencia

GPL-3.0 — Ver [`LICENSE`](LICENSE) (si existe en el repo) o cabecera de archivos fuente.

---

*Última actualización: 2026-12-20 — `iflow-16` (línea 16-bit, `.flow` v2) e `iflow-32` (línea 32-bit, ISA/`HOST` v3) separadas por ADR-038; VM-1 (ADR-040) y VM-2 (ADR-047) implementados: `iflow-32` usa `FLOWROM` v4 con BIOS XIP separado e inmutable, ROM de programas sin fetch, parser que rechaza v3 y compilador que exige BIOS en `0x00F00000`; V4 completo con scheduler guest, bus de eventos y router, 435 tests en `iflow-16` y 370 en `iflow-32`. El hub selecciona un motor y nunca hace fallback entre líneas. El release sigue descartado por decisión del proyecto; quedan AUD-1, AUD-2 y E2E.1 posterior a `1.0.0`.*