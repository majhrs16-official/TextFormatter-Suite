# suite-runtime — runtime neutral de módulos

> **Purpose**: descubrir, resolver, activar y desactivar los módulos instalados
> y construir el pipeline del host sin importar features ni adaptadores de
> plataforma.

---

## 1. Responsibilities

- **Ciclo de vida** — `SuiteRuntime` resuelve el grafo con `kernel`, crea el
  `ModuleClassLoader` de cada paquete, ejecuta los `ModuleActivator` y publica
  los servicios en `RuntimeServiceRegistry`, incluido `StorageService`.
- **Host** — `ModuleHost` y `DefaultModuleContext` entregan a cada módulo su
  `PluginLogger`, su directorio `config/<module>/`, su `ServiceRegistry` y sus
  recursos.
- **Paquetes** — `PackageRuntime` conecta el Manager (`PackageManager` SPI) con la
  activación; aplica los cambios de paquete y conserva el estado. Los paquetes
  `manager-spi`/`manager-core`/`manager-apt` y `host-*` se marcan
  `RESTART_REQUIRED` al actualizarse: sus clases no se cambian en caliente.
- **Bootstrap del manager** — `ManagerBootstrap` lee `library/status`; si hay
  manager instalado valida inventario/hashes y lo carga con classloader aislado.
  Si no existe, verifica `SHA256SUMS` y arranca el seed embebido en
  `META-INF/suite/seed/` del JAR del runtime/host. Un manager instalado incompleto,
  corrupto o sin `PackageManagerProvider` falla explícitamente y nunca cae al seed.
- **Comandos** — `SuiteCommands`, `RuntimeCommandRegistry`, `CommandRootConfig` y
  `RootCommand` construyen el árbol raíz desde `config/suite/commands.yml`.
- **Configuración** — `DefaultConfigInstaller` instala los defaults que falten y
  `RuntimeConfigRegistry` expone la configuración resuelta. `StorageBootstrap`
  crea `config/storage/config.yml`, selecciona el backend activo YAML/JSON y
  `SuiteRuntime` publica `StorageService` para los módulos. `YamlUserLanguageStore`
  persiste el idioma por UUID en `<data>/storage.yml` (estado del host, no config).
- **Autoridad iFlow** — `ProgramGrantConfigStore` carga la clave `grants`
  (`config/iflow/grants.<ext>` del backend activo; concesiones por SHA-256,
  fail-closed) y `AppendOnlyActionAudit` escribe
  `<data>/config/iflow/audit.log` con una línea por intento. Ambos se registran
  como servicios antes de activar paquetes y se recargan/cierran con el runtime.
- **Estado y eventos** — `RuntimeStateStore`, `RuntimeEventBus` y
  `RuntimeScheduler` sostienen el estado de ejecución y la publicación de eventos
  de ciclo de vida.
- **Debug opt-in** — `SuiteRuntime` arranca `host.debug.DebugEndpoint` solo si
  `-Dtextformattersuite.debug.endpoint.enabled=true`, con puerto
  `-Dtextformattersuite.debug.endpoint.port` (9091 por defecto) y token
  obligatorio en `TEXTFORMATTERSUITE_DEBUG_TOKEN` (o
  `-Dtextformattersuite.debug.endpoint.token`). Sin token o puerto inválido el
  arranque falla explícitamente; `stop()` cierra el endpoint.

## 2. Non-responsibilities

- No contiene listeners de Bukkit/Fabric/Velocity: eso pertenece a
  `host-bukkit`, `host-fabric` y `host-velocity` (planificado).
- No implementa features de texto, traducción, iFlow ni sync.
- No descarga paquetes: delega en `manager-apt`/`manager-core`.
- No define la configuración de cada módulo: solo entrega su directorio.

## 3. Dependencies

| Dependency | Type | Reason |
|------------|------|--------|
| `core-api`, `core-render` | Compile | Contratos neutrales y puertos de render |
| `storage-core`, `storage` | Compile | Contrato neutral de configuración y servicio de persistencia YAML/JSON |
| `host`, `kernel` | Compile | Pipeline y resolución del grafo |
| `manager-spi` | Compile | Contrato `PackageManager` y resultados; runtime no enlaza implementaciones |
| `manager-core`, `manager-apt` | Test only | Fixtures directos de instalación; producción usa seed o paquete instalado |
| `snakeyaml` | Compile | `commands.yml` y `storage.yml` |
| Features (`textformatter`, `chattranslator`, `iflow-*`, `sync-*`, `observability`, `presets`, `tester`) | Test only | Fixtures de activación; no están en producción |

## 4. Consumers

| Consumer | Usage |
|----------|-------|
| `host-bukkit` | Construye el runtime en `onEnable` y registra comandos/listeners |
| `host-fabric` | Construye el runtime en el inicializador del mod |
| `manager-apt` | Solicita instalación/actualización/eliminación a través de `PackageRuntime` |

## 5. Main Components

| Component | Role |
|-----------|------|
| `SuiteRuntime` | Fachada de arranque, recarga, activación, parada y debug opt-in |
| `ManagerBootstrap` | Resolución instalado > seed, validación de hashes y classloader aislado |
| `ModuleHost` / `DefaultModuleContext` | Contexto neutral entregado a cada módulo |
| `ModuleClassLoader` | Carga aislada de los JARs de módulo |
| `PackageRuntime` | Aplica cambios de paquete y activa/desactiva módulos |
| `SuiteCommands` / `RuntimeCommandRegistry` | Árbol de comandos y comandos raíz |
| `DefaultConfigInstaller` | Instala defaults en `config/suite/` (YAML del host) y `config/<module>/` con la extensión del backend activo |
| `ProgramGrantConfigStore` | Concesiones de programas iFlow por SHA-256 (`config/iflow/grants.<ext>` vía storage) |
| `AppendOnlyActionAudit` | Auditoría append-only de acciones sync (`config/iflow/audit.log`) |
| `YamlUserLanguageStore` | Persistencia de idioma por UUID (`storage.yml`) |

## 6. Configuración

El layout canónico está en `docs/prompts/diseno/storage.md`. El runtime lee
`config/suite/` para el host y entrega `config/<module>/` a cada módulo. No
existe un lector de la raíz plana ni de `config/manager/`.

`config/storage/config.yml` es el bootstrap mínimo (siempre YAML) con
`backend: yaml|json` y `config-version: 1.0`; un backend desconocido falla. Un
solo backend está activo por instalación: los archivos de módulo usan la
extensión de ese backend y un layout mixto se rechaza. El cambio de backend es
export/import explícito a una ruta nueva, nunca migración en runtime.

`DefaultConfigInstaller` solo escribe defaults canónicos ausentes; no migra ni
lee archivos de la raíz plana. En backend YAML conserva los recursos por copia
raw (comentarios incluidos); en backend JSON los convierte a documentos
canónicos. Instala también `config/iflow/grants.<ext>` vacío (`grants: {}`) en
la extensión del backend activo, de modo que todo programa queda denegado hasta
que el operador conceda capacidades. El hub `iflow` publica `IflowHub`, pero el
runtime no exige un motor activo: las features son opcionales y una etapa
ausente se registra `SKIPPED` sin bloquear el pipeline.

`textformatter` es el primer consumidor real: sus canales se leen como claves
`channels/<canal>` mediante `StorageService`, sin conocer YAML/JSON. Los demás
módulos conservan todavía sus lectores YAML propios; su migración a storage no
forma parte de este alcance.

`config/suite/config.yml` acepta `outputs` y `outputs-parallel`; `SuiteRuntime`
los carga en `HostConfig` y el motor resuelve el plan efectivo por mensaje.

## 7. Verification

```bash
./gradlew :src:suite-runtime:test --no-daemon
```

`SuiteRuntimeTest.debugEndpointStartsWhenEnabledAndStopsWithRuntime` cubre el
arranque opt-in de `DebugEndpoint`, la autenticación y su cierre con el runtime;
`invalidDebugEndpointPortFailsExplicitly` cubre la configuración inválida.
