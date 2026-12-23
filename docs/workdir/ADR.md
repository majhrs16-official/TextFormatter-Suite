# ADR — TextFormatter Suite v1.0 (pre-release)

Fecha: 2026-08-14 · Estado: aceptado (pre-release, sin versión estable) · Última actualización: 2026-12-22

> **Documento vivo:** se actualiza en el mismo cambio que introduce una decisión de arquitectura.
> Solo conserva decisiones vigentes; el historial cerrado, las fases y el estado operativo viven en
> `PLAN.md` y en Git. Este documento no mantiene roadmaps, tablas de estado ni registros de
> implementación.
>
> **Régimen pre-1.0:** ver ADR-034. `1.0.0` es la etiqueta de release de la base integrada; el
> betatesting/E2E real se ejecuta después y sus fallos se corrigen en la línea beta.

## Contexto

Reemplaza el ChatTranslator monolítico (v4). ChatTranslator pasa a significar solo los traductores
(`GTranslate` y `LTranslate`). El conjunto completo de módulos que arma todo lo que era
ChatTranslator original + mucho mayor potencial se llama **TextFormatter Suite**.

## Nombre

- **Suite**: TextFormatter Suite (paraguas, el conjunto de módulos).
- **ChatTranslator**: retirado como marca global; queda únicamente para los traductores
  GTranslate/LTranslate.
- Renombrado en código (respecto a v4): `FormatGroups` → `Channels`, `FormatApplier` →
  `ChannelApplier`, `FormatCatalog` → `ChannelCatalog`, `lastFormatPath` → `channel`.

## Principios (no negociables)

- Módulos `.jar` independientes, **repositorios git dedicados** por módulo (no subrepos/submódulos).
  Cada módulo es un **plugin/mod real** de la plataforma (Spigot o Fabric) por derecho propio.
- **Nada de modloader**: sin ciclo de vida gestionado (`load→enable→disable`), sin manifiesto
  custom, sin reflexión de métodos privados. Solo `ServiceLoader`/SPI.
- **Handshake doble, base mínima de contrato**:
  - Versión de la JVM (runtime): un módulo compilado contra X exige JVM ≥ Y.
  - Versión del contrato SPI (compilación): todos los artefactos `*-api` comparten la base `1.0.0`
    y el requisito se resuelve con `>= 1.0.0`; un mismatch por debajo de la base no se degrada con
    un adaptador. El runtime rechaza el módulo y exige actualizar el contrato y sus consumidores en
    el mismo cambio.
- **Kill switch limpio**: se rompe con la config v1.8 y con los tipos legacy
  `ChatMessage`/`ChatMessageType`. `CoreTranslator` se conserva como módulo legacy independiente
  (ADR-035), no como puente interno permanente: los consumidores nuevos usan el contrato vigente.
- **Permisos por canal: ambos métodos a la vez.** Base = un único permiso `cht.<channel>`
  (suscripción; poseerlo = estar adscrito al canal). Encima, `send-permission` /
  `receive-permission` opcionales para la asimetría nativa (p.ej. "todos leen, solo staff escribe").
  Default ACCEPT si no se define nada. Filosofía: cuando haya duda, se implementa la configuración
  extra, nunca se quita control. El emisor se ve a sí mismo como parte del tail de emisor, sin
  permiso extra.

## Contratos SPI (lo que cada módulo implementa/publica)

- `Translator` → GTranslate / LTranslate (herederos del nombre ChatTranslator).
- `ChannelFormatter` → módulo TextFormatter (motor `core/template` + Channels).
- `Router` → hub iFlow y sus backends.
- `SyncConnector` → módulos de borde: Discord / Telegram / HTTP / TCP-UDP.
- `ChannelRegistry` → índice centralizado (storage separado del formato).
- `Message`: dirección-as-audiencia (`Direction`), `languages()` por mensaje
  (`source`/`target`/`none`) sobreescribiendo el default del canal.

## Modelo Channel

- Destino nombrado con base `permission: cht.<channel>` (suscripción) más
  `send-permission`/`receive-permission` opcionales (asimetría nativa); default ACCEPT. La
  asimetría también puede vivir en reglas de iFlow. Suscripción ≡ poseer el permiso base.
- Tail: textos MiniMessage, tooltips, sonidos, `languages` default, `rate-limit` (ancho de banda
  por seg; no algoritmo CAKE).
- Estructura por archivo (`channels/chat.yml`, `channels/private.yml`, `channels/discord.yml`, …).

## iFlow

Hub de routing/firewall con default deny. La política v3 entrega con `DELIVER`, cancela el evento
con `CANCEL_EVENT` o falla con `ERROR` (ADR-031). Los motores `iflow-firewall`, `iflow-16`,
`iflow-32` e `iflow-wasm` son backends seleccionables por el hub (ADR-032); no son targets de
política. `iflow-16` e `iflow-32` son líneas separadas (ADR-038).

## Fases y estado

El plan de fases y el estado operativo viven exclusivamente en `PLAN.md`. Este ADR no mantiene
roadmaps, tablas de estado ni historial de fases.

## Consecuencias

- Los módulos publican a Maven (local o remoto) y conservan identidad de paquete separada, pero
  todos comparten la base de versión `1.0.0` durante el régimen pre-1.0; no hay matriz de
  compatibilidad entre versiones ficticias.
- El host de cada plataforma es mínimo (bootstrap + ServiceLoader/SPI).
- La migración desde v4 es un corte limpio, no incremental: v4 queda solo como referencia histórica
  y no se conservan adaptadores ni tipos legacy para convivir con él. Los módulos legacy
  independientes se declaran explícitamente (ADR-001 y ADR-035).

---

## ADR-001 — SpEL solo en `iflow-firewall`

**Estado:** Aceptada (2026-10-20; enmendada el 2026-10-27).

**Decisión.** SpEL no forma parte de `textformatter`, presets, `<expr>`, el editor web ni del
contrato de la VM. La única superficie ejecutable de políticas es iFlow. El motor
`iflow-firewall` conserva SpEL como implementación legacy independiente, con sandbox, allowlist de
clases, caché LRU acotada (1024) y `spring-expression` solo en su classpath. `iflow-16`, `iflow-32`
e `iflow-wasm` no usan SpEL. `rules.yml` acepta el esquema de reglas del motor legacy; el grafo del
editor se valida pero no se ejecuta. Cualquier política nueva debe implementarse en la VM o en Wasm.

**Consecuencias.** Una sola superficie de políticas por motor; `textformatter` no depende de Spring;
los consumidores nuevos usan el contrato vigente y no el motor legacy.

---

## ADR-002 — Puertos de entrega y despacho neutral

**Estado:** Aceptada. El punto 3 queda superado por ADR-036 (detalle en
`docs/prompts/diseno/pipeline-sync-v1.md` §9): `MessageDispatcher` se sustituye por
`PipelineEngine` + `RecipientResolver` + `DeliveryExecutor`. El resto sigue vigente.

**Decisión.**

1. `core-api` publica `ActorDirectory`: vista de solo lectura de la población conectada
   (`onlinePlayers/byUuid/byName/console`) con métodos *default* para mundo y radio.
2. `ChatDelivery` vive en `core-render`, no en `core-api`, porque su contrato usa Adventure
   `Component`.
3. `MessageDispatcher` vive en el host y es síncrono y thread-agnóstico. Expande `Direction`,
   deduplica por identidad de `Actor`, entrega por receptor y devuelve un `DispatchReport`.
4. La semántica de targets es la de ADR-031: `DELIVER`, `CANCEL_EVENT` y `ERROR`. No se conservan
   `REDIRECT` ni `CHANNEL_REDIRECT` como targets; la consola es un canal/actor y el cambio de canal
   se hace con `SET_CHANNEL` en una segunda fase de routing, sin reentrega recursiva.
5. El hilo lo elige el adapter; la entrega salta a main thread dentro de cada implementación de
   `ChatDelivery`.

**Consecuencias.** El adapter solo implementa `ActorDirectory` y `ChatDelivery`; el despacho no
depende de tipos de feature. Cualquier código que aún procese `CHANNEL_REDIRECT` es deuda de
alineación con ADR-031 y se corrige en el rediseño del pipeline.

---

## ADR-003 — Invariantes de seguridad y verificación

**Estado:** Aceptada.

**Invariantes vigentes.**

1. El registro de módulos es SPI-only: no se instancia un `Module` por reflexión. La validación de
   manifiesto es obligatoria y falla explícitamente si falta o no coincide.
2. SHA-256 es obligatorio para artefactos descargados; un asset sin hash se rechaza. La caché se
   verifica antes de reutilizar cualquier artefacto.
3. `verification-metadata.xml` y `dependencyLocking` cubren las dependencias; `checkLocks` forma
   parte del gate.
4. Los tokens sensibles se guardan en `char[]` y se limpian con `Arrays.fill('\0')` tras su uso.
5. `MiniEscape` escapa los caracteres con significado sintáctico en MiniMessage: `<` y `\`.
6. `HttpTransport` aplica protección SSRF: rechaza rangos privados, loopback, link-local, multicast
   y patrones denegados configurables; resuelve por `getAllByName()` y no confía en el primer
   registro.
7. Los loaders YAML usan `SafeConstructor`.
8. TLS + SHA-256 detectan corrupción y manipulación de transporte, no prueban autoría. La firma de
   paquetes, el pinning y los certificados quedan fuera de esta fase (ADR-029).
9. `library/status` registra solo instalación; el estado de ejecución vive en
   `runtime/modules.status` y nunca se mezcla con el inventario.

**Consecuencias.** La seguridad se apoya en el sandbox por módulo y en la responsabilidad del dueño
del repositorio; las allowlists y firmas son defensa en profundidad opcional, no el fundamento.

---

## ADR-004 — Modelo de ejecución de la VM de iFlow

**Estado:** Aceptada (2026-10-14). Enmendada (2026-12-19): la organización por bloques hardware y la
separación de la suite se rigen por ADR-040; se conserva la advertencia sobre ciclos/CPI.

**Decisión.** El modelo «CPU / banco de registros / bus / firmware» de la especificación es un
modelo mental, no un mapa de clases. La VM se implementa como intérprete con contexto de ejecución
reutilizable (`VmInterpreter` + `ExecutionContext` + *fuel budget*) y el bus como `VmBus`; no se
crean paquetes `cpu/`, `alu/` ni `bus/`. El boceto histórico de `ControlUnit`/`Cpu` no se importa.
La contabilidad de ciclos/CPI no existe y, si se necesita, se añade como capacidad nueva.

**Consecuencias.** Un único lugar para el ciclo y el despacho de IRQ; contexto pooled sin
asignaciones por ejecución; el *fuel budget* acota la ejecución. La separación de responsabilidades
se lee dentro del intérprete, no como estructura de paquetes.

---

## ADR-005 — La MMIO de dispositivos no la gobierna la PageTable

**Estado:** Aceptada (2026-10-19).

**Ámbito:** esta ventana MMIO rige `iflow-16`. `iflow-32` se rige por ADR-037.

**Decisión.** La apertura MMIO de dispositivos (256 B en `0x0F00–0x0FFF`) es espacio de
dispositivo, no memoria: no se traduce ni se comprueba por privilegio, igual que la MMIO real. La
protección por propiedad de página se mantiene para la memoria (ROM, constantes). El programa puede
escribir los registros de pantalla, PIC y su propia NVRAM; no hay escape al host porque el
periférico vive en el contenedor del programa. Un test fija que un maestro `PROGRAM` recibe
`PRIVILEGE_FAULT` al escribir RAM de la página kernel R/X pero sí configura la pantalla por la
apertura.

**Consecuencias.** El contrato queda escrito en `VmMemoryMap.DEVICE_MMIO_BASE` y referenciado desde
`VmBus`/`VmDevice`; no se lee como un bypass accidental. Si en el futuro se aísla la NVRAM en el
dominio supervisor, este ADR se enmienda.

---

## ADR-008 — `chattranslator` (fachada) y `translator` (proveedor)

**Estado:** Aceptada (2026-10-27).

**Decisión.** Se mantienen dos capabilities separadas: `chattranslator` publica la fachada y
`translator` identifica a los proveedores. La fachada se activa sin backends y el pipeline degrada
a no-op; los proveedores declaran que requieren la fachada. La dirección es **proveedor requiere
fachada**, nunca al revés. `TranslationService` no se usa como fallback automático: el camino
vigente es `ChatTranslator`. La capability se ata a la base `1.0.0`; no se versiona de forma
independiente.

**Consecuencias.** La traducción es opcional y el pipeline arranca sin proveedores. La nomenclatura
exige documentación explícita; si en el futuro se quisiera exigir al menos un backend, el modelo de
`Requirement` no expresa «opcional» y habría que enmendarlo.

---

## ADR-019 — Reestructuración modular: runtime, ciclo de vida y adaptadores delgados

**Estado:** Aceptada. Enmendada (2026-12-19): bootstrap embebido, actualización y nombres en
ADR-042/ADR-043.

**Decisión del usuario (2026-10-27).** No es un arreglo de dependencias: es una reestructuración de
la arquitectura. El objetivo es hot unload/upgrade real. La solución no es empezar por el loader
manteniendo la suite actual: hay que romper la suite, desarmar todo, reestructurar lo que debe ir y
lo que no, y volver a armarla como debería haber sido desde el principio. No se aceptan
implementaciones a medias, stubs, no-ops, adaptadores de compatibilidad sin fecha de eliminación ni
parches que preserven el acoplamiento actual. El Manager es el origen de la composición: actualiza
índices, descarga paquetes, resuelve dependencias, instala, inicializa en memoria y gestiona el
ciclo de vida. Spigot y Fabric no conocen ningún módulo de feature; solo implementan una API común
entre plataformas y adaptan, en reversa, los eventos de su Minecraft a una representación interna
agnóstica.

### Principios no negociables

1. **El core no conoce features.** `core-api`, `kernel`, `manager-*` y `suite-runtime` no importan
   `sync-*`, `textformatter`, `iflow-*`, `chattranslator`, `gtranslate`, `ltranslate`,
   `observability`, etc.
2. **Los adapters solo conocen la plataforma y la API.** `spigot-host` y `fabric-host` son
   bootstrap y dependen de `core-api` + `suite-runtime` + SDK de plataforma. La captura de eventos
   vive en `sync-bukkit`/`sync-fabric`, que además publican el sink local `bukkit`/`fabric`
   (ADR-036; detalle en `docs/prompts/diseno/pipeline-sync-v1.md` §17).
3. **El Manager es el orquestador.** Instalar, activar, desactivar, actualizar y reparar pasan por
   el Manager.
4. **Instalar no es activar.** El estado instalado y el estado activo se registran por separado;
   una activación fallida no se marca como éxito.
5. **El ciclo de vida es obligatorio para hot unload/upgrade.** Sin `start/stop` y liberación de
   recursos, no se promete hot reload.
6. **No hay doble camino.** Cuando una feature se migra al runtime, se elimina su cableado
   compilado en el mismo cambio. No se mantienen dos formas de arrancar.
7. **No hay stubs silenciosos.** Lo no soportado lanza un error explícito o se marca como
   `RESTART_REQUIRED`; nunca se devuelve `parent`, `false` o vacío fingiendo éxito.
8. **La arquitectura se verifica.** Un guard de dependencias/imports falla el build si aparece una
   violación.

### Principios adicionales

- **`force` significa forzar de verdad.** No omite conflictos de forma silenciosa: permite la
  instalación de paquetes excluyentes si el administrador lo decide, con advertencia.
- **Las librerías compartidas son dependencias, no parte del host.** Se empaquetan como
  `DEPENDENCY`, se relocalizan y se cargan por módulo; no se compilan dentro del JAR del host ni de
  los módulos.
- **Los metadatos autoritativos vienen del repositorio, no del JAR.** El manager consulta
  `packages.list`; el `METADATA/package.list` del ZIP se valida contra el índice.
- **`library/status` es una BD de programas instalados, no de ejecución.** La presencia de un
  paquete implica que está instalado y debe iniciarse; el estado de ejecución vive en
  `runtime/modules.status`.
- **`tester` es un módulo de producción.** Benchmarking en runtime y traza del pipeline completo;
  no es harness ni herramienta de desarrollo excluida.
- **Versiones concurrentes al estilo Debian.** La versión nueva reemplaza a la anterior resolviendo
  el grafo; durante un upgrade pueden solaparse v1 y v2 solo hasta confirmar el swap.
- **La captura de eventos de plataforma es un sincronizador descargable.** `sync-bukkit` y
  `sync-fabric` registran listeners, traducen a `Message`, despachan y publican el sink local
  `bukkit`/`fabric`; el host no los embebe (ADR-036; detalle en
  `docs/prompts/diseno/pipeline-sync-v1.md` §17).

### Contrato de módulo

`Module` se conserva como descriptor. Se añade un contrato de activación separado:

```java
public interface ModuleActivator {
    ModuleDescriptor descriptor();
    void start(ModuleContext context) throws Exception;
    void stop() throws Exception;
}
```

El JAR declara `META-INF/services/me.majhrs16.suite.api.ModuleActivator` y el `ModuleHost` lo
descubre con `ServiceLoader.load(ModuleActivator.class, moduleClassLoader)`.

`ModuleContext` no expone Bukkit ni Fabric:

```java
public interface ModuleContext extends AutoCloseable {
    String moduleId();
    Path configDir();
    SuiteLogger logger();
    ServiceRegistry services();
    EventBus events();
    Scheduler scheduler();
    ResourceTracker resources();
    PlatformInfo platform();
}
```

`ServiceRegistry` sustituye a `ServiceLoader` para servicios vivos:

```java
public interface ServiceRegistry {
    <T> Registration register(Class<T> type, T service);
    <T> Optional<T> find(Class<T> type);
    <T> List<T> findAll(Class<T> type);

    interface Registration extends AutoCloseable {
        void close();
    }
}
```

Cada registro queda asociado al `moduleId`; al desactivar el módulo se cierran sus registros, se
cancelan sus tareas y se liberan sus recursos.

### `ModuleHost`: carga, activación y hot upgrade

```java
public final class ModuleHost implements AutoCloseable {
    public List<ActivationResult> loadInstalled();
    public ActivationResult activate(Path jarPath);
    public UpgradeResult upgrade(String id, Path newJar, List<Path> dependencyJars);
    public DeactivationResult deactivate(String id);
    public Map<String, ModuleState> snapshot();
}
```

Estados: `INSTALLED`, `ACTIVATION_PENDING`, `ACTIVE`, `FAILED`, `ACTIVATION_FAILED`,
`RESTART_REQUIRED`, `REMOVED`.

Reglas del loader:

- Un `ModuleClassLoader` por módulo, con parent común de API.
- Parent-first solo para `me.majhrs16.suite.api.*` y `java.*`.
- Los contratos que cruzan paquetes viven en `me.majhrs16.suite.api.*`; una feature no expone sus
  tipos propios a otra feature.
- Child-first para las clases de implementación del módulo.
- El classloader recibe primero el JAR del módulo y después los JARs de los paquetes de tipo
  dependencia; un paquete `PACKAGE` no se añade al classloader de otro módulo.
- Las librerías compartidas no viven en el host: el manager las entrega como paquetes de
  dependencia relocalizados y el classloader del módulo las resuelve desde el scope asignado.
- Acceso a dependencias desde `library/dependencies`; un JAR fuera de ese directorio se rechaza.
- Cierre del classloader al desactivar. Si no puede cerrarse o quedan hilos/listeners, el estado
  pasa a `RESTART_REQUIRED`; no se marca como desactivado limpio.

Secuencia de activación:

1. Recibir del manager las entradas instaladas; `library/status` es la fuente de qué está instalado.
2. Resolver orden y dependencias con `kernel.ModuleGraph` y `DependencyResolver`.
3. Crear classloader y alcance de servicios.
4. Cargar `ModuleActivator`.
5. Validar descriptor, versión de API, plataforma y capacidades.
6. Crear `ModuleContext`.
7. Ejecutar `start()`.
8. Si falla: cerrar registros, ejecutar `stop()` de limpieza, cerrar classloader y marcar `FAILED`.
9. Si funciona: confirmar servicios y marcar `ACTIVE`.

La instalación y la desinstalación siguen las tres etapas de ADR-027. La desactivación efectiva de
una desinstalación es una barrera al inicio de la etapa 2; si un módulo no se detiene limpio, no se
toca ningún archivo. Un reemplazo por `Exclude` usa la misma barrera.

Invariante de paquete: un `PACKAGE` contiene uno o más JARs de módulo, cada uno con un `moduleId`
único declarado por su descriptor. El nombre del paquete no se usa como id de módulo. Las librerías
adicionales van en `DEPENDENCY`. `PackageRuntime` inspecciona todos los JARs antes de activar o
actualizar; cero JARs o ids duplicados son un error explícito.

### Clasificación de módulos

| Categoría | Módulos | Destino |
|---|---|---|
| Núcleo técnico | `core-api`, `kernel`, `manager-spi`, `manager-core`, `manager-apt`, `suite-runtime` | Compilado en el host; sin features |
| Adaptadores | `spigot-host`, `fabric-host`, `velocity-host` | Solo `core-api` + `suite-runtime` + SDK de plataforma; bootstrap sin listeners de chat ni lógica de feature |
| Sincronizadores de plataforma | `sync-bukkit`, `sync-fabric` | Paquetes de plataforma descargables; capturan eventos, traducen a `Message`, despachan y publican el sink local `bukkit`/`fabric` |
| Paquetes de dependencia | `logger`, `transport`, SnakeYAML, JDA, Adventure y demás librerías compartidas | Paquetes `DEPENDENCY`; el manager los descarga, verifica, relocaliza y carga por módulo |
| Paquetes base | `textformatter`, `messages`, `chattranslator`, `iflow`, `iflow-16`, `iflow-32`, `iflow-firewall`, `iflow-wasm` | Paquetes instalados por defecto; los motores iFlow no se excluyen |
| Paquetes opcionales | `gtranslate`, `ltranslate`, `sync-bus`, `sync-*`, `observability`, `presets`, `inworld`, `extension-api` | Paquetes neutrales; dependencias declaradas en `METADATA/package.list` |
| Producción auxiliar | `tester` | `PACKAGE` neutral + `TestProbe`; benchmarking y traza del pipeline |
| Harness | `loadtest`, `performance`, `example-extension`, `fixtures` | Fuera del artefacto de producción |
| Retirado | `ModuleLifecycleAdapter`, `SuiteHost.bootstrap` hardcodeado, descubrimiento por classpath, cableado de features en adapters, `common-legacy` | Eliminados; no se restauran |

Decisión por defecto: **todo feature es paquete**, incluso `textformatter`, `iflow-*`,
`chattranslator` y `messages`. El núcleo solo contiene contratos, kernel, manager y runtime;
`logger` y `transport` son paquetes de dependencia, no código del host. Los hosts no contienen
listeners de eventos.

### Reglas de dependencia

```text
spigot-host / fabric-host / velocity-host
  → core-api
  → suite-runtime
  → SDK de plataforma

suite-runtime
  → core-api
  → kernel
  → manager-spi / manager-core / manager-apt
  → logger / transport (librerías)
  ✗ ningún módulo de feature

core-api
  → JDK
  ✗ kernel, manager, host, features, plataforma

kernel
  → core-api

manager-*
  → core-api
  → kernel
  ✗ host, features, plataforma

feature module
  → core-api (y, si hace falta, APIs de host-core)
  ✗ otros features salvo dependencia declarada
  ✗ Bukkit / Fabric / Minecraft

sync-bukkit / sync-fabric
  → core-api
  → SDK de plataforma
  → MessageDispatch / ActorDirectory / PermissionChecker / UserLanguageStore
  ✗ features, host concreto, otros sync
```

### Hexágono por módulo y frontera plataforma↔módulo

Cada módulo se estructura como un hexágono. El núcleo contiene la lógica y los contratos; los
adaptadores implementan los puertos hacia tecnologías concretas. Ningún módulo neutral importa JDA,
Velocity, Paper, Bukkit ni Fabric. Ningún adapter de plataforma importa paquetes de feature.

1. **Núcleo neutral.** La lógica de `sync-discord`, `sync-velocity-core`, `inworld`, `tester`,
   `presets` y `extension-api` vive en clases sin tipos de plataforma.
2. **Adaptadores tecnológicos.** JDA, Velocity API, Paper/Bukkit y Fabric viven solo en adaptadores:
   `adapters/jda`, `velocity-host`, `sync-bukkit`, `sync-fabric` y el bootstrap de los hosts.
   El paquete de feature `sync-velocity-proxy` y el núcleo neutral `sync-velocity-core` no
   importan APIs de plataforma (ADR-039).
3. **Eventos agnósticos.** El sincronizador traduce el evento de Minecraft a `Message`/evento
   neutral y lo entrega al runtime; nunca registra listeners de Paper/Bukkit.
4. **Ciclo de vida no bloqueante.** `start()` no espera red ni servidores externos. Las conexiones
   se hacen en un adaptador con estado propio, reintentos y `stop()` determinista.
5. **Sin stubs.** Un paquete no se empaqueta si su operación principal es un no-op.
6. **Sin compatibilidad indefinida.** No se añaden adaptadores de compatibilidad sin fase de
   eliminación.
7. **Comandos y configuración neutrales.** Los módulos registran sus comandos y configuración por
   `api.command`/`api.config`; el host solo traduce la invocación de plataforma.

### Decisiones de composición

1. **Núcleo vs paquetes.** Todo feature es paquete. El núcleo técnico es `core-api`, `kernel`,
   `manager-*` y `suite-runtime`. `logger` y `transport` son paquetes de dependencia.
2. **`inworld` y `tester`.** `inworld` se parte en API neutral + implementación de plataforma.
   `tester` es un módulo de producción y se distribuye como paquete neutral con adapters.
3. **Extensiones.** `ExtensionManager` se unifica con `ModuleHost`: una extensión es un paquete de
   tipo extensión con el mismo ciclo de vida. No existe un `enum` cerrado de módulos conocidos.
4. **Versiones concurrentes.** Al estilo Debian: la versión nueva reemplaza a la anterior
   resolviendo el grafo; no hay coexistencia permanente de dos versiones del mismo paquete.
5. **Librerías compartidas.** Son paquetes `DEPENDENCY`; el classloader del módulo las resuelve
   desde el scope que el manager le asigna.
6. **Metadatos.** El `packages.list` del repositorio es la fuente de verdad; el manifiesto del ZIP
   se valida contra el índice.
7. **Seguridad.** Sandbox por módulo y responsabilidad del dueño del repositorio; SHA-256
   obligatorio, firmas y allowlists opcionales (ADR-003).

### Lo que este ADR no promete

- No promete que todos los módulos puedan actualizarse sin reinicio.
- No promete que todos los módulos sean neutrales a la plataforma.
- No promete compatibilidad con ningún bootstrap anterior; los caminos retirados no se restauran
  como fachada.
- No promete que todos los módulos liberen recursos en todos los escenarios; cuando no pueden, el
  estado es `RESTART_REQUIRED`, no un éxito fingido.
- No promete que la suite haya quedado funcional sin pasar por las puertas de calidad de cada fase.

---

## ADR-020 — Un único `config/suite/messages.yml` para todas las plataformas

**Estado:** Aceptada (2026-10-27).

**Decisión.** Los textos de UI viven en un único `config/suite/messages.yml`, independiente de la
plataforma. `HostPaths.suiteMessages()` resuelve la ruta canónica y `MessagesConfig` la consume. El
fallback al `messages.yml` plano anterior fue eliminado en P0.3; una ruta no canónica se ignora o
se rechaza, no se migra en runtime. `resetConfigs`/`copyDefaultsIfMissing` escriben y respaldan la
misma ruta en Spigot y Fabric.

**Consecuencias.** Una sola fuente de verdad para los textos de UI. `host` (core) conoce un recurso
de presentación; si en el futuro se quiere un `messages` por plataforma, se introducen overrides por
adapter. El archivo compartido puede contener claves específicas de una plataforma; hoy no hay
validación que lo impida.

---

## ADR-021 — API de configuración y comandos jerárquicos registrables

**Estado:** Aceptada (2026-10-29). Enmendada (2026-12-19): persistencia modular en ADR-044.

**Decisión.**

1. `core-api` publica `api.command`: `CommandRegistry`, `CommandSpec`, `CommandPath`,
   `CommandSource`, `CommandContext`, `CommandOption` y `CommandRegistration`.
2. `CommandSpec` es un árbol: nombre, aliases, descripción, permiso, uso, argumentos/opciones,
   hijos y ejecutor. El registro es por módulo y devuelve un `CommandRegistration`
   (`AutoCloseable`).
3. `ModuleContext.commands()` entrega un registro module-scoped; el runtime cierra todas las
   inscripciones después de `stop()`. El path por defecto es el namespace del módulo; un path
   explícito se declara y también se retira al desactivar. Un módulo no puede dejar comandos
   huérfanos.
4. `core-api` publica `api.config`: `ConfigRegistry`, `ConfigSection` y `ConfigRegistration`. Un
   módulo registra su sección (namespace, defaults, esquema, validador y reload). La configuración
   persistida no se borra al desregistrar; solo se retira la superficie de comandos/esquema.
5. `CommandRegistry` es el único punto de composición: los comandos del runtime (`help`, `list`,
   `state`, `install`, `remove`, `upgrade`, `repo`) usan la misma API; el host solo traduce la
   invocación de plataforma.
6. Conflictos de path/alias fallan explícitamente; no hay override silencioso. La política `force`
   solo aplica si se define explícitamente y deja warning.
7. Los comandos son neutrales: no importan Bukkit/Fabric; reciben `CommandSource`/`CommandContext`
   y responden por `reply`. La tab completion se deriva del árbol.
8. El árbol de comandos del host (`DynamicCommandRegistrar`/`DynamicCommand` y el Brigadier de
   Fabric) se elimina o se reduce a un adaptador de invocación; no se mantiene duplicado.

**Consecuencias.** Cada módulo publica comandos bajo su namespace sin conocer la plataforma.
Desactivar un módulo retira su subárbol; reactivarlo lo vuelve a registrar. El host deja de ser
dueño del árbol de comandos. La configuración existente sigue siendo del módulo; la API estandariza
la superficie, no impone un formato de archivo.

---

## ADR-022 — Raíz de comandos relocalizable

**Estado:** Aceptada (2026-10-29).

**Decisión.**

1. `CommandRoot` es un value object con segmentos (`["suite"]`, `["suite","module"]`, `["tf"]`) y
   aliases opcionales. Se declara en `config/suite/commands.yml`, no en código.
2. `CommandRegistry` almacena paths relativos al root. El runtime compone `root + path` al registrar
   y al resolver. Los módulos nunca ven ni hardcodean `/suite`.
3. El adaptador de plataforma registra el primer segmento del root y delega el resto al dispatcher
   neutral. Para roots multi-segmento, el dispatcher consume el prefijo y enruta el resto.
4. Help, usage y errores usan `CommandContext.root()`; no se concatenan strings `/suite`.
5. Cambiar la raíz es cambiar configuración: `root: [suite]` → `root: [suite, module]` o
   `root: [tf]`; los módulos no cambian. Los aliases permiten mantener `/suite` y `/tf` a la vez.
6. `base-name`, `actions` y `commands` están retirados: se ignoran y no hay migración en runtime.
   El esquema vigente es `root` + `aliases`.
7. Si la raíz cambia en caliente, el runtime re-registra el comando raíz; si la plataforma no
   permite desregistrar o restaurar, se marca `RESTART_REQUIRED` y no se publica la nueva raíz como
   activa. Si el nuevo registro falla, se intenta restaurar la raíz anterior y se informa `FAILED`.
8. Conflictos de root con comandos existentes fallan explícitamente; no se roba un comando ajeno.

**Consecuencias.** Migrar la raíz es configuración, no refactor. Los módulos son independientes del
nombre del comando raíz. El host solo necesita un adaptador de invocación de primer nivel. La
documentación y los mensajes deben usar `CommandContext.root()`.

---

## ADR-023 — Compilador C para iFlow VM

**Estado:** Aceptada. Diseño congelado. El orden de trabajo vive en
`PLAN.md`. No se implementa contra el ISA v2 de 16 bits. **Enmendada el
2026-12-17:** los objetos `_Atomic` enteros, enum y puntero cubren 1, 2, 4 y 8
bytes; los de 1 y 2 bytes ocupan un objeto de 4 bytes alineado a 4, y los de 8
bytes se alinean a 8 y usan la extensión atómica de 64 bits de ADR-037.

**Contexto.** `tools/iflow-compiler/` solo ensambla `.flowasm` v2 a `.flow` v2. No hay frontend C,
ni ABI C, ni runtime freestanding para la arquitectura v3. Escribir políticas en ensamblador es una
barrera real para autores y para el editor. El compilador no pertenece al host: es una herramienta
offline/CI; el servidor solo carga ROM ya compilada y verificada.

**Decisión.**

1. **Herramienta separada.** Se añade `tools/iflow-c/` con el CLI `iflow-cc`, implementado en
   TypeScript sobre Node.js 18+, igual que el assembler actual. No sustituye a
   `tools/iflow-compiler/`: el compilador C emite `.flowasm` v3 y el assembler v3 sigue siendo el
   único codificador de instrucciones y el único productor de ROM.
2. **Pipeline.** Preprocesador → lexer → parser → análisis semántico → AST tipado → IR de tres
   direcciones → optimización local → lowering al target → asignación de registros → emisión de
   `.flowasm` v3. El assembler v3 resuelve símbolos, relocaciones, TOC, hash y segmentos.
3. **Lenguaje.** Subconjunto C11 freestanding: tipos `void`, `_Bool`, `char` sin signo, `signed
   char`, `short`, `int`/`long` de 32 bits, `long long` de 64 bits, `float` (binary32),
   `double`/`long double` (binary64), punteros de 32 bits, arrays, `struct`, `union`, `enum`,
   `typedef`, `const`, `volatile`, `_Atomic` escalar/puntero, control de flujo completo, funciones,
   `static`/`extern`, `goto`, `switch`, `_Static_assert`, macros de objeto/función, `#include`,
   condicionales, `#`/`##` y ensamblador inline estilo GNU (`asm`/`asm volatile` y forma extendida
   con constraints `r`/`m`/`i`). `volatile` no se elimina, duplica ni reordena. `_Atomic` soporta
   cargas, almacenes, intercambio, CAS y fetch-add/sub/and/or/xor.
4. **Exclusiones explícitas.** `_Complex`, hilos, `setjmp`/`longjmp`, VLA, bitfields, caracteres
   anchos, `_Generic`, `typeof`, `asm goto` y funciones variádicas. Un uso no soportado falla con
   diagnóstico y ubicación; no se acepta en silencio ni se degrada. Las exclusiones se revisan con
   ADR propio si una política real las necesita.
5. **Preprocesador.** Incluye `#include` con rutas de búsqueda, macros de objeto y de función,
   `#`/`##`, `#if`/`#ifdef`/`#ifndef`/`#elif`/`#else`/`#endif`, `#undef`, `#error` y `#pragma once`.
6. **ABI C v3.** Se congela sobre el ISA v3: little-endian, alineación natural, pila de 4 bytes (8
   para 64 bits), argumentos en pila de derecha a izquierda, limpieza del llamador, retorno en
   `R0`/`R1:R0`, GPR caller-saved, `SP`/`FP` preservados, `struct`/`union` por valor con puntero
   oculto, `char` sin signo y `size_t`/`uintptr_t`/`ptrdiff_t` de 32 bits. `float`/`double` se pasan
   en pila y se retornan en `R0`/`R1:R0`; el baseline es soft-float. Un cambio de ABI requiere
   enmendar este ADR.
7. **Runtime `libiflow`.** Biblioteca freestanding enlazada en el programa: `crt0`, `mem*`, `str*`,
   rutinas de 64 bits, helpers soft-float IEEE-754, helpers atómicos y arena allocator explícito. No
   provee `stdio`, `printf` ni `malloc`/`free` estándar hasta que el kernel defina su ABI; lo no
   implementado falla al enlazar, no se simula.
8. **Modelo de programa.** El baseline compila un programa completo (una o varias unidades `.c` en
   la misma invocación) a un único `.flowasm` v3. No hay formato de objeto estable ni linker de
   objetos separado; si se necesita, se añade con ADR. El loader inicializa `.data` y zeroa `.bss`;
   `crt0` llama a `main`. No hay constructores globales.
9. **Optimización.** `-O0` es el default y debe ser correcto antes que rápido. `-O1` puede aplicar
   plegado de constantes, propagación local, eliminación de código muerto y peephole, sin explotar
   comportamiento indefinido, sin alterar `volatile` y sin reordenar operaciones atómicas. La coma
   flotante mantiene semántica IEEE-754 por defecto; `-ffast-math` no es baseline. La salida es
   determinista.
10. **Seguridad.** El compilador no corre en el host ni en el servidor. No descarga dependencias en
    tiempo de compilación ni ejecuta código del fuente. La ROM resultante es dato no confiable para
    la VM: se valida por hash, segmentos, permisos y límites como cualquier otro artefacto. El
    editor puede invocar el compilador en cliente/CI, nunca en el proceso del host.

****Enmienda 2026-12-17 (atómicos por anchura).** Los objetos `_Atomic` de enteros, enums y
punteros cubren 1, 2, 4 y 8 bytes. C11 permite que un tipo atómico tenga tamaño y alineación
distintos del no atómico: `_Atomic char` y `_Atomic short` ocupan 4 bytes alineados a 4 para que
un acceso de palabra nunca cruce el objeto ni una página, y el backend preserva los bytes vecinos
con `LR.W`/`SC.W` sobre la palabra contenedora. Los objetos de 4 bytes mantienen tamaño y
alineación 4. Los de 8 bytes mantienen tamaño y alineación 8 y usan `LR.D`, `SC.D` y `AMO*.D` de
la enmienda de ADR-037; sus operaciones compuestas fuera de suma, resta, AND, OR e intercambio
retienen la reserva con un bucle `LR.D`/`SC.D`. Los tipos atómicos flotantes y agregados no
forman parte del subconjunto y fallan con `IFC0008`. El intercambio y el compare-exchange
públicos, y la superficie de `stdatomic.h`, siguen en C3; el IR ya cubre la semántica atómica de
carga, almacén y lectura-modificación-escritura.

**Prerrequisitos.** El ISA/ABI v3 y el assembler v3 deben estar congelados antes de implementar el
compilador. El orden y las puertas de trabajo se rastrean en `PLAN.md`.

**Consecuencias.** Los autores pueden escribir políticas en C sin aprender el ISA; el assembler
sigue disponible para firmware y código de máximo control. No se promete C completo: libc estándar,
objetos separados, VLA, bitfields, variádicas, `setjmp`/`longjmp`, `_Complex` y otras funciones
quedan fuera hasta que una necesidad real y un ADR las incorporen. El mantenimiento del compilador
es deuda explícita del proyecto; cada exclusión y limitación debe estar documentada y probada.

---

## ADR-024 — Puerto neutral de renderizado enriquecido

**Estado:** Aceptada (2026-10-30).

**Decisión.**

1. `core-render` es un módulo neutral separado de `core-api` porque su contrato usa
   `net.kyori.adventure.text.Component`. `core-api` sigue sin dependencias.
2. `MessageComponentRenderer` recibe `Message`, `Actor`, idioma de origen e idioma de destino ya
   resueltos. No decide routing, permisos ni entrega.
3. `TextFormatterMessageRenderer` implementa `MessageRenderer` (texto plano) y
   `MessageComponentRenderer` (componente enriquecido). `textformatter` registra ambas interfaces en
   su `ModuleContext`.
4. `SuiteHost` recibe el renderizador por constructor. Su constructor público solo usa puertos
   neutrales y configuración del host, de modo que el runtime puede ensamblarlo después de activar
   los paquetes.
5. No se conserva un segundo pipeline en los adapters ni un bootstrap heredado.

**Consecuencias.** El pipeline deja de importar tipos de `textformatter` y `chattranslator`.
`checkArchitecture` escanea `core-render` como módulo neutral. La construcción real del pipeline
desde `ServiceRegistry` es responsabilidad de `suite-runtime`.

---

## ADR-025 — Adapters delgados sobre `SuiteRuntime`

**Estado:** Aceptada (2026-10-30). Enmendada (2026-12-19): nombres `host-*` y bootstrap en
ADR-042/ADR-043.

**Decisión.**

1. `spigot-host`, `fabric-host` y `velocity-host` solo crean `PlatformPorts`, registran los puertos
   propiedad del adapter y arrancan `SuiteRuntime`. El comando raíz se registra con
   `runtime.registerCommands()`.
2. Los adapters no importan `host`, `kernel`, `manager` ni paquetes de feature.
   `checkArchitecture` lo verifica. `velocity-host` implementa los puertos neutrales de proxy
   (`VelocityProxyTransport`) y no contiene protocolo, rutas ni lógica de federación (ADR-039).
3. `ChatDelivery` vive en `core-render` porque su contrato usa Adventure. `InWorldPlatform` e
   `InWorldService` viven en `core-api`; el paquete `inworld` implementa y publica el servicio, y el
   adapter solo ve el puerto.
4. `YamlUserLanguageStore` vive en `suite-runtime`; `SuiteRuntime` expone `defaultLanguage()` sin
   publicar `HostConfig` a los adapters.
5. La captura de eventos de chat/join/quit/death no pertenece al host: se implementó en
   `sync-bukkit`/`sync-fabric`, que además publican el sink local `bukkit`/`fabric` (ADR-036;
   detalle en `docs/prompts/diseno/pipeline-sync-v1.md` §17).
6. No se conserva un segundo pipeline en los adapters. `SuiteHost.bootstrap`, `SuiteBootstrap`,
   `RouterFactory`, `IflowEngineSelector` y `ConfigValidator` se retiraron del módulo `host`. Los
   tests y benchmarks cablean las implementaciones reales con fixtures locales, fuera del classpath
   de producción.

**Consecuencias.** Instalar o descargar un paquete es la única forma de cambiar features en
producción. Los adapters pueden compilar contra `core-api`, `core-render`, `suite-runtime` y el SDK
de plataforma. El `runtimeClasspath` de `suite-runtime` no arrastra paquetes de feature; `host` solo
depende de `core-api`, `core-render`, SnakeYAML y Gson.

---

## ADR-026 — Hot upgrade, fugas y límites de dependencias

**Estado:** Aceptada. Enmendada (2026-12-19): manager/apt/dpkg siguen el ciclo normal con seed
embebido y actualización en ADR-042. Parcialmente sustituida por ADR-027: se mantienen las reglas de detección de
fugas, dependencias compartidas, paquetes multi-JAR y retirada de APIs legacy; la secuencia de
activación, el contrato manager-runtime y la política de rollback pasan a ADR-027.

**Decisión vigente.**

1. Las rutas de instalación son versionadas por directorio: `library/packages/<id>/<version>/` y
   `library/dependencies/<id>/<version>/`, con la versión instalada referenciada desde
   `library/status`. Ningún JAR activo se sobrescribe durante la preparación.
2. La desactivación valida cuatro fugas antes de declarar `INSTALLED`: fallo de `ResourceTracker`,
   registros de owner restantes, classloader no cerrado e hilos vivos en el `ThreadGroup` del
   módulo. Cualquier fuga produce `RESTART_REQUIRED`. Las tareas del scheduler que siguen
   ejecutándose también cuentan como owner vivo.
3. Un upgrade de una dependencia compartida se rechaza si algún módulo activo la usa (directa o
   transitivamente); el mensaje exige reiniciar. La comprobación ocurre en la fase de preparación,
   antes de tocar `library/packages`, `library/dependencies` o `library/status`.
4. Un paquete `PACKAGE` contiene uno o más JARs de módulo. Cada JAR declara su `moduleId` en
   `ModuleActivator.descriptor()` y el runtime mapea activación, upgrade y retirada por ese id. Los
   ids deben ser únicos dentro del paquete; cero JARs o ids duplicados son un error explícito.
5. `ModuleLifecycleAdapter`, `ModuleLifecycle`, `ModuleCoordinate`, `ModuleDescriptor` y
   `Environment` de `manager-spi`, junto con `ManagerFacade.discoverAll()`/`getLoadedModules()`, se
   eliminan. El descubrimiento por classpath ya no es una vía de producción.

**Consecuencias.** El manager conserva la propiedad de los hechos de instalación; el runtime
conserva la propiedad del estado vivo. Ninguno simula el estado del otro. Las dependencias
compartidas no se actualizan en caliente mientras estén en uso; el reinicio es la vía segura.

---

## ADR-027 — Instalación por etapas y semántica de fallo

**Estado:** Aceptada. Enmendada (2026-12-19): etapas aplicables a manager/apt/dpkg y actualización
del host en ADR-042. Sustituye la secuencia de activación/rollback de ADR-026 y
retira `keepBoth` como mecanismo de recuperación automática.

**Contexto.** El flujo anterior mezclaba red, commit de archivos y arranque. Un fallo de arranque
podía disparar compensación de archivos y reactivación de versiones anteriores. El usuario fija un
pipeline determinista: primero se completa la adquisición, después el commit de archivos y solo
entonces se arranca en orden jerárquico. La única reversión automática es la del commit de archivos;
un fallo de arranque no deshace una instalación ya desplegada.

### 1. Etapa 1 — Adquisición independiente

Antes de modificar cualquier ruta de instalación, el manager construye un plan completo e inmutable
con paquetes principales y dependencias transitivas, versiones resueltas y conflictos
`Exclude`/`Provide`, plataforma/arquitectura/capacidades, hashes SHA-256, tamaños y metadatos, y
orden jerárquico de instalación y activación.

Todos los ZIP y dependencias se descargan y verifican en caché antes de tocar `library/packages`,
`library/dependencies` o `library/status`. La caché es contenido-direccionada:

```text
library/cache/downloads/<sha256>/<archivo>.zip
library/cache/downloads/<sha256>/<archivo>.zip.part
library/cache/operations/<operationId>.json
```

Cada artefacto tiene un estado explícito `PENDING` o `COMPLETE`. Solo es `COMPLETE` cuando el
archivo final existe, su tamaño coincide y su SHA-256 se verificó. Un `.part` nunca se reutiliza
como artefacto válido. Reanudar significa reutilizar los `COMPLETE` y descargar únicamente los
`PENDING`. `/<root> cache clean` borra descargas, parciales y manifiestos de operaciones, pero no
toca paquetes instalados, `library/status`, el journal ni `library/trash`.

La desinstalación no descarga nada. Su etapa 1 resuelve el cierre de dependencias inverso y valida
que ningún módulo restante dependa de lo retirado.

### 2. Etapa 2 — Commit de archivos con journal duradero

La etapa 2 aplica **todos** los cambios del plan en una sola transacción. Antes de la primera
mutación escribe un journal durable en `library/journal/<operationId>.log` con la instantánea del
`library/status` anterior, archivos preparados/creados/reemplazados/retirados, versiones y
directorios anteriores, operaciones completadas y pendientes de revertir, y acciones de rollback
por operación.

El journal se escribe en modo append-only, se sincroniza a disco (`fsync`) y se trata como la fuente
de recuperación ante excepciones, `kill -9`, corte de energía o reinicio abrupto. Los archivos se
mueven con rename atómico dentro del mismo sistema de archivos y se sincroniza el directorio padre.
El nuevo `library/status` se escribe en un temporal, se sincroniza y se publica con rename atómico;
**ese rename es el punto de commit**. Antes del punto de commit, la recuperación revierte todas las
operaciones registradas y restaura el estado anterior. Después del punto de commit, la recuperación
completa la limpieza y nunca revierte la instalación. El runtime no arranca hasta que el journal se
ha recuperado y la etapa 2 está confirmada.

Los archivos de paquetes viven en directorios versionados; la versión nueva no sobrescribe los
archivos de la versión activa. Instalar la misma versión ya presente se rechaza: para repararla hay
que retirarla primero. `library/status` guarda la referencia persistente a la versión instalada y
es el único puntero autoritativo. Los archivos no versionados (por ejemplo, configuración
reemplazada) se respaldan en `library/backup/<operationId>/` antes de sustituirlos. Si falla
cualquier paso, se restaura el journal completo: archivos anteriores, archivos nuevos retirados,
`library/status` anterior y directorios de versión. La caché de descargas no se borra.

En una desinstalación, la etapa 2 empieza con una **barrera de runtime**: desactiva los módulos
afectados en orden inverso antes de mover sus archivos. Si la desactivación falla o deja fugas, se
aborta antes de tocar archivos y se marca `RESTART_REQUIRED`; no se borra nada. Si la desactivación
es limpia, mueve los archivos propios a `library/trash/<operationId>/`, actualiza `library/status`
y confirma el journal. Si el commit de archivos falla después de desactivar, restaura los archivos
y reactiva las versiones anteriores; si esa reactivación no puede verificarse, conserva los
archivos restaurados y marca `RESTART_REQUIRED`. Un reemplazo por `Exclude` usa la misma barrera: la
etapa 2 desactiva los paquetes que el plan retira antes de mover sus archivos y la etapa 3 solo
activa los paquetes nuevos. Las sobrecargas sin barrera de runtime fallan explícitamente cuando el
plan requiere reemplazos.

La etapa 2 es el **único rollback automático** del manager. Un fallo en esta etapa restaura
íntegramente la instalación anterior, incluido el inventario persistente.

### 3. Etapa 3 — Activación y recuperación, sin rollback de instalación

Solo después del commit de archivos, el runtime aplica el ciclo de vida:

- instalar/actualizar: detener las versiones anteriores en orden inverso y arrancar los módulos
  nuevos en orden jerárquico;
- desinstalar: limpiar el estado runtime del paquete. La desactivación efectiva y la liberación de
  classloaders, registros y recursos ya ocurrieron en la barrera de la etapa 2; la etapa 3 no muta
  archivos ni retira dependencias huérfanas.

Antes del primer `start()` se persiste `ACTIVATION_PENDING` en `runtime/modules.status`. Si el
proceso cae durante la activación, el arranque siguiente vuelve a activar los paquetes instalados
desde `library/status`; no asume que los módulos están activos ni revierte los archivos.

El orden es el orden topológico de dependencias declarado por los paquetes y, dentro de un paquete,
el orden de capacidades `requires`/`provides` de sus módulos. Las dependencias se arrancan antes que
sus consumidores. Los empates se resuelven por nombre para que el orden sea estable. La
desinstalación recorre el orden inverso.

Si falla el arranque de un módulo:

1. Se detienen, en orden inverso, los módulos que ya se habían arrancado en este intento. Esto es
   limpieza del runtime, no rollback de la instalación.
2. No se restauran archivos, `library/status` ni la versión anterior. Los archivos nuevos permanecen
   instalados.
3. El paquete queda `ACTIVATION_FAILED`; el módulo culpable queda `FAILED` y los módulos detenidos
   vuelven a `INSTALLED`. Si la detención de limpieza deja hilos, recursos o registros vivos, se
   marca `RESTART_REQUIRED`.
4. Si la versión anterior ya está en `RESTART_REQUIRED`, no se arranca la nueva versión: el paquete
   permanece en `RESTART_REQUIRED` y la instalación confirmada no se revierte.
5. El resultado incluye la etapa fallida (`RUNTIME`), el `moduleId` y la causa. La activación puede
   reintentarse sin reinstalar.

Estados persistentes de instalación/activación:

| Estado | Significado |
|---|---|
| `INSTALLED` | Archivos e inventario confirmados; activación no iniciada o detenida limpiamente. |
| `ACTIVATION_PENDING` | Activación iniciada y aún no confirmada; el arranque debe reanudarla. |
| `ACTIVE` | Todos los módulos esperados están activos. |
| `ACTIVATION_FAILED` | La instalación está confirmada, pero al menos un módulo no arrancó; se permite reintentar. |
| `RESTART_REQUIRED` | La limpieza del runtime no pudo verificarse; hace falta reiniciar. |

Un módulo puede quedar `FAILED`; al retirar un paquete se elimina su entrada `package:<nombre>` en
vez de persistir `REMOVED`.

**Invariante:** una instalación puede estar correctamente instalada sin estar correctamente
activada. `library/status` registra la instalación; el estado de runtime registra la activación. El
manager no convierte un fallo de activación en un fallo de instalación ni oculta la diferencia con
un rollback destructivo. La etapa 3 solo actualiza estado de runtime; no modifica `library/status`
ni el sistema de archivos.

### 4. Desinstalación: coordinación explícita con el runtime

La desinstalación sigue las mismas tres etapas, con una adaptación obligatoria: no se puede retirar
un JAR que un classloader activo todavía tiene abierto. Por eso la desactivación efectiva se ejecuta
como barrera al **inicio de la etapa 2**, antes de mover archivos, y la etapa 3 solo finaliza y
verifica esa desactivación.

| Operación | Etapa 1 | Etapa 2 | Etapa 3 |
|---|---|---|---|
| `install` | resolver, descargar y verificar | commit de archivos y `status` | arrancar en orden |
| `upgrade` | resolver, descargar y verificar | commit de la versión nueva y puntero | detener anterior y arrancar nueva |
| `uninstall` | validar plan de retirada | detener módulos y retirar archivos/`status` | finalizar estado runtime (sin mutar archivos) |

Si falla la etapa 3 de una desinstalación, los archivos ya retirados y el inventario ya actualizado
no se revierten; se marca `RESTART_REQUIRED` si quedan referencias vivas. La etapa 3 no retira
dependencias huérfanas: cuando `autoRemove` está activo, la etapa 2 las incluye en la misma
transacción. `library/trash` conserva los archivos retirados para el rollback del journal antes del
commit; después del commit solo sirve para recuperación manual, nunca para rollback automático.

### 5. Layout versionado por paquete

```text
manager/library/
├── packages/
│   └── <packageId>/
│       ├── <version>/
│       │   ├── <module>.jar
│       │   └── ...
│       └── <versionAnterior>/
├── dependencies/
│   └── <dependencyId>/
│       └── <version>/
├── status
├── cache/
│   ├── downloads/<sha256>/
│   └── operations/<operationId>.json
├── journal/<operationId>.log
├── backup/<operationId>/
├── trash/<operationId>/
└── tmp/<operationId>/
```

`library/status` relaciona cada paquete con su versión instalada y con los archivos y hashes de esa
versión. No se usan enlaces simbólicos como puntero autoritativo. Una versión anterior permanece en
disco mientras exista una referencia de runtime; no se borra durante el commit de la instalación. Un
fallo de activación no autoriza a borrar la versión anterior, pero tampoco la reactiva
automáticamente.

### 6. Contrato manager-runtime y resultados

La etapa 3 se invoca mediante un contrato post-commit que recibe el plan ya instalado y devuelve un
resultado por módulo. No puede vetar la etapa 2, ordenar el borrado de archivos ni restaurar
versiones anteriores. `PackageUpgradeListener` con `allow()`, `rollback(...)` y `keepBoth(...)` se
retira; `keepBoth` deja de existir como estado de recuperación automática.

`InstallResult` debe distinguir:

- `installed`: el commit de archivos y `library/status` se completaron;
- `activation`: `ACTIVE`, `ACTIVATION_FAILED`, `ACTIVATION_PENDING` o `RESTART_REQUIRED`;
- `failedStage`: `PREPARE`, `COMMIT` o `RUNTIME`;
- `moduleId` y causa cuando el fallo es de runtime.

Un fallo de runtime no puede reportarse como “no instalado”. Un fallo de instalación no puede
reportarse como “módulo fallido”.

### 7. Validaciones de la etapa 1

Un ciclo de dependencias, un proveedor faltante, un checksum inválido, un conflicto de plataforma,
un artefacto fuera de la caché o una dependencia compartida en uso se detectan en la etapa 1. Si no
se puede determinar un orden de arranque estable, la operación falla antes de mutar archivos. La
caché se verifica por SHA-256 antes de reutilizar cualquier artefacto; la limpieza no sigue enlaces
simbólicos y nunca acepta rutas fuera de `library/cache`, `library/tmp`, `library/backup` o
`library/trash`.

**Consecuencias.** La etapa 2 es el único rollback automático. Un fallo de etapa 3 deja una
instalación nueva committed, con arranque detenido o parcial; no se deshace. Los estados
`INSTALLED`, `ACTIVATION_PENDING`, `ACTIVE`, `ACTIVATION_FAILED` y `RESTART_REQUIRED` son
persistentes y no se infieren del código de retorno de un comando. La atomicidad del lote no depende
del número de paquetes. La regla C13 sigue aplicando: ninguna etapa puede asumirse correcta sin
verificarla.

---

## ADR-028 — Etiqueta `<regex>` en plantillas de TextFormatter

**Estado:** Aceptada.

**Decisión.**

1. La sintaxis es `<regex match="PATRÓN">CONTENIDO</regex>`. No se introduce `%regex%`,
   `${regex}` ni otra variable escalar.
2. `match` es un patrón Java (`java.util.regex.Pattern`), obligatorio y no vacío. El patrón no se
   interpreta como MiniMessage; las comillas dobles y los caracteres XML se escapan.
3. `CONTENIDO` es el texto candidato y, a la vez, la plantilla MiniMessage que se renderiza. Puede
   contener placeholders y las etiquetas MiniMessage habituales.
4. La etiqueta se evalúa en `TemplateRenderer` antes del `deserialize` final de MiniMessage. Si el
   patrón coincide con el contenido ya resuelto, el span se sustituye por `CONTENIDO` interpretado
   como MiniMessage. Si no coincide, el span no emite texto.
5. El formato MiniMessage se aplica al texto que satisface el patrón. El patrón no se colorea ni se
   transforma; los grupos de captura no se interpolan automáticamente.
6. No se anidan etiquetas `<regex>`. `<tr>` conserva su tratamiento independiente.
7. El patrón se compila una vez por plantilla y se reutiliza. Un patrón inválido, vacío o fuera de
   límite es error explícito de configuración; no se ignora ni se degrada.
8. Se imponen límites duros y documentados al patrón y al contenido evaluado para acotar el coste de
   backtracking. Límites vigentes: patrón ≤ 512 unidades UTF-16, contenido evaluado ≤ 8192 unidades
   UTF-16 y ≤ 32 spans por plantilla. El límite de contenido se revalida tras resolver placeholders.
9. La etiqueta no ejecuta código, no evalúa SpEL, no consulta la VM, no decide routing, permisos ni
   entrega y no muta el `Message`.

**Consecuencias.** `textformatter` gana una construcción de plantilla, no un lenguaje de políticas.
La VM sigue siendo la única superficie para decisiones ejecutables. Un template inválido falla al
cargarse y no llega a producción.

---

## ADR-029 — Distribución reproducible y frontera de dependencias de terceros

**Estado:** Aceptada. Complementa ADR-026 y ADR-027; enmendada (2026-12-19) en empaquetado del host
por ADR-042. No cambia las tres etapas de
instalación ni la semántica de `ACTIVATION_FAILED`.

**Decisión.**

1. Los JARs de módulo y de host se generan con orden estable y sin reloj de pared. El manifiesto usa
   `Build-Timestamp: 0` salvo que un release fije explícitamente `BUILD_TIMESTAMP` o
   `-PbuildTimestamp`. Los ZIP de módulo usan `preserveFileTimestamps = false` y
   `reproducibleFileOrder = true`.
2. `moduleChecksum` publica un sidecar `.sha256` junto a cada ZIP. `moduleRepository` exige
   `-PrepositoryBaseUrl`, recopila todos los ZIP de módulo y de terceros, y escribe `packages.list`
   y `SHA256SUMS`. Un artefacto publicado es inmutable: un cambio de contenido exige una versión o
   un directorio nuevos.
3. Las librerías de terceros que no cruzan una API neutral se empaquetan como `DEPENDENCY` con sus
   transitivas resueltas. El módulo consumidor las declara en `moduleDependencies`; el manager las
   instala antes y `ModuleClassLoader` las expone desde `library/dependencies`.
4. La versión de un paquete debe ser SemVer, aunque el artefacto Maven no lo sea.
5. Adventure, MiniMessage y el serializador plano permanecen en el host. Un módulo no declara un
   paquete `DEPENDENCY` de Adventure mientras `core-render` exponga esos tipos. Cambiar esta regla
   requiere rediseñar el contrato de renderizado.
6. Los shadow JAR de Spigot y Fabric contienen solo el runtime del host.
   `verifyShadowJarHasNoFeatures` falla `check` si una feature se cuela en el bootstrap. Los
   listeners de plataforma y `sync-bukkit`/`sync-fabric` son paquetes descargables.
7. TLS + SHA-256 detecta corrupción y manipulación de transporte, no prueba autoría. No hay firma de
   paquetes, pinning ni certificados en esta fase; el propietario del repositorio es una autoridad
   de confianza. El aislamiento por classloader/capabilities no es un sandbox contra código JVM
   hostil.

**Consecuencias.** Los paquetes de terceros son más grandes y pueden contener transitivas
duplicadas; los módulos deben declarar lo que usan y el manager no infiere imports.
`thirdPartyPackages` y `moduleRepository` requieren red para resolver Maven Central; un build
offline solo funciona con caché poblada. La reproducibilidad se verifica con dos builds y
comparación de hashes; `SHA256SUMS` se verifica con `sha256sum -c`.

---

## ADR-030 — Presets por comando y recarga de módulos activos

**Estado:** Aceptada.

**Decisión.**

1. `suite-runtime` registra `presets list` y `presets apply <preset>` como comandos built-in con el
   permiso `textformatter.suite.admin`. El comando resuelve `PresetService` desde el
   `ServiceRegistry`; si el paquete no está activo responde explícitamente y no inventa catálogo.
2. `FilePresetTarget` escribe la configuración del host en `config/suite/` y la de cada módulo en
   `config/<module>/`. El directorio base sigue siendo el data folder del adaptador.
3. Tras persistir un preset, el callback ejecuta `SuiteRuntime.reloadActiveModules()`: cierra el
   pipeline, detiene los módulos activos en orden inverso, los reactiva en el orden de activación y
   reconstruye el pipeline. No se recarga el conjunto instalado ni se activan módulos inactivos.
4. Si un módulo no se libera limpiamente, la recarga se detiene, el comando informa el módulo y su
   causa, y el estado queda `RESTART_REQUIRED`. No se restaura una versión anterior ni se simula
   éxito.
5. Un preset desconocido devuelve `false` sin escribir ni recargar. Los errores de escritura o de
   recarga se reportan al ejecutor del comando.
6. La ruta canónica de módulos es `config/<module>/`, por ejemplo `config/chattranslator/config.yml`.
   Las rutas `config/manager/<module>/` y `manager/config/<module>/` son incorrectas: no son layouts
   legacy, no son versiones superiores y no se aceptan como fallback. Cualquier archivo en esas
   rutas se ignora: no se migra ni se elimina automáticamente. Nunca se sobrescribe una
   configuración existente.

**Consecuencias.** Aplicar un preset es una operación de ciclo de vida completo: puede ser más
lenta que una escritura de archivos, pero deja archivos y servicios coherentes. La recarga depende
de que los módulos liberen recursos; un módulo que no lo hace exige reinicio. `FilePresetTarget`
conoce el layout canónico del runtime; un cambio de layout requiere actualizar el target y sus
tests.

---

## ADR-031 — Contrato de política iFlow v3 para la paridad VM/Wasm

**Estado:** Aceptada. El estado de implementación y la paridad pendiente entre motores se rastrean
en `PLAN.md`.

**Decisión.** Se ratifican las siguientes reglas para el contrato de política v3:

| ID | Decisión |
|---|---|
| `IFLOW-MAN-D01` | Default deny: si la política no llama a `DELIVER`, no se entrega. |
| `IFLOW-MAN-D02` | `SET_CHANNEL` es la única mutación de canal; valida existencia y permisos, sin fallback silencioso. Si cambia destinatarios, se resuelve en una segunda fase de routing sin reentrega recursiva. |
| `IFLOW-MAN-D03` | Se eliminan `REDIRECT` y `CHANNEL_REDIRECT` como targets. La consola es un canal/actor (`Channel.CONSOLE`, `actors.console()`) y el cambio de canal se hace con `SET_CHANNEL`. |
| `IFLOW-MAN-D04` | `PolicyTarget` se reduce a `DELIVER`, `CANCEL_EVENT` y `ERROR`. `DROP` no es target porque no llamar a `DELIVER` ya es drop; `LOG` pasa a pantalla/auditoría. |
| `IFLOW-MAN-D05` | `CANCEL_EVENT` vuelve al adaptador de plataforma y es distinto de cancelar el mensaje. |
| `Q26` | Read-your-writes: las lecturas de propiedades dentro de la misma ejecución ven el overlay provisional del journal; el commit sigue siendo todo o nada. |
| `Q35` / `IFLOW-MAN-42` | Destino: `Message.langTarget` > `Channel.langTarget` > `Actor.language` > `defaultLanguage`. Origen: `Message.langSource` > `Channel.langSource` > detección automática > `defaultLanguage`. |
| `IFLOW-MAN-31` | Se retiran `PROP_PROCESSED`, `PROP_SOUNDS` y `PROP_ACTOR_WORLD` del baseline v3. `PROP_TRANSLATE` se implementa como booleano `true`/`false` validado. |
| `Q36` / `IFLOW-MAN-43` | `Formats` produce N mensajes separados, uno por `texts[i]`/`formats[i]`, en orden. `%content%` es el contenido original en cada uno; rate limit y permisos se evalúan por entrega. |
| `Q38` / `IFLOW-MAN-44` | El render usa el recipient original. Tras un cambio de destino, el destinatario final reutiliza el componente ya renderizado; no impone su idioma ni sus placeholders. |
| `Q37` / `IFLOW-MAN-45` | Se elimina `Direction.channel`; el canal se toma solo de `Message.channel`. |
| ABI | Entrada/salida TLV, con ausencia explícita distinta de cadena vacía y UTF-8 sin truncar. |
| Decisiones | Una sola decisión de routing por ejecución; una segunda produce `DECISION_CONFLICT` y no se entrega. |

D41 y D43 siguen vigentes: la decisión es explícita y tipada, y el journal cubre solo el write set
del mensaje, no el estado de la máquina, el tiempo, la cola ni la entrega.

**Consecuencias.** La entrega deja de depender de un silencio implícito. `SET_CHANNEL` centraliza la
mutación de canal y elimina la reentrega recursiva de `REDIRECT`. `PolicyTarget` y el validador
pierden estados muertos. Read-your-writes permite escribir y volver a leer en la misma ejecución sin
introducir un segundo modelo de estado. La precedencia de idioma deja de ser implícita. TLV evita
truncamientos UTF-8 y distingue ausencia de cadena vacía. N entregas separadas respetan el contrato
de `Formats` y permiten formato, permisos y rate limit por mensaje. Rompe políticas v2 que dependían
de entrega implícita, `REDIRECT`, `processed` o `LOG`.

---

## ADR-032 — Hub `iflow` para seleccionar backend

**Estado:** Aceptada.

**Decisión.**

1. Se añade el paquete `iflow` como **hub**. Publica `IflowHub` y `Router`, y es el único punto que
   elige el backend activo.
2. Los motores publican `IflowBackend` (`name()`, `router()`, `isAvailable()`). No publican la
   selección ni conocen al hub.
3. La configuración canónica del hub es `config/iflow/config.yml`:
   `engine: iflow-firewall | iflow-16 | iflow-32 | iflow-wasm` y
   `fallback-on-unavailable: true|false`. Solo se aceptan los nombres canónicos; no hay alias cortos
   ni `default-backend` en este archivo. Las rutas `config/manager/iflow/config.yml` y
   `manager/config/iflow/config.yml` son incorrectas y no se aceptan como fallback.
4. El valor por defecto es `iflow-firewall`. Si el backend configurado no está disponible y
   `fallback-on-unavailable` es `true`, el hub usa el primer backend disponible según la prioridad
   explícita `iflow-firewall` → `iflow-16`/`iflow-32` → `iflow-wasm`, independiente del orden de
   activación de los módulos. **Nunca hay fallback entre `iflow-16` e `iflow-32`**: son semánticas
   distintas y el engine debe elegirse explícitamente. Si no hay ninguno, `IflowHub.router()` devuelve
   `null` y el runtime deja el pipeline
   sin motor; las llamadas directas al hub fallan cerradas con `REJECT`. El orden se fija con un
   test de aceptación; no se deduce del orden de registro del `ServiceRegistry`.
5. `IflowHub` extiende `Router`. `SuiteRuntime` exige `IflowHub`: un motor no puede sustituirlo
   publicando un `Router` suelto.
6. Los motores pueden coexistir instalados; el hub activa uno solo. La regla histórica de
   exclusividad de paquetes queda sustituida por la selección del hub para el runtime.
7. `HostConfig.Engine` e `iflow.engine.kind` fueron eliminados por ADR-034. El hub lee únicamente
   su propio `config/iflow/config.yml`.

**Consecuencias.** El host deja de importar motores concretos y solo consume `Router`/`IflowHub`.
Instalar varios motores ya no es un error de classpath; el hub elige uno y los demás quedan
inactivos para el routing. Un backend puede existir pero no estar disponible; el hub puede aplicar
fallback. El hub no crea ni cierra motores: cada motor conserva la propiedad de sus recursos.
Cambiar la selección en caliente requiere que el hub refresque; los eventos
`ModuleActivatedEvent`/`ModuleDeactivatedEvent` ya lo hacen.

---

## ADR-033 — Router Wasm, SHA-256 del artefacto y hot-reload

**Estado:** Aceptada.

**Decisión.**

1. `WasmPolicyRouter` implementa `Router` y es el backend que publica `iflow-wasm`. Traduce
   `PolicyOutcome` a `RouteOutcome`: `DELIVER → LOG`, `CANCEL_EVENT → DROP`, `ERROR → REJECT`. El
   mensaje transformado del journal se devuelve en el outcome.
2. La política se lee de `<data>/config/iflow-wasm/policy.wasm`. El SHA-256 es **obligatorio** y se
   toma de `policy.sha256` o `policy.wasm.sha256`; si falta o no coincide, el backend queda no
   disponible y falla cerrado. No se evalúa un artefacto sin hash.
3. El hash del `.wasm` es adicional al hash del paquete. El manager sigue verificando el ZIP/JAR
   contra el manifiesto y `SHA256SUMS`; el sidecar de la política cubre el archivo mutable de
   configuración. No se duplica el hash del paquete en el sidecar ni se introduce una firma de autor
   que el modelo de confianza actual no exige.
4. `WasmPolicyRouter` observa el directorio con `WatchService` y recarga con debounce de 100 ms al
   cambiar `policy.wasm` o cualquiera de los sidecars. La recarga también es invocable con
   `reload()`.
5. Un artefacto nuevo inválido desactiva el backend hasta que se corrija. No se conserva
   silenciosamente la política anterior: la recarga es fail-closed.
6. `iflow-wasm` publica `IflowBackend` con nombre `iflow-wasm`; `isAvailable()` refleja si hay una
   política verificada y validada. El hub `iflow` puede aplicar `fallback-on-unavailable`.
7. El router aplica las políticas de envío/recepción del canal y el rate limit de emisión, igual que
   `iflow-16`, `iflow-32` e `iflow-firewall`.

**Consecuencias.** Un `.wasm` sin sidecar no se ejecuta; el hub puede seguir con otro backend. El
operador debe actualizar el sidecar al cambiar la política. El watcher es un hilo daemon por router y
se cierra con el módulo. La integridad del paquete y la del artefacto de política son
responsabilidades separadas y documentadas.

---

## ADR-034 — Régimen pre-1.0: versión base 1.0, rolling release y purga de compatibilidad

**Estado:** Aceptada. La implementación de la purga y el reseteo de versiones se rastrea en
`PLAN.md`. Esta ADR sustituye cualquier política anterior de retrocompatibilidad, versiones
ficticias o validación exclusivamente automatizada.

**Contexto.** TextFormatter Suite sigue en fase de diseño fundacional. No existe una versión
estable, no hay producción y no hay una promesa de compatibilidad que sostener. El repositorio
arrastraba números `2.x`/`3.x`, aliases legacy, lectores de rutas antiguas, módulos *deprecated* y
textos que presentaban como “production-ready” algo que aún no había cerrado su integración. Esa
ficción de estabilidad fija decisiones antes de que la arquitectura esté terminada y añade carga
mental a cada refactor.

La versión `1.0.0` debe ser un hito real, no un número de build. Hasta alcanzarlo, el proyecto opera
en régimen de *rolling release*: los *breaking changes* están permitidos y son deseables para limpiar
la deuda técnica.

**Decisión.**

1. **Una sola base de versión.** Todos los módulos, componentes, contratos, artefactos y esquemas de
   configuración se alinean a `1.0`: artefactos Maven/Gradle `1.0.0`; contratos `*-api` y
   capabilities `1.0.0`; configuración YAML `config-version: 1.0`. Un sufijo de build no cambia la
   base funcional. No se usan `2.x`, `3.x` ni superiores como promesa de compatibilidad.
2. **Sin retrocompatibilidad pre-1.0.** Se eliminan los adaptadores, aliases, shims, dobles
   lectores, rutas legacy y ramas de compatibilidad que existan solo para no romper instalaciones
   anteriores. Los módulos legacy independientes (`iflow-firewall`, `CoreTranslator`) no son shims:
   se mantienen como implementaciones alternativas bajo C6. Un cambio incompatible se aplica en el
   mismo cambio que actualiza a todos sus consumidores; no hay ciclo de deprecación ni periodo de
   convivencia.
3. **Contrato base `1.0.0`.** La resolución de dependencias acepta contratos en el intervalo cerrado
   `[1.0.0, host]`: el mínimo es `1.0.0` y el máximo es la versión de contrato que expone el host.
   Rechaza cualquier contrato inferior a `1.0.0` y cualquiera superior al host. Las versiones son
   SemVer completas (`mayor.menor.parche`); no se aceptan formas abreviadas como `1.5` o `2.5`. Un
   módulo `1.0.0` funciona sobre un host `2.1.0`; un módulo `2.1.1` se rechaza hasta que el host
   suba su contrato. No se declaran rangos que prometan compatibilidad con versiones ficticias ni se
   degrada un mismatch mediante un adaptador.
4. **Configuración sin migración silenciosa.** Todos los `.yml` declaran `config-version: 1.0` en la
   raíz, preferentemente al final. Aplica a defaults, configuración instalada y configuración
   generada; no aplica a `plugin.yml`, que es formato propio de Bukkit. Si falta o no coincide, el
   parser falla con un error explícito. Si el esquema cambia, se reescribe la configuración en el
   mismo cambio; no se añaden lectores que acepten el esquema viejo como fallback. Una ruta o un
   formato no canónico se ignora o se rechaza con un mensaje explícito, nunca se convierte en
   runtime.
5. **Purga inmediata.** La primera tarea del PLAN es inventariar y eliminar el código de
   compatibilidad: `iflow.engine.kind`, `base-name` (si queda alguno), rutas planas de la raíz de
   `config/` (`config/config.yml`, `config/channels/`, `config/translators/`, `config/sync/`,
   `config/rules.yml`, `config/inworld.yml`), dobles lectores, aliases de motores y cualquier capa
   de compatibilidad dentro de features o contratos. Los `config/<module>/config.yml` canónicos se
   conservan. El inventario de versiones `2.x`/`3.x` se corrige a `1.0.0` o se elimina si ya no
   representa una capacidad vigente. `CoreTranslator` no se elimina: se restaura como módulo legacy
   independiente (ADR-035).
6. **E2E real después de `1.0.0`.** `1.0.0` es la etiqueta de release de la base integrada. Una vez
   publicada, comienza el betatesting/E2E en servidores reales Spigot/Paper, Fabric y proxies
   Velocity. Los tests automatizados siguen siendo obligatorios y no se sustituyen por una prueba
   manual. E2E significa probar manualmente todas las features de la suite en un servidor real, no
   un smoke test de carga. Una plataforma no probada se declara **desconocida**, no aprobada. Los
   fallos del beta se corrigen en la línea beta, no en la 1.0; no se declara estabilidad ni
   producción hasta cerrar ese ciclo.
7. **Hito `1.0.0` y estabilidad `1.0`.** La etiqueta de release `1.0.0` se alcanza cuando la suite
   completa, la integración de todos los módulos y todas las features estén terminadas, no queden
   hallazgos P0/P1 abiertos y el gate completo esté verde. La versión estable `1.0` se declara
   después, cuando el proyecto completo demuestra ser estable, está consolidado y no tiene errores
   críticos de diseño. «Versión oficial» significa públicamente descargable; una release puede ser
   oficial y seguir en beta.
8. **`AUDITORIA.md` efímera.** El archivo contiene solo la auditoría vigente. Cuando todos sus bugs
   estén corregidos con tests de validación, se reemplaza por completo para el siguiente ciclo. El
   historial de auditorías vive exclusivamente en Git. El archivo no se modifica para dejar notas de
   metodología: su ciclo se declara aquí y se menciona desde `PLAN.md`. El estado operativo de la
   auditoría se mantiene en el PLAN.

**Consecuencias.** Los cambios incompatibles dejan de ser excepcionales: son el modo normal de
trabajo hasta la 1.0 estable. Cada cambio debe actualizar módulos, contratos, configuración, tests y
documentación en la misma unidad de trabajo. Las instalaciones que conserven rutas o formatos
antiguos no se migran en runtime. El E2E real añade tiempo y requiere entornos de prueba; a cambio,
la estabilidad y la producción no se declaran sobre una integración no verificada. La documentación
debe hablar de una sola base `1.0`, una base mínima de contrato `1.0.0` y un solo camino vigente por
contrato; los módulos legacy independientes se declaran como tales.

---

## ADR-035 — CoreTranslator como módulo legacy independiente

**Estado:** Aceptada (2026-11-04). El módulo vive en `src/coretranslator`.

**Contexto.** `CoreTranslator` proviene del proyecto anterior ChatTranslator y se conserva por su
utilidad como feature. No es una capa de compatibilidad dentro de otro módulo ni un shim: es una
implementación legacy independiente. La regla de no retrocompatibilidad se refiere a features y
contratos, no a la pluralidad de módulos; para módulos rige C6. El módulo llamado `src/coretranslator`
en `7dd164a4^` no era el CoreTranslator funcional: era un `LegacyBridge` que convertía
`common.legacy.ChatMessage` al `Message` actual. El CoreTranslator real es la expansión
PlaceholderAPI `me.majhrs16.cot.CoreTranslator`, que expone los placeholders `%cot_*`.

**Decisión.**

1. No restaurar el `LegacyBridge` de `7dd164a4^` ni recuperar `suite-common-legacy`: no aportan una
   feature, solo tipos de compatibilidad para el puente eliminado.
2. Restaurar la feature real desde el proyecto ChatTranslator: una expansión PlaceholderAPI con
   identificador `cot`, adaptada a los contratos actuales (`Actor`, `Message`, `TranslationService`,
   `MessageDispatch`, `UserLanguageStore`, `SyncBus`).
3. Mantenerla como módulo *deprecated*, independiente y mantenido. Es exclusivo de Bukkit porque
   PlaceholderAPI es un plugin Bukkit; puede importar Bukkit/Spigot/Paper y fija Java 21 por la API
   de Paper 1.21.4.
4. No se usa como puente interno ni como fallback de otros módulos. Los consumidores nuevos usan el
   contrato vigente. El módulo se declara `Platform: spigot` y no se instala en Fabric/Velocity.
5. Alinear versión, contrato y capability a `1.0.0`; el requisito es `chattranslator >= 1.0.0`.
6. Alcance restaurado: `translate`, `lang`, `set`/`get`, `new`, `send`, `broadcast`, `clone` y
   `sendDiscord`. No se restaura `var` (SpEL): el modelo actual es inmutable y exponer SpEL
   arbitrario en un placeholder reintroduce un agujero de seguridad. La lista explícita de canales
   de `sendDiscord` se acepta por compatibilidad, pero el `SyncBus` actual enruta a su sink
   configurado.
7. Añadir tests neutrales de gramática, contrato de módulo y adaptador PAPI. La prueba real en
   servidor Bukkit/Paper con PlaceholderAPI pertenece al E2E posterior a `1.0.0`.

**Consecuencias.** `suite-common-legacy` y el `LegacyBridge` siguen eliminados; no hay doble lector
ni adaptador interno. `CoreTranslator` es una expansión PAPI, no un motor de traducción ni un puente
de mensajes. Si PlaceholderAPI no está instalado, el módulo lo registra en el log y no expone
placeholders. `%cot_translate%` resuelve de forma síncrona porque PAPI exige un valor inmediato; se
apoya en la caché de `TranslationService`. `send`/`broadcast`/`clone` operan sobre mensajes creados
por `cot_new`/`cot_clone`; no capturan el historial del chat vivo. `CoreTranslator` no se elimina en
la purga P0.4; se mantiene como feature legacy.

---

## ADR-036 — Pipeline secuencial configurable, features opcionales, acciones sync y salidas sincronizadas por mensaje

**Estado:** Aceptada (2026-11-06). Enmendada (2026-12-19): ingreso sync genérico en ADR-045. Enmienda ADR-019, ADR-024, ADR-025, ADR-032, ADR-008 y ADR-003
en los puntos que se indican; adopta ADR-031 en la semántica de routing (§16 regula la exposición de
`SET_CHANNEL` como acción agnóstica sin alterar D01–D05). §17 añade la selección de backend por
mensaje y enmienda ADR-032/ADR-035 solo en esa selección: el default y el fallback del hub y de la
fachada de traducción se conservan. La implementación y su estado se rastrean en `PLAN.md`.

**Contexto.** El diseño declara que todo feature es un paquete opcional, pero el composition root
decide lo contrario en tiempo de ejecución. `SuiteRuntime.rebuildPipeline()` exige ocho servicios
concretos (`ChannelRegistry`, `TranslationService`, `IflowHub`/`Router`, `MessageComponentRenderer`,
`MessageRenderer`, `ChatDelivery`, `ActorDirectory` y `PermissionChecker`) y, si falta uno, deja el
pipeline «unavailable» (`SuiteRuntime.java:203-211, 245-253`). Es `TF-001`: la suite no arranca
funcional sin `textformatter`, sin `chattranslator` o sin un motor iFlow. Además, el orden de
procesamiento está cableado en `SuiteHost.deliver()` y `MessageDispatcher.dispatch()`; el catálogo de
canales pertenece a `textformatter`; y los descriptores convierten features en requisitos de otras
features (`channel-api`, `chattranslator`).

El usuario ha fijado el criterio que gobierna esta decisión: **si falta iFlow, el pipeline no se
bloquea; continúa con la siguiente etapa**. La ausencia de una etapa es un hecho explícito y
trazable, no un fallo del pipeline.

**Decisión.** El pipeline es una lista ordenada `pipeline` en `config/suite/config.yml`;
`workflow` no es alias. Las features son opcionales: el núcleo arranca sin ellas y una etapa
ausente se registra `SKIPPED` y no bloquea. El orden base es `route` → `format` → `sync`; la
traducción de `<tr>` vive dentro de `format`; `sync` es terminal. `route` usa `SET_CHANNEL` como
única mutación de canal; no hay `REDIRECT` ni `CHANNEL_REDIRECT`. `outputs` usa el namespace
`sync`, con precedencia mensaje → configuración → default del módulo. La superficie sync expone el
LCM y acciones nativas con concesión por SHA-256. `SuiteHost` y `MessageDispatcher` se sustituyen
por `PipelineEngine` + `RecipientResolver` + `DeliveryExecutor`.

**Detalle normativo.** Las secciones §1–§17, los criterios de aceptación y tests y la tabla de
migración de descriptores viven en `docs/prompts/diseno/pipeline-sync-v1.md`. Ese documento es el
detalle vinculante de este ADR; las referencias `ADR-036 §N` se resuelven en su sección §N. Si hay
contradicción, prevalece este ADR.

### Resumen de decisiones del contrato

| # | Pregunta | Decisión |
|---|---|---|
| 1 | ¿`pipeline` o `workflow`? | `pipeline`. `workflow` no es alias. |
| 2 | ¿Dónde vive el catálogo de canales? | Contratos en `core-api`; carga y propiedad en `textformatter`; el `PipelineContext` lo expone de forma opcional en solo lectura. |
| 3 | ¿`moduleId` o `stageId`? ¿Varias etapas por módulo? | `stageId`. Un módulo puede publicar varias; dos no pueden publicar el mismo id. |
| 4 | ¿Traducción como etapa? | No: la traducción de plantillas vive en `format` mediante `<tr>` y `TranslationService`; no hay etapa `translate` ni entrada en `pipeline`. |
| 5 | ¿Etapa ausente: error o `SKIPPED`? ¿Lista por defecto? | `SKIPPED` y continúa. La lista base la instala `DefaultConfigInstaller`; falta de clave en un archivo existente es `INVALID`. Lista vacía es `NO_PIPELINE`. |
| 6 | ¿Syncs como etapa? | Una etapa terminal `sync` (`MESSAGE_POST`); los sinks no son etapas. La superficie de acciones se define en §16. |
| 7 | ¿Sustituye o envuelve a `SuiteHost`/`MessageDispatcher`? | Sustituye. `PipelineEngine` + `RecipientResolver` + `DeliveryExecutor`. |
| 8 | `SET_CHANNEL` y segunda fase | Segunda pasada de routing solo para afectados, sin reentrega recursiva; segunda mutación → `DECISION_CONFLICT`. |
| 9 | Cambio en caliente | `APPLIED` con swap atómico, `FAILED` conservando el plan anterior, `RESTART_REQUIRED` si no se puede drenar. |
| 10 | Traza para `tester` | `PipelineTrace`/`StageTrace` con estado, fase, destinatario y duración; búfer de 256 y acceso por `TestProbe`. |
| 11 | ¿Todo mensaje o solo chat? | Todo `Message`; la captura y `CANCEL_EVENT` son del adaptador. |
| 12 | ¿Backend sin fachada? | Sí, instalable e inerte; la fachada es el único punto de uso y descubre proveedores. |
| 13 | ¿Cómo se elige el backend de cada etapa por mensaje? | `outputs` en el `Message`; si falta, `config/suite/config.yml`; si tampoco, el default del módulo. §17. |
| 14 | ¿`sync-bus` publica la etapa terminal `sync`? | Sí: es el hub de fan-out y pasa a seleccionar por mensaje; no se añade un módulo nuevo. §17. |

### Consecuencias

- El pipeline deja de ser un grafo implícito de servicios obligatorios y pasa a ser una lista
  explícita de etapas opcionales con trazabilidad por unidad.
- Instalar o quitar una feature cambia el procesamiento sin bloquear el arranque ni el resto de
  etapas.
- `SuiteRuntime` deja de conocer `SuiteHost`, `MessageDispatcher`, `IflowHub` y los tipos concretos
  del render; solo conoce contratos neutrales y el plan.
- El catálogo de canales sigue perteneciendo a `textformatter` y la fachada de traducción a
  `chattranslator`; lo que cambia es que su consumo deja de ser un requisito de activación.
  `textformatter` se convierte además en publicador de la etapa `format`; `chattranslator` permanece
  como servicio opcional y no publica etapa, porque `<tr>` se resuelve dentro de `format`.
- La recarga en caliente gana un estado verificable (`APPLIED`/`FAILED`/`RESTART_REQUIRED`) y deja de
  tener la carrera de `TF-010` en el rebuild.
- Cada backend sync publica su superficie nativa como datos; la suite oficial sigue usando solo el
  LCM y los terceros pueden construir bots completos de Discord/Telegram con concesiones explícitas.
- El mensaje deja de tener un único backend global por etapa: `outputs` selecciona los backends de
  `route`, `format` y `sync` por unidad con el namespace `sync`, con default de suite y default de módulo.
- El fan-out de `sync` puede ser selectivo y paralelo sin perder el orden de dispatch ni la traza.
- El cambio es incompatible: descriptores, configuración, esquema, presets, instalador, tests y
  documentación se actualizan en la misma unidad de trabajo. No hay periodo de convivencia.

### Lo que este ADR no promete

- No promete que un pipeline vacío entregue mensajes: `NO_PIPELINE` es un estado explícito, no un
  fallback.
- No promete que las etapas sean puras ni sin estado; solo que el motor no impone su orden fuera de
  la lista.
- No convierte `sync` en entrega garantizada: el fan-out sigue siendo best-effort y no hay
  reintentos nuevos.
- No sustituye el E2E real ni declara estable la integración; eso sigue en ADR-034.
- No autoriza por sí mismo cambios en `docs/prompts/`: `storage.md` y el esquema requieren
  autorización explícita.

---

## ADR-037 — Contrato de máquina, ISA y ABI `HOST` v3 de `iflow-32`

**Estado:** Aceptada y congelada (2026-11-14). **Enmendada el 2026-11-16:** `iflow-32`
es multinúcleo intra-VM; se añaden §1.9, §6.1 y §7.12, y se corrigen §4 (extensión atómica),
§5.8/§5.9 (IPI y dispositivos), §6.4, §10 y §12. **Enmendada el 2026-11-24:** se añade §6.2
(bus de eventos formales en userspace) y se deroga §6.7/§9.4 en la propiedad lógica de la cola:
el kernel conserva la captura IRQ, la cola de ingreso y `MIDENT`; el despacho lógico vive en
userspace. **Enmendada el 2026-11-25:** §6.2.3 fija el despachador secuencial y el mapa dinámico de
V4-3a.1 (`PIDENT` de 32 bits, capacidad derivada de la RAM/tablas/TOC). **Enmendada el
2026-11-26:** se añade §6.2.4 con los trabajadores de bus y el paralelismo entre eventos.
**Enmendada el 2026-12-17:** se añade §4.1 con la extensión atómica de 64 bits (`LR.D`,
`SC.D`, `AMO*.D`).
**Alcance (ADR-038, 2026-11-15):** este contrato rige el motor `iflow-32`; no prohíbe la línea
separada `iflow-16`, que se rige por ADR-038 y conserva **un único vCPU por diseño**.

**Contexto.** `src/iflow-16` implementa hoy la máquina v2 de 16 bits y 64 KB, con fuel por
ejecución, un `.flow` ejecutable y un ABI `HOST` basado en registros. La especificación v3
(`docs/prompts/diseno/iflow-cpu-implement.md`, §8) exige una máquina de 32 bits, ROM con BIOS,
bootloader y kernel, MMU paginada, IRQ, tiempo virtual, persistencia entre mensajes y un ABI de
servicios acotado. Las preguntas 1–25 y 27–34 de §8.8 seguían abiertas. Este ADR las resuelve y fija
el contrato que V2–V5 deben implementar.

**Decisión.** Se sustituye la línea v2 por una única máquina v3 **dentro del motor `iflow-32`**. No
hay convivencia de ISAs, lectores dobles, migración en runtime ni adaptadores de compatibilidad en
ese motor. Un `.flow` v2 se rechaza con un error explícito de formato; el ensamblador y el
compilador v3 generan únicamente ROM v3. La línea `iflow-16` es un motor separado (ADR-038), no un
modo de compatibilidad de `iflow-32`.

**Contrato.** `iflow-32` es una única máquina de 32 bits con ISA `.flow` v3 y ABI `HOST` v3; no
conserva v2, lectores dobles ni migración en runtime. Little-endian único; dieciséis GPR; modos
`S`/`U`; MMU de dos niveles de 4 KiB; MMIO antes de la MMU; timer, IRQ y reloj virtual;
`CORE_COUNT` configurable de 1 a 64; scheduler en el kernel guest; sin fuel, con quantum y
watchdog de host; ABI TLV; ROM v3 con cabecera de 80 B, TOC de 64 B y subcabecera `PRG3`; arranque
BIOS → BOOT → KERNEL → procesos limitados por la RAM, con el bus en `PIDENT 0` y políticas en
`PIDENT 1..0xFFFFFFFE`.

**Detalle normativo.** Las secciones §1–§10.1 (modelo, ISA, MMU/MMIO, tiempo/scheduler,
multinúcleo, ABI, ROM, arranque, límites y cierre de §8.8) y los criterios de validación §13 viven
en `docs/prompts/diseno/iflow-32-contract.md`. Ese documento es el detalle vinculante de este ADR;
las referencias `ADR-037 §N` se resuelven en su sección §N. Si hay contradicción, prevalece este
ADR. La enmienda §6.2 se detalla en `docs/prompts/diseno/iflow-32-dispatch-event.md`; sus
apartados 1–5 son vinculantes para el bus y derogan §6.7/§9.4 del contrato en lo relativo al
despacho lógico. §6.2.1 fija el layout y el ABI de V4-1 y prevalece sobre el documento delegado si
hay conflicto.

### 6.2. Bus de eventos formales en userspace (enmienda 2026-11-24)

**Frontera.** El kernel captura la IRQ o entrada cruda del host, la normaliza y publica un
descriptor en una cola de ingreso cruda. El kernel no enruta eventos lógicos, no expone la
mecánica de IRQ y no permite que varios procesos compitan por el registro de interrupción.
Conserva la cola de mensajes del host y la asignación de `MIDENT` de §6.7/§9.4. El bus formal
mantiene su propia cola de eventos, la tabla de suscripciones, el orden `(runlevel, reg_order)` y
el traspaso de estado en userspace. El host no interpreta reglas del bus.

**Proceso del bus.** El bus es un `PROGRAM` dedicado, primero en la TOC, con `PIDENT = 0`, sin
acceso `HOST` y sin capacidades de política. `PIDENT` es un contador de 32 bits: las políticas
reciben `PIDENT 1..0xFFFFFFFE` y `0xFFFFFFFF` es inválido. No hay un tope fijo de 64 programas ni de
63 políticas: el número real lo limitan la RAM física, las tablas de páginas, la tabla de
suscripciones, el TOC v3 (hasta 65535 entradas, es decir, hasta 65532 `PROGRAM`) y el espacio de
direcciones de 32 bits. El bus posee su cola, tabla y
pila; el kernel le entrega descriptores, transporta las peticiones de suscripción y activa a cada
suscriptor con `ECALL`/`ERET`. Esta enmienda sustituye §9.3/§9.4 en el límite de programas y en la
identidad del bus. Cualquier llamada `HOST` desde `PIDENT 0` se deniega.

**Evento.** Todo evento es tipado y tiene ciclo de vida. La cabecera mínima es `event_type`
(`u16`), `cancelled` (`u32` atómico alineado, `0`/`1`, operado con `AMO*`), metadatos y payload.
`EVENT_ANY = 0xFFFF`. El layout exacto y el ABI quedan fijados en §6.2.1; la cola de ingreso se
fija en V4-2. El evento conserva un único `MIDENT` y una única unidad de journal: todos los
suscriptores de la cadena operan sobre esa unidad y nunca abren otra.

**Suscripción.** Cada proceso registra su `PIDENT`, `event_type`, `runlevel` y `reg_order`
(`u32` monotónico sin wrap). El alta y la baja usan exclusivamente `ECALL BUS_REGISTER` y
`ECALL BUS_UNREGISTER`: el kernel transporta la petición, el bus valida, asigna `reg_order` y
responde. Un programa nunca escribe la tabla directamente. Se invoca solo al tipo exacto o a
`EVENT_ANY`; el filtrado fino es del suscriptor. Los runlevels canónicos son `EARLY = 0`,
`NORMAL = 1`, `LATE = 2` y `MONITOR = 3`; `LOWEST` y `HIGH` no son alias válidos. El orden es
`(runlevel, reg_order)`. La tabla se congela por evento: altas y bajas confirmadas aplican al
siguiente, nunca al que ya empezó. Una suscripción exacta y una `EVENT_ANY` del mismo `PIDENT` que
puedan coincidir en el mismo evento son un conflicto de registro y se rechazan; no hay doble
invocación. Agotar `reg_order` falla explícitamente. `BUS_REGISTER` devuelve `reg_order` en `R1`
con `R0 = 0`; un rechazo devuelve solo el estado en `R0`. `BUS_ACTIVATE` es la única vía por la que
el bus cede la CPU a un suscriptor y el kernel vuelve al bus tras el `ECALL` de salida. Los
números de servicio, el estado de retorno y el layout de petición/respuesta quedan fijados en
§6.2.1.

#### 6.2.1. Layout y ABI de V4-1 (cerrado 2026-11-24)

**Marco de evento.** El evento vive en un marco de hasta 64 KiB, alineado a 16 bytes. Los campos
numéricos son little-endian. Estos límites amplían §10 del contrato: `EVENT_FRAME_MAX = 64 KiB`; la
tabla de suscripciones no tiene un máximo contractual de 256: su capacidad la fija el heap
reservado del bus y un registro sin entrada devuelve `FULL`. No se mantiene una copia alternativa.

| Offset | Campo | Tipo | Regla |
|---:|---|---|---|
| `0x00` | `event_type` | `u16` | `1 = MSG_RECEIVED`; `0` está reservado; `0xFFFF` es `EVENT_ANY` y no es un tipo de evento válido. |
| `0x02` | `header_size` | `u16` | Exactamente 32. |
| `0x04` | `cancelled` | `u32` | Atómico alineado; solo `0` o `1`; único campo mutable de la cabecera. |
| `0x08` | `mident` | `u32` | Unidad de mensaje compartida por toda la cadena. |
| `0x0C` | `event_seq` | `u32` | Secuencia global monotónica; sin wrap; agotarla es error explícito. |
| `0x10` | `metadata_offset` | `u32` | Relativo al marco; `0` si `metadata_len = 0`. |
| `0x14` | `metadata_len` | `u32` | Longitud en bytes. |
| `0x18` | `payload_offset` | `u32` | Relativo al marco; `0` si `payload_len = 0`. |
| `0x1C` | `payload_len` | `u32` | Longitud en bytes. |

Los offsets no vacíos son `>= 32`, múltiplos de 4, no se solapan y el marco completo no supera
64 KiB. Un marco malformado se rechaza; no se trunca. El bus publica la cabecera y los suscriptores
solo mutan `cancelled`, el payload y los metadatos.

**Entrada de suscripción.** La tabla es un array de 16 bytes por entrada, con capacidad dinámica;
no tiene un máximo contractual de 256.

| Offset | Campo | Tipo | Regla |
|---:|---|---|---|
| `0x00` | `pid` | `u32` | `1..0xFFFFFFFE`; `0` es el bus y no se suscribe; `0xFFFFFFFF` es inválido. |
| `0x04` | `event_type` | `u16` | Tipo exacto o `EVENT_ANY` (`0xFFFF`). |
| `0x06` | `runlevel` | `u8` | `EARLY=0`, `NORMAL=1`, `LATE=2`, `MONITOR=3`. |
| `0x07` | `state` | `u8` | `0 = libre`, `1 = activa`. |
| `0x08` | `reg_order` | `u32` | `1..0xFFFFFFFF`; monotónico, nunca se reutiliza ni hace wrap; agotarlo devuelve `FULL`. |
| `0x0C` | reserved | `u32` | Cero. |

La tabla vive en RAM del bus y ningún programa la escribe directamente. El bus mantiene una
instantánea inmutable por evento, con las entradas activas que coinciden por tipo exacto o
`EVENT_ANY`, ordenada por `(runlevel, reg_order)` y dimensionada por el número de coincidencias, no
por un máximo fijo de 256. Un `PIDENT` no puede tener dos entradas que coincidan en el mismo evento;
el registro falla con `CONFLICT`. Si la tabla no puede asignar una entrada, el registro falla con
`FULL`; no se descarta ni se reutiliza una entrada en silencio.

**ABI `ECALL`.** `R0` lleva el servicio, `R1`–`R6` los argumentos y `R0` el estado. Solo
`BUS_REGISTER` devuelve además `R1 = reg_order` con `R0 = 0`.

| `R0` | Servicio | `PIDENT` permitido | Argumentos | Retorno |
|---:|---|---|---|---|
| `0x000` | `USER_EXIT` | `1..0xFFFFFFFE` | Ninguno. | Fuera de `BUS_ACTIVATE` termina el proceso; dentro vuelve al bus y queda suspendido. |
| `0x001` | `BUS_WAIT` | `0` | Ninguno. | `R0 = 0`; el bus queda aparcado hasta que el kernel lo reanuda y lee la página compartida. |
| `0x010` | `BUS_REGISTER` | `1..0xFFFFFFFE` | `R1 = event_type`, `R2 = runlevel`. | `R0 = status`, `R1 = reg_order` si `OK`. |
| `0x011` | `BUS_UNREGISTER` | `1..0xFFFFFFFE` | `R1 = reg_order`. | `R0 = status`. |
| `0x012` | `BUS_REPLY` | `0` | `R1 = request_id`. | `R0 = status`; el bus continúa. |
| `0x013` | `BUS_ACTIVATE` | `0` | `R1 = pid`, `R2 = frame_va`, `R3 = event_seq`. | `R0 = status` al volver el suscriptor. |

Estados: `0 OK`, `1 INVALID`, `2 DENIED`, `3 CONFLICT`, `4 FULL`, `5 NOT_FOUND`,
`6 BUSY`, `7 RESTART_REQUIRED`, `8 FAULT`, `9 WATCHDOG`. Un servicio desconocido devuelve
`INVALID`; un rol incorrecto devuelve `DENIED`. `BUS_REGISTER` y `BUS_UNREGISTER` bloquean al
llamante hasta que el bus responde con `BUS_REPLY`; un fallo o watchdog del bus devuelve
`RESTART_REQUIRED`, nunca éxito fingido. Un `PIDENT` no puede registrar ni dar de baja mientras el
kernel lo ejecuta dentro de `BUS_ACTIVATE`: devuelve `BUSY`. Si el bus está ocupado con otro evento,
la espera o el `BUSY` se fijan en V4-2; la cadena en curso nunca se bloquea.

**Petición de registro.** El kernel y el bus comparten una ranura de 20 bytes por petición:

| Offset | Campo | Tipo | Regla |
|---:|---|---|---|
| `0x00` | `request_id` | `u32` | Asignado por el kernel; monotónico, sin wrap; agotarlo es error. |
| `0x04` | `pid` | `u32` | Copiado del CSR por el kernel. |
| `0x08` | `event_type` | `u16` | Tipo exacto o `EVENT_ANY`. |
| `0x0A` | `runlevel` | `u8` | `0..3`. |
| `0x0B` | `op` | `u8` | `1 = register`, `2 = unregister`. |
| `0x0C` | `status` | `u16` | Lo escribe el bus con los estados de arriba. |
| `0x0E` | reserved | `u16` | Cero. |
| `0x10` | `reg_order` | `u32` | Entrada para `unregister`; salida para `register`. |

La cola de peticiones, su número de ranuras y el reparto entre cores se fijan en V4-2. El
`frame_va` de `BUS_ACTIVATE` es una dirección de usuario alineada a 16; el kernel mapea el marco
allí con `U = 1`, `R/W`, cambia `PTBR`, ejecuta al suscriptor y vuelve al bus cuando recibe
`USER_EXIT`. El kernel no revalida la suscripción: solo comprueba que el `PIDENT` existe y no es
`0`; la tabla y la decisión de a quién activar son del bus. Un `frame_va` inválido, un `PIDENT`
inexistente, un fault o un watchdog devuelven `INVALID`, `NOT_FOUND`, `FAULT` o `WATCHDOG`,
respectivamente. La salida normal de un programa fuera de un callback usa el mismo `USER_EXIT`;
V4-3a alinea el kernel y los fixtures con ese número. El mapa concreto de marcos se fija en
§6.2.3 y §6.2.4; la selección de core y el paralelismo entre eventos se fijan en §6.2.4.

**Capacidades.** Cada proceso conserva su `PIDENT` y el conjunto declarado en su `PRG3`. El host
resuelve la concesión por la identidad SHA-256 de la imagen ROM verificada y la intersección con
las capacidades del `PRG3`; autoriza cada llamada `HOST` con el `PIDENT` del suscriptor. Compartir
`MIDENT` no comparte capacidades: un suscriptor sin la capacidad requerida falla cerrado y no muta
el evento.

**Concurrencia y cancelación.** Un mismo evento nunca se despacha en paralelo: los suscriptores
se ejecutan en serie, heredan el estado mutado y hay `FENCE` antes del traspaso. Eventos distintos
pueden ejecutarse en paralelo o intercalarse en cores distintos, con contexto aislado.
`cancelled` empieza en `0`, es atómico y no interrumpe la cadena; el bus no oculta el evento ni lo
limpia. Cada suscriptor debe leerlo al inicio y decidir si aborta. `MONITOR` no muta ni cancela.
Un suscriptor que ignore `cancelled` incumple el contrato; el bus no lo corrige.

**Routing.** El bus no decide negocio ni routing. El suscriptor de política llama a `HOST` y
registra como máximo un `ROUTE_DECISION` en la unidad; una segunda decisión es
`DECISION_CONFLICT` y no se entrega. `cancelled` es independiente de `CANCEL_EVENT`. Sin
suscriptor, sin decisión o con error, el resultado es fallo cerrado; nunca éxito falso.

**Entrega V4.** V4-1 queda fijado en §6.2.1 (layout, tabla y `ECALL`); V4-2 define la cola de
ingreso y el puente kernel → bus; V4-3a.1 fija el despachador secuencial, el mapa dinámico y los
contadores anchos en §6.2.3; V4-3b fija el paralelismo entre eventos en §6.2.4; V4-4 cubre las
pruebas de orden, herencia, cancelación, `EVENT_ANY`, conflicto de suscripción, `DECISION_CONFLICT` y
aislamiento multicore. La corrección V4-3a.1 elimina los topes provisionales de 16 bits/63/256 y
generaliza el cargador a un número de políticas limitado por la RAM.

#### 6.2.2. Puente kernel → bus de V4-2 (fijado 2026-11-24)

**Alcance.** V4-2 fijó el puente kernel → bus con un bus y una política. V4-3a conserva el puente
y generaliza el cargador a un bus y un número de políticas limitado por la RAM —bus primero y
políticas después—: arranca el bus, deja que cada política se registre y transporta cada mensaje del
host como entrada cruda. Un ROM con menos de dos `PROGRAM` falla con `BAD_COUNT`. El paralelismo
entre eventos se fija en §6.2.4.

**`BUS_WAIT`.** El bus solo cede la CPU con `ECALL BUS_WAIT` (`0x001`, `PIDENT = 0`). El kernel
aparca su contexto, cambia al llamante o al planificador y lo reanuda cuando hay una entrada cruda
o una petición de suscripción. La llamada vuelve en la instrucción siguiente con `R0 = 0`; el bus
lee `wake_kind` de la página compartida y drena la cola indicada. Sin trabajo, el bus permanece
aparcado. `BUS_WAIT` desde otro `PIDENT` devuelve `DENIED`. `HALT` no se usa como yield: no genera
trap.

**Página compartida.** El kernel y el bus comparten una página en
`BUS_SHARED_VA = 0x052C0000`, mapeada `U = 1`, `R/W` solo en la tabla del bus. El kernel la escribe
por su alias supervisor; el bus la lee y escribe los índices de consumo.

| Offset | Campo | Tipo | Regla |
|---:|---|---|---|
| `0x00` | `wake_kind` | `u32` | Bits: `1 = raw`, `2 = request`; el bus limpia los bits que drena. |
| `0x04` | `raw_head` | `u32` | Productor, módulo 16. Lo escribe el kernel. |
| `0x08` | `raw_tail` | `u32` | Consumidor, módulo 16. Lo escribe el bus. |
| `0x0C` | `request_head` | `u32` | Productor, módulo 16. Lo escribe el kernel. |
| `0x10` | `request_tail` | `u32` | Consumidor, módulo 16. Lo escribe el bus. |
| `0x14` | `next_request_id` | `u32` | `1..0xFFFFFFFF`; sin wrap; agotarlo es error. |
| `0x18` | reserved | `u32[10]` | Cero. |
| `0x40` | `raw[16]` | 16 B × 16 | Anillo de entrada cruda. |
| `0x140` | `request[16]` | 20 B × 16 | Anillo de peticiones de §6.2.1. |

**Entrada cruda.** El descriptor de 16 B tiene `source` (`1 = mailbox del host`), `mident`, `kind`
(`1 = MSG_RECEIVED`; `0` reservado) y `reserved = 0`. El kernel lo escribe en `raw[raw_head]`,
avanza `raw_head` y activa `wake_kind |= 1`. El bus lo consume, construye el evento formal en su
marco y avanza `raw_tail`. El kernel no decide `event_type` lógico ni suscriptores. Si el anillo
está lleno, el kernel no descarta la entrada: marca `RAW_OVERFLOW` y falla cerrado.

**Peticiones.** El kernel encola la petición de 20 B en `request[request_head]`, asigna
`request_id`, avanza `request_head` y activa `wake_kind |= 2`. El bus drena, valida, escribe
`status`/`reg_order` en la misma ranura y llama a `BUS_REPLY` con el `request_id`. El kernel
reanuda al llamante bloqueado; si no existe, `NOT_FOUND`. El bus continúa y vuelve a `BUS_WAIT`.
Si el anillo está lleno, `BUS_REGISTER` devuelve `BUSY`; no hay pérdida silenciosa. El tamaño del
anillo es un parámetro de implementación; un anillo lleno no descarta peticiones ni reduce el
máximo de suscripciones.

**Registro.** Solo se acepta `BUS_REGISTER`/`BUS_UNREGISTER` cuando el bus está aparcado en
`BUS_WAIT`. Si el bus está despachando o el llamante está dentro de `BUS_ACTIVATE`, el kernel
devuelve `BUSY`; el llamante decide reintentar. Esto evita el bloqueo mutuo entre un suscriptor y
el bus que lo espera. Cada política de ejemplo registra durante su arranque, antes de salir; la
suscripción vive en la tabla del bus, no en la vida del proceso. V4-3b procesa peticiones mientras
otro core despacha (§6.2.4).

**`BUS_ACTIVATE`.** El kernel valida que `PIDENT` esté en `1..0xFFFFFFFE` (V4-3a generaliza la
única política de V4-2), la alineación de `frame_va` a 16 y que sea el marco fijo
(`0x053D0000`); un `PIDENT` inexistente devuelve `NOT_FOUND`. Lee `mident` de la cabecera en el
offset `0x08`, reinicia la imagen y la pila del suscriptor y entra en su `entry` con `R0 = 1`,
`R1 = mident`, `R2 = frame_va` y `R3 = event_seq`. En el arranque de la política, `R0 = 0`. El
suscriptor lee o muta el marco y sale con `USER_EXIT`; el kernel restaura el contexto del bus y
devuelve el estado en `R0`. Hay `FENCE` antes del traspaso. Un `USER_EXIT` fuera de
`BUS_ACTIVATE` termina al proceso y el kernel vuelve al planificador.

**Mapa vigente.** El mapa de marcos y de procesos es el de §6.2.3. V4-2 usaba un único par
bus/política; V4-3a.1 lo generaliza a una L1/L2 por proceso y a un número de políticas limitado por
la RAM, no por un tope de 63. El aislamiento lo impone `PTBR`; la página compartida sigue siendo
exclusiva del bus.

**Arranque y ciclo.** BIOS y BOOT no cambian. El kernel valida los `PRG3`, asigna al bus
`PIDENT 0`, copia cada segmento a frames separados, construye las tablas y arranca el bus. El bus
inicializa su tabla y llama a `BUS_WAIT`; el kernel arranca cada política una vez, en orden de
`PIDENT`, para que registre y salga. A partir de ahí, cada IRQ 5 del mailbox se normaliza a un
descriptor crudo, despierta al bus, el bus construye el evento y activa a los suscriptores en
orden; al salir el último, el bus vuelve a `BUS_WAIT` y el kernel queda en `HALT`. No hay despacho
lógico en el kernel ni éxito si falta el bus o una política.

#### 6.2.3. Despachador secuencial y mapa dinámico de V4-3a.1 (fijado 2026-11-25)

**Alcance.** V4-3a fijó el despachador secuencial por evento; V4-3a.1 generaliza el cargador de un
único par bus/política a un bus y un número de políticas limitado por la RAM, las tablas y la TOC.
El bus construye una instantánea inmutable de todas las suscripciones activas que coinciden por tipo
exacto o `EVENT_ANY`, la ordena por `(runlevel, reg_order)` y activa a cada una una sola vez. La
tabla se congela al empezar el evento: una alta o baja no altera el evento en curso. El marco es el
mismo para toda la cadena; las mutaciones, `cancelled` y el payload se heredan y hay `FENCE` antes
de cada traspaso. `cancelled` es cooperativo: el bus no corta la cadena ni lo limpia. Un suscriptor
que no decide no es un error; si ningún suscriptor emite `ROUTE_DECISION`, el host falla cerrado. La
segunda decisión de la misma unidad devuelve `DECISION_CONFLICT` y no se aplica.

**Orden y arranque.** Cada política se ejecuta una vez durante el arranque para que registre sus
suscripciones con `BUS_REGISTER`; el kernel las arranca en orden de `PIDENT` (`1..policy_count`) y
el bus responde cada petición antes de continuar. Al terminar el arranque el kernel queda en `HALT`
y el bus en `BUS_WAIT`. Cada mensaje se captura por la IRQ 5, se normaliza en la entrada cruda y
despierta al bus; el bus despacha y vuelve a `BUS_WAIT`. No hay despacho lógico en el kernel. El
orden es `(runlevel, reg_order)`, con `EARLY = 0`, `NORMAL = 1`, `LATE = 2` y `MONITOR = 3`;
`reg_order` es monotónico y no se reutiliza.

**Mapa de V4-3a.1.** El bus conserva `PIDENT 0`, sin `HOST`; las políticas usan
`PIDENT 1..0xFFFFFFFE`. Cada proceso tiene L1/L2 propias. El bus usa su L2 y mapea además la página
compartida, el marco y su heap; cada política apunta el índice 20 de su L1 a la L2 compartida del
marco.

| Rango virtual | Uso |
|---|---|
| `0x052C0000` | Página compartida, solo bus. |
| `0x052EE000..0x052EEFFF` | Pila del bus; `SP = 0x052EF000`. |
| `0x052F0000..0x052FFFFF` | Código, datos y bss del bus; hasta 64 KiB. |
| `0x053D0000..0x053DFFFF` | Marco de evento, 64 KiB; mismas páginas físicas en bus y políticas. |
| `0x05400000..0x055FFFFF` | Heap del bus: tabla de suscripciones (1 MiB, 65536 entradas de 16 B) y snapshot (1 MiB). |
| `0x06000000 + (p-1)*0x20000` | Código, datos y bss de la política `p`; hasta 64 KiB. |
| `... + 0x10000` | Pila de la política `p`; `SP = ... + 0x11000`. |

Físico fijo del bus: `0x028C0000` página compartida, `0x028C1000..0x028D0FFF` marco de 64 KiB,
`0x028D1000` pila, `0x028D2000` código y `0x02900000..0x02AFFFFF` heap (tabla de 65536 entradas en
`0x02900000`, snapshot en `0x02A00000`). La L2 del heap del bus vive en `0x028E2000`, mapeada por la
entrada L1 21. El bus usa L1 `0x02080000` y L2 `0x02081000`; la L2 compartida del marco vive en `0x02100000`.

El kernel asigna desde `0x02B00000` el array de descriptores (64 B por programa), el array de
contextos (128 B por programa), el contexto idle (una página) y, por cada política, una L1, una L2,
las páginas de código para `memSize` y una página de pila. El bus no consume ese heap: usa los
frames fijos de arriba. El límite es `0x02000000 + RAM_SIZE` (64 MiB por defecto, `0x06000000`); si
el heap o las tablas se agotan, la carga falla con `out_of_memory`. El alias del kernel
`0x90000000..0x93FFFFFF` cubre los 64 MiB de RAM: L1 576 usa `0x02005000` y L1 577..591 usan 15 L2
en `0x023F0000..0x023FEFFF`; el alias `0x80400000..0x80BFFFFF` cubre 8 MiB. El kernel se carga en
`0x80001000` y su `memSize` no supera `0x3D0000` para reservar esas L2 y la pila. Este mapa
dinámico sustituye el stride físico fijo de V4-3a.

**Concurrencia.** V4-3a despacha cada evento en el core 0; los demás cores no participan y quedan
en `HALT`. V4-3b implementa trabajadores de bus en guest: eventos distintos se ejecutan en
paralelo o intercalados en cores distintos, con contexto aislado, sin relajar la serialización de
un mismo evento. El diseño vinculante está en §6.2.4.

#### 6.2.4. Trabajadores de bus y paralelismo entre eventos de V4-3b (fijado 2026-11-26)

**Alcance.** El bus principal sigue en el core 0, con `PIDENT 0` y sin `HOST`. Cada evento se
congela en una instantánea inmutable y se entrega a un contexto trabajador del mismo bus, que
ejecuta la cadena completa en un core secundario. El bus principal no abandona su contexto: puede
atender peticiones de suscripción mientras los trabajadores despachan. Un mismo evento tiene un
único trabajador y una única instantánea; por tanto, nunca se entrega en paralelo a dos procesos y
la herencia de payload/`cancelled` sigue siendo estrictamente secuencial.

**Capacidad.** El número de trabajadores simultáneos es `min(CORE_COUNT - 1, 4)`; los cuatro
slots son una capacidad de implementación derivada de los frames y de las tablas, no un tope
contractual de programas, políticas o suscripciones. Si no hay slot o core libre, el bus conserva
la entrada cruda y devuelve `BUSY`/espera; no descarta el evento. `CORE_COUNT = 1` conserva el
despacho secuencial de V4-3a porque no existe un core secundario; no se presenta como paralelismo.
Con `CORE_COUNT >= 2` el bus usa trabajadores.

**ABI.** Se añaden dos servicios `ECALL` solo para `PIDENT 0`:

| `R0` | Servicio | Argumentos | Resultado |
|---|---|---|---|
| `0x14` | `BUS_SPAWN` | `R1 = entry`, `R2 = slot (0..3)`, `R3 = core hint (0 = cualquiera)` | `R0 = 0`, `R1 = core`; `BUSY` si no hay core o slot |
| `0x15` | `BUS_DONE` | `R1 = slot`, `R2 = status` | No vuelve; el core queda idle |

`BUS_SPAWN` solo lo llama el contexto principal del bus. `BUS_DONE` solo lo llama el contexto
trabajador del slot. Un `R3` distinto de cero se valida contra `CORE_COUNT`: si el core está ocupado
devuelve `BUSY` y si está fuera de rango es argumento inválido. El kernel mantiene un contexto y una
pila por slot, marca el core ocupado y envía una IPI de línea 16 al core elegido. La finalización
escribe el bitmap `worker_done` y el estado en la página compartida (`+0x18`), marca el core libre y
envía una IPI al core 0. El bus principal consume el bitmap, libera el slot y, si no quedan
trabajadores, reinicia el arena de instantáneas.

**Aislamiento del marco.** El bus usa cuatro frames de evento de 64 KiB en
`0x053C0000..0x053FFFFF` (slots 0..3) y cuatro L2 de evento. La L1 de cada política apunta su
índice 20 a la L2 del evento activo, que mapea únicamente el `frame_va` de ese evento; una política
no puede traducir el marco de otro evento. El bus principal mapea los cuatro slots en su propia L2.
El kernel valida que `frame_va` sea uno de los cuatro slots alineados a 64 KiB y selecciona la L2
correspondiente antes de `BUS_ACTIVATE`. El resto de la validación de `BUS_ACTIVATE` no cambia.

**Serialización por política.** El kernel mantiene un flag `busy` por `PIDENT`, independiente del
contexto, porque `init_context` limpia el contexto al entrar. Un segundo trabajador que intenta
activar la misma política recibe `BUSY` y reintenta; así una política nunca corre dos eventos a la
vez, aunque eventos distintos sí corran en cores distintos.

**Mapa físico y heap.** Los cuatro frames (64 páginas) y las cuatro L2 de evento se asignan desde
el heap del kernel. El heap arranca en `0x02C40000`; `0x02C00000..0x02C3FFFF` queda reservado para
las pilas de kernel de los cores 1..63, accesibles por el alias `0x80800000`. El heap fijo del bus
no cambia: tabla en `0x05400000`, snapshot en `0x05500000`, 1 MiB cada uno. La instantánea se asigna
por bump pointer y se reinicia solo cuando no quedan trabajadores; si el arena se agota, el evento
falla con `FULL` y no se escribe fuera del rango.

**Arranque y host.** El BIOS libera los cores 1..N-1 tras `kernel_ready` y cada secundario entra al
kernel con su pila y su `TVEC`. El kernel publica `sched_ready` cuando el bus y las políticas están
cargados. El host ejecuta un slice por core en paralelo y considera terminada una unidad solo
cuando todos los cores están en `HALT`; así ninguna política posterior a la decisión puede mutar el
journal ya confirmado. El router admite `route()` concurrentes con `MIDENT` únicos, serializa solo
la publicación del mailbox y mantiene el `machineLock` para ciclo de vida, no para toda la ruta.

### 11. Consecuencias

- V2 debe **reemplazar** el intérprete, el parser, la MMU, el bus, el PIC y el ABI v2, no añadir un
  modo paralelo. El `ProgramImage.CURRENT_FORMAT_VERSION = 2` y los opcodes v2 dejan de ser
  contrato; el `.flow` v2 se rechaza. El compilador y el ensamblador v3 son la única vía de autoría.
- La máquina gana un modelo de arranque real (BIOS → bootloader → kernel → programas), MMU de
  32 bits, IRQ, timer, tiempo virtual y persistencia. El fuel desaparece del ABI; el quantum es un
  límite de seguridad no enmascarable y el watchdog de paso es una salvaguarda configurable, no
  política del guest. Esto sustituye la cláusula
  «coste de fuel» de `docs/prompts/diseno/pipeline-sync-v1.md` §16.6 para v3; las cuotas pasan a
  llamadas/minuto, payload y timeout.
- **No hay fuel, gas ni presupuesto total de ejecución en v3.** El ABI no expone un contador de
  ejecución ni un estado de agotamiento; `LIMIT` solo indica capacidad insuficiente del buffer y
  `TIMEOUT` solo el timeout de una acción `HOST`. El quantum de 1M/50 ms es un slice reanudable y
  no limita la vida de la VM, la duración del mensaje ni el número de slices. El retraso de un
  mensaje es política del kernel/userspace guest, no un fallo del host.
- La enmienda de multinúcleo convierte `iflow-32` en **una VM con N vCPU configurables**, no en
  una colección de VMs. Exige estado por core, atómicas, IPI, TLB shootdown, MMIO/PIC seguro,
  scheduler de guest, watchdog por core y journal concurrente; V3-2 entrega esas piezas y habilita
  `CORE_COUNT > 1`. `iflow-16` conserva un único vCPU por diseño y no hereda esta decisión.
- La enmienda del bus reduce el kernel a captura, normalización y cola de ingreso. El orden de
  suscripción deja de depender de la IRQ y pasa a ser determinista por `(runlevel, reg_order)`.
  Un mismo mensaje se serializa por evento; varios mensajes pueden usar cores distintos. La
  cancelación es cooperativa y no interrumpe la cadena. El bus no concede capacidades: cada
  `PIDENT` conserva las de su `PRG3` y el host las interseca con la concesión SHA-256 de la ROM.
  El bus ocupa `PIDENT 0`; las políticas usan `PIDENT 1..0xFFFFFFFE` y su número lo limita la RAM,
  no un tope de 64. Las suscripciones se registran por `ECALL`; ningún programa escribe la tabla
  directamente y un alta o baja nunca altera el evento en curso.
- El contrato de política de ADR-031 se conserva: default deny, `DELIVER` explícito, una sola
  decisión, `CANCEL_EVENT` separado, TLV, read-your-writes, sin `REDIRECT`/`RATE_LIMIT`. El cambio
  de canal sigue siendo `textformatter.channel.set` por `SYNC_INVOKE`, no un import dedicado.
- El ABI C de ADR-023 queda implementable sin cambios: `R13`/`R14` son `FP`/`SP`, `R15` es `LR`,
  la pila es de 4 bytes y el retorno es `R0`/`R1:R0`. El compilador C sigue bloqueado por V5, no
  por V1.
- `iflow-wasm` no se toca: su ABI de imports y W3.5 son una línea paralela. Este ADR no declara
  paridad `.flow`/`.wasm`; esa matriz sigue en W3.5.
- La seguridad es fail-closed: ROM y segmentos con hash, `W^X`, `U/S`, MMIO solo supervisor,
  capacidades declaradas y concedidas por SHA-256, sin acceso a filesystem/red/procesos del host y
  sin stubs. Un servicio o instrucción no soportados fallan explícitamente.

### 4.1. Extensión atómica de 64 bits (enmienda 2026-12-17)

**Motivo.** ADR-023 exige objetos `_Atomic` de 8 bytes. Las operaciones de
palabra no garantizan atomicidad ni actualización indivisible de dos palabras,
así que se ocupan códigos reservados de la familia 2 sin cambiar el formato de
instrucción ni el campo `size` (que sigue siendo `WORD`, valor 2; el valor 3
continúa reservado).

| familia | operación | mnemónico | forma | semántica |
|---|---|---|---|---|
| 2 | 9 | `LR.D` | LOAD | carga 64 bits little-endian y deja reserva sobre 8 bytes alineados a 8 |
| 2 | 10 | `SC.D` | STORE | `rd` = éxito (1/0); almacena el par `rs+1:rs` solo si la reserva de 8 bytes sigue válida |
| 2 | 11 | `AMOADD.D` | STORE | `rd+1:rd` = valor anterior; `[addr] += rs+1:rs`, módulo 2^64 |
| 2 | 12 | `AMOSWAP.D` | STORE | intercambia el par de memoria por `rs+1:rs` |
| 2 | 13 | `AMOAND.D` | STORE | AND bit a bit de 64 bits |
| 2 | 14 | `AMOOR.D` | STORE | OR bit a bit de 64 bits |

La operación 15 de la familia 2 sigue reservada. En `LR.D`, `AMOADD.D`,
`AMOSWAP.D`, `AMOAND.D` y `AMOOR.D`, `rd` debe ser un registro par `Rd:Rd+1`
(`rd` par y `rd <= 14`); en `SC.D` y los `AMO*.D`, `rs` debe ser un par
`Rs:Rs+1` par. El decodificador rechaza registros impares o `R15` en esos
campos con `ILLEGAL_INSTRUCTION`. La dirección debe estar alineada a 8 bytes y
mapeada a RAM/ROM física contigua; MMIO produce `BUS_ERROR` y el cruce de
espacio o no contigüidad también.

La reserva de `LR.D` cubre los dos words físicos y es incompatible con la de
`LR.W`: `SC.D` solo tiene éxito con una reserva de 8 bytes en la misma base.
Cualquier escritura física que solape uno de esos bytes invalida la reserva de
los demás cores, igual que en §4 para 32 bits. Los traps, `ERET`, `HALT`, reset
y cambios de contexto siguen limpiando la reserva. `AMO*` de 64 bits es
serializable entre cores y con las operaciones de 32 bits sobre cualquiera de
sus words.

**Consecuencias.** El ISA sigue siendo little-endian y de 16 GPR de 32 bits; el
par se forma con el registro par como parte baja y el siguiente como parte alta.
El compilador C y el ensamblador v3 son los únicos consumidores iniciales. El
intérprete de pruebas de `iflow-c` modela las mismas operaciones sobre pares.

### 12. Lo que este ADR no promete

- No implementa V2–V5 ni cambia código en V1.
- No conserva compatibilidad v2, no migra `.flow` v2 en runtime y no mantiene dos lectores.
- No incluye compresión de frames, ASID, páginas grandes, hot-reload de ROM ni verificación
  criptográfica de firmas dentro de la VM.
- El layout del evento, la tabla y el ABI de suscripción quedan fijados en §6.2.1; la cola de
  ingreso y el puente, en §6.2.2; el mapa de marcos y el despachador secuencial, en §6.2.3; los
  trabajadores de bus y el paralelismo entre eventos, en §6.2.4. Un mismo evento sigue siendo
  estrictamente secuencial. La identidad del proceso bus queda fijada en §6.2: `PIDENT 0`, primer
  `PROGRAM`, sin `HOST`.
- El multinúcleo intra-VM de `iflow-32` **sí** es contrato desde la enmienda de 2026-11-16; su
  implementación es V3-2 y no se promete en V1/V2. `iflow-16` no implementa multinúcleo.
- No define benchmarks de «networking empresarial»; se medirán con V6 y no se asumen.
- No declara estable la suite ni sustituye el E2E real de ADR-034.
- No autoriza por sí mismo cambios en `docs/prompts/`; la especificación se modifica solo con
  autorización explícita.

---

## ADR-038 — Dos líneas separadas: `iflow-16` e `iflow-32`

**Estado:** Aceptada (2026-11-15). Enmendada (2026-11-23): `.flow` v2 pasa a little-endian único;
ADR-037 sigue siendo el contrato de `iflow-32` y esta decisión rige la línea `iflow-16`.

**Contexto.** `src/iflow-vm` implementa la máquina v2 de 16 bits y 64 KB. La línea v3 de 32 bits
ya tiene contrato congelado en ADR-037 y un núcleo aislado, pero todavía no está cableada al hub.
La v2 no es solo deuda: tiene un público real en servidores con poca CPU o RAM y en entornos
embebidos, y debe poder recibir soporte y correcciones sin arrastrar las decisiones de la v3. Al
mismo tiempo, la auditoría manual de la línea 16-bit identificó que el `.flow` no es «solo un
programa»: es una imagen ROM con cabecera, TOC, segmentos y un modelo BIOS/bootloader/kernel. Ese
hallazgo se aplicó inicialmente a la migración de 32 bits, pero conceptualmente afecta a ambas
líneas.

**Decisión.**

1. **Dos módulos independientes, no un módulo con dos ISAs.**
   - `iflow-16`: la línea actual `src/iflow-vm`, de 16 bits y 64 KB, ISA/formato `.flow` v2, ABI
     `HOST` v2 y fuel. Se publica como `suite-iflow-16` y se identifica como `iflow-16`. Conserva
     **un único vCPU por diseño**: el techo de 64 KB y la simplicidad del kernel no permiten un
     multinúcleo intra-VM creíble; no se simula ni se promete.
   - `iflow-32`: la línea nueva `src/iflow-32`, de 32 bits, ISA/formato `.flow` v3, ABI `HOST` v3,
     MMU, scheduler, **multinúcleo intra-VM configurable** y espacio de direcciones de hasta 4 GiB.
     Se publica como `suite-iflow-32` y se identifica como `iflow-32`.
   - El nombre `iflow-vm` desaparece. No se conserva alias de módulo, artefacto, capability ni
     engine. El rename es un cambio breaking deliberado del régimen pre-1.0.

2. **El hub selecciona; ninguna VM despacha dos ISAs.** `iflow-16` solo acepta artefactos v2 y
   `iflow-32` solo acepta artefactos v3. No hay lector doble, migración en runtime ni despacho
   dual dentro de un núcleo. El hub resuelve el engine configurado y falla explícitamente si no
   está disponible; no hay fallback automático entre `iflow-32` e `iflow-16`.

3. **ADR-037 queda acotado a `iflow-32`.** Su regla «un `.flow` v2 se rechaza» aplica al motor de
   32 bits. `iflow-16` sigue aceptando `.flow` v2 y rechaza `.flow` v3. «La v3 sustituye a la v2»
   significa que `iflow-32` es la línea activa, no que `iflow-16` se elimine.

4. **Ciclo de vida asimétrico.** `iflow-16` es una línea soportada: recibe bugs, seguridad y
   compatibilidad. `iflow-32` es la línea activa. La paridad de features es una recomendación, no
   una obligación: si `iflow-16` puede heredar una feature de `iflow-32` sin romper sus límites,
   se evalúa y se hace; si no, se documenta la diferencia.

5. **Compartir primero, divergir después.** Se permite compartir `core-api`, modelos neutrales,
   puertos de host y utilidades que no impongan la semántica de una ISA. Todo componente
   compartido debe tener tests de contrato y no puede asumir 16/32 bits, MMU, fuel ni un ABI
   concreto. Si una línea necesita evolucionar de forma incompatible, el componente se bifurca y
   cada módulo conserva su copia. No se comparte el núcleo, el decoder, la MMU, el formato ROM ni
   el ABI `HOST`.

6. **Herencia técnica sujeta a verificación.** La MMU de `iflow-32` puede adaptarse a `iflow-16`
   si conserva el espacio de 16 bits, los 64 KB, la ABI v2 y el determinismo; no se asume que sea
   compatible. El modelo de ROM (cabecera, TOC, segmentos, BIOS/bootloader/kernel) aplica a ambas
   líneas, pero cada una define su layout. `.flow` es una imagen ROM, no un programa suelto. Los
   hallazgos de la auditoría manual que originaron el rediseño se revisan para ambas líneas, no
   solo para la de 32 bits.

7. **Migración de nombres.** El cambio se hace ahora, antes de V4: `src/iflow-vm` pasa a
   `src/iflow-16`, se crea `src/iflow-32` y se mueven a él los paquetes v3 aislados (`rom`,
   `isa.v3`, `memory.v3`, `host.v3`). Se actualizan `settings.gradle`, publicaciones, cobertura,
   CI, tests, configuración y documentación. No se conservan rutas ni identificadores antiguos.

8. **Layout `.flow` v2 de `iflow-16` (ROM2).** El contenedor de 16 bits se rediseña como imagen
   ROM con cabecera, TOC y segmentos tipados. El layout es propio de `iflow-16`; no se comparte
   con la ROM v3 de ADR-037.
   - **Cabecera de 32 bytes, little-endian.** `+0` 4 bytes magic ASCII `FLOW`; `+4` format `2`;
     `+5` ISA `2`; `+6` ABI mínima `2`; `+7` firmware mínimo `1`; `+8` `entryPoint` u16;
     `+10` `tocOffset` u16; `+12` `tocEntryCount` u16; `+14` flags de cabecera (0);
     `+16` 4 bytes layout magic ASCII `ROM2`; `+20` `payloadSize` u32 (bytes antes del hash);
     `+24` y `+28` reservados (0). Todos los campos numéricos multibyte son little-endian.
     `FLOW` y `ROM2` son firmas de bytes, no enteros multibyte, y se comparan byte a byte.
   - **TOC de 16 bytes por entrada.** `+0` tipo u8; `+1` flags u8; `+2` `vaddr` u16;
     `+4` `fileOffset` u32; `+8` `size` u16; `+10` `memSize` u16; `+12` reservado u32 (0).
     Todos los campos numéricos son little-endian. Los offsets son absolutos desde el inicio del
     archivo. Se admiten de 1 a 16 entradas.
   - **Tipos de segmento.** `BIOS=1`, `BOOTLOADER=2`, `KERNEL=3`, `PROGRAM=4`, `CONSTANTS=5`,
     `CAPABILITIES=6`, `DEBUG=7`. Del 1 al 5 son cargables; el 6 y el 7 son metadatos y siempre
     tienen `memSize=0`.
   - **Flags de segmento.** `R=1`, `W=2`, `X=4`, `U=8`; coinciden con los bits de `PageEntry`.
     El cargador escribe con `W` temporal y aplica al final los permisos declarados. `BIOS`,
     `BOOTLOADER` y `KERNEL` son `R/X` de kernel; `PROGRAM` es `R/X` de usuario; `CONSTANTS` es
     `R` y vive exactamente en `0x2000`.
   - **Región de imagen.** Los segmentos de código (BIOS, bootloader, kernel y programa) terminan como
     máximo en `0x2000`; el BIOS ocupa la página 0 y los demás empiezan alineados a página. Las
     constantes viven en `0x2000..0x2FFF` y el resto de la imagen no se usa para código. `entryPoint`
     debe caer dentro de un segmento ejecutable almacenado. El compilador emite BIOS, PROGRAM y
     CONSTANTS; los tipos `BOOTLOADER` y `KERNEL` quedan reservados para una separación posterior.
   - **Orden de bytes de datos e instrucciones.** Los payloads cargables se copian a memoria tal
     cual. El ISA lee palabras little-endian, los operandos inmediatos de 16 bits se codifican
     `[lo, hi]` y el segmento `CONSTANTS` almacena cada palabra en orden de memoria (byte bajo
     primero). Cabecera, TOC, instrucciones, direcciones, tamaños, constantes, memoria y MMIO son
     little-endian; no queda ningún campo big-endian ni conversión en el loader.
   - **Integridad y rechazo.** `payloadSize` debe coincidir con el archivo menos los 32 bytes del
     SHA-256 final; el hash cubre todo el payload. El layout anterior de 20 bytes se rechaza por
     `layoutMagic`: no hay lector legacy, alias ni migración en runtime. Un `.flow` v3 se rechaza
     por versión/layout, no se reinterpreta como v2. Un `.flow` v2 con la cabecera o el TOC
     big-endian anteriores no se lee con un segundo parser: se rechaza por las validaciones de
     tamaño/TOC y debe recompilarse con el ensamblador actual.

9. **Núcleos por línea.** `iflow-32` es una sola VM con `CORE_COUNT` núcleos configurables
   (ADR-037 enmendado, 2026-11-16); no es una VM por core. `iflow-16` conserva **un único vCPU por
   diseño**, por el techo estructural de 64 KB y por la simplicidad de su kernel. La decisión no se
   hereda entre líneas: no se simula multinúcleo en 16 bits ni se impone el único core a 32 bits.

**Consecuencias.**

- Positivas: aislamiento de seguridad y memoria, evolución independiente, compatibilidad real de
  la línea 16-bit, audiencias diferenciadas y ausencia de `if(version)` en los núcleos.
- Negativas: dos suites de tests, dos matrices de CI, dos documentaciones, dos superficies de
  seguridad y posibles portes de fixes entre líneas.
- Riesgos: que el código compartido se convierta en un contrato encubierto; que la paridad se
  vuelva obligatoria por inercia; que la configuración siga usando `iflow-vm` por costumbre. Se
  mitiga con tests de contrato, revisión de dependencias y eliminación explícita de alias.

**Criterios de validación.**

1. `:src:iflow-16:build` y `:src:iflow-32:build` pasan con la misma JDK.
2. `iflow-16` ejecuta sus tests y artefactos v2; `iflow-32` ejecuta sus tests y rechaza v2.
3. El hub selecciona `iflow-16` o `iflow-32` y falla explícito si el engine no existe.
4. No queda ninguna referencia activa a `iflow-vm` en módulos, artefactos, capabilities,
   configuración, tests ni documentación de trabajo.
5. No hay fallback automático entre las dos líneas ni lectura cruzada de `.flow`.

**Lo que este ADR no promete.** No declara paridad inmediata de features, no migra `.flow` v2 a
v3, no conserva alias de compatibilidad y no elimina `iflow-16` cuando `iflow-32` madure.

---

## ADR-039 — Federación de chat Velocity: `velocity-host` y `sync-velocity` neutral con roles proxy/backend

**Estado:** Aceptada (2026-12-18). Enmendada (2026-12-19): nombre `host-velocity` y convención de
nombres en ADR-043; el contrato funcional sigue vigente. Especificación técnica vinculante:
`docs/prompts/diseno/velocity.md`. Reemplaza la implementación actual de `sync-velocity` en
régimen pre-1.0; enmienda ADR-019 y ADR-025 en la inclusión de `velocity-host` como adaptador
delgado. Fases 1–6 implementadas (2026-12-20): puertos neutrales en `core-api`, `MessageCodec`
lossless, retiro del sink/plugin viejo y del default `* -> chat.hub`, núcleo `sync-velocity-core`
con protocolo/seguridad, dedup, reintentos, ledger atómico y motores proxy/backend,
`host-velocity` con bootstrap, `PlatformPorts`, servicios fail-closed y `VelocityProxyTransport`
real, roles `sync-velocity-proxy`/`sync-velocity-client` con configuración estricta separada,
adaptadores de transporte/directorio en `sync-bukkit`/`sync-fabric`, defaults y distribución de
los tres artefactos; E2E real pendiente después de `1.0.0`.

**Contexto.** El plugin actual mezcla host y sink dentro del proxy, no arranca `SuiteRuntime`, no
tiene extremo backend real, descarta inbound y usa un mapeo `canal -> servidor` con default
`* -> chat.hub` y fallback `dynamicDiscovery`. No implementa federación emisor→proxy→destino ni
selección por servidor/mundo.

**Decisión.**

1. **`velocity-host`** es el único artefacto que importa `com.velocitypowered`. Arranca
   `SuiteRuntime` en el proxy, expone `PlatformPorts` y los puertos neutrales
   `VelocityProxyTransport`; no enruta chats, no conoce canales, no formatea ni decide mundos, no
   registra sink local. Tampoco simula entrega local: `ChatDelivery` y el `PermissionChecker` de
   entrega fallan explícitamente; una entrega local en el proxy nunca produce `Ok`.
2. **`sync-velocity-core`** es una dependencia neutral compartida sin SDK de plataforma: protocolo
   versionado `velocity-sync/1`, frame binario autenticado, envelope, catálogo, rutas,
   deduplicación, reintentos, errores y métricas.
3. **`sync-velocity-proxy`** es un paquete de plataforma `velocity` que corre en `velocity-host`;
   autentica frames de servidores usando el origen real de la conexión Velocity, mantiene el
   catálogo de vivos/mundos, resuelve rutas y reenvía solo a destinos válidos.
4. **`sync-velocity-client`** es un paquete neutral que corre en backends; publica el sink
   `velocity`, anuncia mundos cargados, envía al proxy, valida de nuevo el mundo al recibir,
   entrega localmente con `Direction.world` si la ruta fijó mundo y marca el mensaje con origen
   `velocity` para que el stage `sync` no lo vuelva a emitir.
5. **Configuración separada:** `outputs: [sync.velocity]` decide la salida del pipeline; las rutas
   viven solo en el proxy y deciden servidor/mundo. Sin ruta o destino inválido se responde
   `NO_ROUTE`, `UNKNOWN_SERVER`, `SERVER_OFFLINE`, `UNKNOWN_WORLD`, `AMBIGUOUS_ROUTE`, etc.; no hay
   default ni difusión silenciosa.
6. **Seguridad y semántica:** secreto en `Secret`, HMAC-SHA-256 sobre envelope con
   nonce/timestamp, comparación constante, origen real desde `ServerConnection`, rechazo de tráfico
   de cliente y anti-replay. La semántica es at-least-once con dedup del backend por
   `(origin, messageId, targetWorld)` y del proxy por `(origin, messageId)` de ruta; el fan-out
   reserva de forma atómica plazas de cola y de resultado para todos los destinos antes del
   `ACK stage=route`, con commit/rollback y expiración de lease acotados. `resultId` identifica un
   resultado terminal inmutable por destino; se confirma con `RESULT_ACK` y se reintenta hasta
   `results.window`. Si expira sin confirmación se elimina y deja de reintentarse: se pierde la
   observabilidad del desenlace en el emisor, no la semántica at-least-once. No se promete
   exactly-once ni supervivencia de dedup a reinicios en v1.
   `MessageOrigin` separa `sinkBackend` (sink a excluir, `velocity`), `remoteMessageId` y
   `sourceServer` (servidor original para trazabilidad).
7. **Mundos:** el catálogo del proxy es descubrimiento; la validación definitiva ocurre en el
   backend destino. El puerto `WORLD_QUERY`/`WORLD_REPORT` permite consultar antes de enrutar si el
   catálogo no lista el mundo; la carrera de descarga se resuelve con `UNKNOWN_WORLD` explícito.
8. **Migración:** se eliminan el plugin/sink viejo, `VelocityConnection*`, `VelocitySettings`, el
   default `* -> chat.hub`, `dynamicDiscovery` y la documentación que afirma soporte inexistente.
9. **Codec lossless:** `MessageCodec` se amplía para preservar `Formats.formats()`, formatos de
   tooltips, `Actor.language()` y el canal de `Direction.SPECIFIC`, además de los campos ya
   transportados. `MessageOrigin` y `outputPlan` siguen fuera del codec por diseño. La garantía se
   valida con round-trip de objetos originales y reconstruidos.
10. **Camino entrante:** `DELIVER` no usa `SyncBus.deliver()` porque su dedup global por
    `message.id` suprimiría entregas legítimas de otros mundos. El stage `sync`, al detectar
    `message.origin()`, excluye `origin.sinkBackend()` y usa `deliverTo(...)` con una lista
    explícita y no vacía de backends locales; `deliverTo` no deduplica globalmente. Una lista vacía
    se rechaza; un resultado vacío del bus no es éxito. La entrega local se fuerza aunque `outputs`
    no nombre un sink local.
11. **ACK de entrega local:** `ACK delivery` exige pipeline `READY`, `failed == 0`, `discarded == 0`
    y un outcome local exitoso. `queued` cuenta como aceptación; cero destinatarios es éxito con
    `considered=0`. Los demás sinks no invalidan la entrega local. `NO_PIPELINE`, `INVALID`,
    ausencia del backend local o fallo local producen `NACK`.
12. **Ordering.NONE:** no se promete FIFO por destino, canal ni servidor. Solo se garantiza
    at-least-once con dedup en proceso; una garantía de orden futura exige contrato y prueba nuevos.

**Consecuencias.** El host Velocity queda alineado con `spigot-host`/`fabric-host`; el feature es
probable y neutral; el proxy no conoce el contenido de mundos y el backend conserva autoridad de
entrega. Aumenta el número de artefactos y exige puertos nuevos en `core-api` y adaptadores
`sync-bukkit`/`sync-fabric`; la implementación debe dejar tests de protocolo, dedup/ACK perdido,
loop-prevention y gate verde. El E2E real con Velocity/Paper/Fabric sigue sujeto a `1.0.0`
(ADR-034).

**Criterios de aceptación del contrato.** No se considera implementada la federación hasta que
existan pruebas verdes para:

1. round-trip de `MessageCodec` con formatos, tooltips, idioma de actor y canal `SPECIFIC`
   preservados;
2. supresión de `velocity` por `origin.sinkBackend()` en planes heredado y declarado, sin bucle;
3. `deliverTo` con lista vacía como fallo explícito y sin dedup global por `message.id`;
4. `ACK delivery` con `READY`/`failed==0`/`discarded==0`/outcome local, y `NACK` en
   `NO_PIPELINE`/`INVALID`/sin backend local/fallo local;
5. servicios de proxy que fallan localmente y nunca simulan éxito;
6. dedup multi-mundo: `(origin, messageId, targetWorld)` distingue dos mundos del mismo servidor y
   `null` de un mundo;
7. `Ordering.NONE` documentado y sin promesa FIFO en código, tests ni documentación.

---

## ADR-040 — Estructura de VM por bloques hardware y separación de la suite

**Estado:** Aceptada e implementada (2026-12-19). Sustituye la prohibición de organización por
bloques de ADR-004; conserva de ADR-004 la advertencia de no simular ciclos/CPI sin ADR propio.

**Decisión.** La VM iFlow se estructura por bloques de hardware reales: ejecución/CPU y registros,
decodificación, operaciones/ALU, contexto, memoria/MMU/TLB, MMIO, bus/dispositivos, timer/IRQ,
watchdog y firmware/ROM/loader. Cada bloque tiene estado, interfaz estrecha y tests propios cuando la
responsabilidad lo exige; no se crean bloques decorativos. `iflow-16` e `iflow-32` conservan sus
bloques específicos y solo comparten contratos neutrales probados (ADR-038). La integración con
TextFormatter vive en una capa separada: la VM no importa tipos de la suite y la suite no importa
clases internas de la VM. No se promete contabilidad de ciclos/CPI sin capacidad propia.

**Consecuencias.** Se puede aislar y probar CPU, memoria, bus y firmware sin el runtime de la suite;
la reorganización de clases requiere actualizar código, tests y documentación en el mismo cambio.
Detalle: `docs/prompts/diseno/iflow-vm-blocks.md`.

**Implementación verificada.** `iflow-16` separa los bloques `isa`, `execution`, `irq`, `memory` y
`video`; `iflow-32` separa `isa`, `execution`, `memory` y `rom`. La CPU 16 usa `HostCallPort` y
`VmDebug` como puertos neutrales; el logger y el registro de servicios de la suite viven en la capa
de integración. Las configuraciones de watchdog y cores de 32 validan su versión sin importar
`core-api`. `VmCoreIsolationTest` de ambos módulos comprueba que los bloques núcleo no importan
tipos del runtime de la suite; los tests de bloque y de integración de hardware corren sin levantar
el runtime.

---

## ADR-041 — BIOS separado de ROM y XIP en iFlow

**Estado:** Aceptada como diseño (2026-12-19); implementada en `iflow-32` por ADR-047
(2026-12-20). El contrato congelado vive en ADR-047; no se modifica ADR-037/ADR-038 por inercia
ni se migra una ROM vieja en runtime.

**Decisión.** Evaluar y diseñar la separación física/lógica de BIOS y ROM de programas para evitar
direccionamiento indirecto no autorizado y habilitar XIP. Un ADR/contrato de implementación congelará:
modelo de amenaza, regiones y permisos de MMU, puntos de entrada, reglas XIP (fetch desde ROM,
alineación, caché/coherencia, solo lectura y limpieza al cambiar de política/unidad), layout/versión
nuevos que rechacen el anterior sin lector doble y divergencia explícita entre líneas 16/32. La
separación no se acepta como garantía de seguridad hasta probarla.

**Consecuencias.** No se toca ADR-037 por inercia ni se migra una ROM vieja en runtime. Detalle y
criterios: `docs/prompts/diseno/iflow-vm-blocks.md`; contrato aplicado en ADR-047.

---

## ADR-042 — Bootstrap embebido, empaquetado del host y actualización

**Estado:** Aceptada (2026-12-19). Enmienda ADR-019, ADR-025, ADR-026, ADR-027 y ADR-029.

**Decisión.** El JAR final del host contiene el bootstrap mínimo y el seed embebido de
manager/apt/dpkg; no contiene features descargables. Resolución general: si `library/status` tiene un
manager instalado, esa versión tiene prioridad y el seed no se ejecuta; si no existe, arranca el seed.
Si la versión instalada falla, se reporta el fallo y no se cae en silencio al seed. Las versiones
nuevas de manager/apt/dpkg usan las mismas etapas 1–3 y el ciclo de módulos; la activación debe
coordinarla el runtime/host, que detiene y descarga la versión anterior. Si no puede hacerlo, queda
`RESTART_REQUIRED`. El host adapter (JAR externo a `library/`) puede reemplazarse en disco de forma
atómica, pero sus clases no se cambian en caliente: requiere reinicio. El empaquetado del host exige
relocalización, fusión de `META-INF/services`, build reproducible, hashes y guard de que no contiene
features.

**Consecuencias.** No existe una rama especial “actualizar manager”: emerge de la prioridad
instalado > seed y del ciclo normal. La actualización del bootstrap/host es el único caso que exige
reinicio de proceso. La comprobación de que el manager está instalado no puede omitir validación de
hash/estado.

---

## ADR-043 — Nombres de host/sync y taxonomía de `/src`

**Estado:** Aceptada (2026-12-19). Enmienda ADR-039 y las referencias de nombres de ADR-019/025;
actualiza la taxonomía de C12.

**Decisión.** Nombres canónicos: `host-bukkit`, `host-fabric`, `host-velocity`; `sync-bukkit`,
`sync-fabric`; `sync-velocity-core`, `sync-velocity-proxy`, `sync-velocity-client`. Renombrar
`velocity-host` a `host-velocity` es cambio breaking pre-1.0, sin alias. La taxonomía de `src/`:
`core/` (api, render, kernel, runtime, pipeline, logger, transport; ADR-044 añade storage-core,
storage), `manager/` (spi, core, apt),
`host/` (bukkit, fabric, velocity), `sync/` (bus, common, bukkit, fabric, velocity/{core,proxy,client},
discord/{core,jda,jdk}, telegram, http, websocket, socket), `packages/` (textformatter, messages,
translation/{chattranslator,gtranslate,ltranslate,coretranslator}, iflow/{hub,16,32,wasm,firewall},
presets, observability, extension-api, tester), `tools/web-editor` y `harness/` (loadtest,
performance, example-extension, fixtures). `sync-velocity` viejo se elimina (ADR-039), `inworld`
migra a sync-bukkit/sync-fabric sin carpeta permanente. Mover directorios no cambia `moduleId`,
capability ni coordenada de artefacto; los cambios mecánicos se hacen con gate verde separados de
cambios semánticos. `PluginLogger` de `core-api` pasa a `SuiteLogger` sin alias ni adaptador;
`Logger` se descarta por colisión con `java.util.logging` y SLF4J. `SyncSink` pasa a
`SyncConnector` y su capacidad a `sync-connector`, sin alias; `Sync` sigue nombrando el subsistema
(`SyncBus`, `SyncResult`, `SyncListener`) y `SyncConnector` el SPI de conector de borde. `iflow-wasm` conserva nombre y
artefacto `suite-iflow-wasm`; su contrato queda congelado sin WASI, con toolchains libres que emitan
`.wasm`, 256 páginas (16 MiB), 4 MiB de artefacto, una memoria y `start` denegado (ADR-033).

---

## ADR-044 — `storage-core` y `storage`: persistencia de configuración YAML/JSON

**Estado:** Aceptada e implementada (2026-12-19) en el alcance STG-1 aprobado: infraestructura,
runtime, defaults de módulos y primer consumidor `textformatter`. Enmienda la interpretación de
ADR-021 y los contratos genéricos de `storage.md`/`config-schema-v2.2.md`.

**Decisión.** `storage-core` es el contrato neutral (modelo canónico, secciones, esquemas,
validación, recarga y puertos de persistencia, sin formato ni plataforma). El contrato
`me.majhrs16.suite.api.config` se movió a `src/core/storage-core`; `core-api` lo reexpone con
dependencia `api`. `storage` es el módulo que implementa persistencia y selecciona backend YAML o
JSON. Cada módulo conserva su esquema y defaults. Rutas canónicas `config/suite/` y
`config/<module>/`; el host conserva `config/suite/` en YAML; un backend activo por instalación y
la extensión del archivo de módulo depende del backend (`config/<module>/<key>.yml` o `.json`).
`config/storage/config.yml` es bootstrap mínimo siempre YAML, con `backend` y `config-version: 1.0`;
se instala en el primer arranque y bloquea backend desconocido. Sin doble lectura ni migración en
runtime: cambiar de backend exige export/import explícito a ruta nueva y el layout mixto se rechaza.
Lo no representable en JSON (comentarios, anclas/alias, etiquetas, números no finitos) se rechaza con
error explícito, no se degrada; los defaults propiedad de la suite pueden descartar sus comentarios
al convertirse a JSON. La configuración persistida no se borra al desregistrar secciones.

**Implementación verificada.** `SuiteRuntime` publica `StorageService` y lo cierra después de los
módulos; `DefaultConfigInstaller` crea el bootstrap y escribe defaults de módulo en el backend activo;
`textformatter` carga `channels/<canal>` mediante `ConfigStorage` sin importar YAML/JSON; el runtime
carga `config/iflow/grants` por storage. Los codecs son estrictos, la escritura es atómica y la
recarga reemplaza caché solo tras un decodificado válido. Tests cubren equivalencia YAML/JSON,
constructos no representables, backend desconocido/archivo inválido, ausencia de doble lector, rutas
canónicas, recarga atómica, conservación al desregistrar, bootstrap, export/import y conversión de
defaults. Los demás módulos conservan por ahora sus lectores YAML propios: el backend JSON aún no
está probado E2E para ellos y su migración queda pendiente.

---

## ADR-045 — Ingreso sync genérico, origen y anti-eco

**Estado:** Aceptada e implementada (2026-12-19). Enmienda ADR-036 y generaliza ADR-039.

**Decisión.** `SyncBus` ya es bidireccional (`SyncConnector.setListener`/`SyncListener`/`setInboundListener`)
y no se crea otra dirección. Todo ingreso construye `MessageOrigin(sinkBackend, remoteMessageId,
sourceServer)` y entra al pipeline normal por dispatch explícito. En stage sync se excluye el sink de
origen y se entrega a destinos efectivos mediante lista explícita y no vacía; lista vacía es fallo.
Escribir en chat local de Minecraft es entrega local, no reemisión; `outputs` decide solo egress.
Dedup/ACK se definen por capacidad y origen; sin mundo aplica el alcance explícito del backend. El
SPI se llama `SyncConnector` (C0.5), sin alias. Detalle:
`docs/prompts/diseno/sync-ingress.md`.

---

## ADR-046 — Consolidación previa a features nuevas

**Estado:** Aceptada (2026-12-19), como orden de trabajo.

**Decisión.** Ninguna feature nueva comienza antes de completar la consolidación de la base actual
según `docs/prompts/diseno/consolidacion.md`, la skill `consolidar` y el orden de PLAN. La auditoría
agéntica se registra reemplazando `docs/workdir/AUDITORIA.md` y no se mezcla con AUD-1/AUD-2. Los
cambios mecánicos y semánticos se separan. Las ideas futuras se documentan como planes, no como
implementación implícita. La definición de consolidado y la rúbrica de completitud viven en la
especificación; el porcentaje nunca sustituye E2E real ni prueba de producción.

---

## ADR-047 — Contrato congelado de BIOS/XIP y FLOWROM v4 en `iflow-32`

**Estado:** Aceptada e implementada (2026-12-20). Enmienda ADR-041 y fija el contrato de
implementación de BIOS/XIP para `iflow-32`; sustituye en esa línea las reglas de BIOS/ROM de
ADR-037 §5, §8 y §9. No modifica `iflow-16` ni ADR-038.

**Modelo de amenaza.** Activos: integridad del BIOS privilegiado y del firmware/contenedor de
programas, y garantía de que datos de ROM no se ejecutan. Adversario: código guest sin privilegios
o supervisor (incluidos programas, políticas y un BIOS con un fallo de lógica) que puede emitir
cualquier instrucción, acceso de memoria, atómica, CSR o configuración de MMU permitida por la ISA.
No se asume que el guest coopere. El host y el hardware son confianza base; la firma de la ROM y
las allowlists siguen siendo verificación opcional del host fuera del parser. Garantías: el BIOS y
la ROM de programas son inmutables durante la vida de la máquina, no existe alias escribible en
RAM/MMIO, el BIOS es solo supervisor y solo se ejecuta desde su ventana XIP, y la ROM de programas
es solo datos supervisores (nunca ejecutable). Límites explícitos: el BIOS es código privilegiado
confiable una vez arrancado (no hay CFI ni sandbox intra-BIOS); la lectura de firmware por un
supervisor sigue permitida; no hay garantías de canales laterales ni de confidencialidad frente al
host.

**Mapa físico y separación.** La ventana física de firmware sigue siendo de 16 MiB, dividida en
dos regiones sin solapamiento:

- `0x0000_0000–0x00EF_FFFF` (15 MiB): ROM de programas (cabecera, TOC, BOOT, KERNEL, PROGRAM,
  DATA, FONT, CONFIG y firma). Solo lectura y no ejecutable. El host mapea los bytes del
  contenedor hasta `romSize` redondeados a página; la última página se rellena con cero y las
  páginas no respaldadas por la imagen quedan fuera de `isMapped` (`BUS_ERROR`). Los bytes del
  payload BIOS en su `offset` de contenedor se rellenan con cero en esta imagen: el payload BIOS
  solo existe direccionado en su ventana XIP.
- `0x00F0_0000–0x00FF_FFFF` (1 MiB): ventana XIP del BIOS. Solo se mapean los bytes del segmento
  BIOS hasta su tamaño redondeado a página (cero en la última página; páginas no respaldadas son
  `BUS_ERROR`). Es solo lectura, ejecutable y supervisora.

`RomImage` expone por separado `programRomBytes()` y `biosBytes()`; `PhysicalMemory` almacena
`programRom` y `bios` en arrays distintos; `MachineMemory.fromRom()` entrega ambos al construir la
máquina. Un store, atómica o escritura física a cualquiera de las dos regiones produce
`STORE_FAULT`; no hay ruta de escritura ni fallback a RAM.

**Reglas de MMU y ejecución.** Además de las reglas generales de ADR-037 §5, el MMU comprueba la
región del frame en aciertos y fallos de TLB, antes de aplicar permisos de página:

- Frame de ROM de programas: `PTE_U` o `PTE_W` producen falta (`LOAD_FAULT`/`STORE_FAULT` según
  acceso). Cualquier fetch produce `INSTRUCTION_FAULT` aunque el PTE tenga `X=1`: el bit `X` no
  concede ejecución sobre esta región. Las lecturas de datos supervisoras siguen permitidas.
- Frame de BIOS: `PTE_U` o `PTE_W` producen falta; el PTE debe incluir `X=1` para cualquier acceso
  a la ventana XIP (si falta, la falta es de la operación solicitada). Con `R`/`X` y sin `W`/`U`,
  el fetch XIP y la lectura supervisora funcionan; el store falla siempre con `STORE_FAULT`.
- Con MMU apagada, el fetch de instrucción sobre `programRom` falla con `INSTRUCTION_FAULT`; el
  fetch sobre `bios` funciona; el acceso de usuario sin MMU sigue siendo `PRIVILEGE`; los stores
  físicos a ROM/BIOS fallan con `STORE_FAULT`.

**XIP, alineación, coherencia y limpieza.** El arranque usa `resetVector` dentro del rango
`[bios.loadAddress, bios.loadAddress + bios.size)` y ejecuta directamente desde
`0x00F0_0000`; no se copia el BIOS a RAM. `bios.loadAddress` es siempre `0x00F0_0000`, 4 KiB
alineado; el payload y `memSize` son iguales y caben en 1 MiB. El fetch XIP usa las mismas reglas
de dirección de byte y decodificación de la ISA v3, sin cache de instrucciones ni alineación
adicional inventada. La coherencia es la ya existente de TLB: se vacía al cambiar `PTBR`, con
`SFENCE.VMA` y al escribir un frame vivo de page table; las comprobaciones de región se repiten en
cada acierto de TLB. Al cambiar de política o unidad, el kernel guest recopia el programa en RAM y
limpia su pila sin tocar el BIOS; no hay copia del BIOS por unidad ni caché escribible que limpiar.
Cambiar la ROM del host exige una máquina nueva/reinicio, como fija ADR-037 §9.

**Formato FLOWROM v4.** La cabecera mantiene 80 bytes, TOC de 64 bytes, SHA-256 global y por
segmento, `isaVersion = 32`, `abiVersion = 3`, `headerSize = 80`, `tocEntrySize = 64` y
`hashAlgorithm = 1`; cambia `formatVersion = 4`. Límites nuevos: `romSize <= 15 MiB`
(`0x00F0_0000`), todos los offsets de payload/signatura caben en `romSize`, y BIOS tiene
`loadAddress = 0x00F0_0000`, `flags = R|X` sin `W`/`U`, `memSize == size`, `loadAddress + memSize
<= 0x0100_0000`; el `offset` de BIOS en el contenedor es su offset compacto (puede ser distinto de
su dirección) y `resetVector` cae dentro del payload BIOS. Segmentos BOOT/KERNEL/PROGRAM/DATA/FONT/
CONFIG conservan sus reglas de espacio virtual y no pueden cargar datos en la ventana BIOS. Una ROM
con `formatVersion = 3` o cualquier versión distinta de 4 se rechaza con
`UnsupportedFormatException`; no existe lector doble ni migración en runtime. El compilador
`tools/iflow-compiler` emite v4, exige `.section .bios` en `0x00F00000`, emite `memSize == size` y
migra todos los `.flowasm` y `.rom` de fixtures.

**Divergencia `iflow-16` / `iflow-32`.** `iflow-16` no cambia: conserva `.flow` v2/ROM2 y su
layout propio sin BIOS/XIP separado; ambas líneas siguen independientes (ADR-038), sin formato,
loader ni parser compartido. Este contrato aplica solo a `iflow-32`.

**Evidencia de aceptación.** `RomParserTest` cubre v4, rechazo explícito de v3, BIOS fuera de
`0x00F00000`, BIOS mayor de 1 MiB, `memSize` no nulo y datos en ventana BIOS; `PhysicalMemoryV3Test`
cubre regiones separadas, inmutabilidad, snapshot y límites de tamaño; `MmuTest` cubre fetch XIP,
store faults, fetch denegado de ROM de programa, MMU apagada, `PTE_U`/`PTE_W` inválidos y PTE de
BIOS sin `X`; `AssemblerRomIntegrationTest` parsea y decodifica el `.rom` v4 real;
`GuestBootTest` arranca la cadena guest desde el vector BIOS XIP; los tests del compilador cubren
v4, rechazo de v3, validación de BIOS y regeneración determinista de fixtures.

---

## ADR-048 — Configuración en vivo, telemetría y transporte remoto del editor web

**Estado:** Aceptada (2026-12-22); implementación pendiente. No modifica `sync-websocket` ni los
contratos de `SyncBus`/`SyncConnector`; no aprueba dependencias nuevas por sí sola.

### Contexto

PL-5 necesita configurar y observar servidores en caliente desde el editor web sin backend
autoalojado ni servicio de pago, conservando el ZIP local de PL-4 como fallback explícito. La
propuesta inicial dejaba abiertos esquema de hosts, protocolo incremental, topología multi-servidor,
telemetría, autorización, cifrado, límites y cliente del navegador; esas decisiones son necesarias
antes de implementar `C0.2` y sus pruebas de fallo.

Hecho verificado: hoy el editor web solo trabaja con ZIP local y los límites anti-bomba de PL-4;
no existe canal remoto ni esquema `mirrors.yml` implementado. Supuesto: el host Java y el editor
pueden compartir un contrato neutral de edición y telemetría sin reutilizar el broker público desde
`sync-websocket`. Por verificar: latencia, disponibilidad real de brokers y comportamiento bajo red
real quedan para pruebas de integración/E2E posteriores; este ADR no los declara medidos.

### Decisión

1. **`mirrors.yml` estricto.** Vive en `config/web-editor/mirrors.yml` con `config-version: 1.0`.
   Campos obligatorios `id`, `kind` (`relay`/`direct`), `url`, `tls`, `priority`, `enabled` y
   `authRef`; credenciales solo por referencia externa, nunca inline. Un archivo ausente, inválido,
   duplicado o con backend desconocido falla explícitamente, sin lista de emergencia. La recarga
   se evalúa solo al reconectar; no hay vigilancia de archivo ni recarga en caliente.
2. **Dos modos con autorización de aplicación.** Se implementan `direct` y `relay` en el host
   Java/backend cuando la capacidad esté disponible. `direct` es la vía principal confiable y usa
   WSS; `relay` es opt-in para NAT y usa MQTT sobre WebSocket con E2EE. Ambos exigen autenticación
   y autorización de aplicación, además de TLS.
3. **Sincronización incremental y atómica.** Las operaciones se dirigen por ruta de recurso y
   llevan `opId`, `baseHash` y `sha256` del resultado esperado. El emisor envía solo cambios
   incrementales; el receptor aplica de forma atómica y responde conflicto explícito si `baseHash`
   no coincide, sin auto-merge ni sobrescritura silenciosa. `opId` es idempotente por sesión y
   servidor. Esto cubre configuración, grafos y recursos binarios como ROM `FLOWROM`, `.flow` y
   `.wasm`: la edición remota de ROM no reenvía el archivo completo de 64 MiB por cada cambio;
   usa delta/bloques contra `baseHash` y verifica el SHA-256 resultante. El reemplazo completo solo
   ocurre como operación explícita cuando no hay base común o el usuario lo pide.
4. **Topología multi-servidor.** Cada servidor tiene `serverId` estable y `parentId` opcional; los
   mensajes/operaciones llevan esa identidad. El ZIP de suite con varios servidores usa un
   manifiesto de topología y una raíz aislada por servidor; no se aplana un ZIP multi-servidor en
   uno solo. Solo `host-velocity` publica la topología coordinada; un servidor hijo no puede
   inventar ni suplantar la topología de otro.
5. **Telemetría.** Descubrimiento explícito de capacidades; métricas con identidad de instancia,
   unidad, marca de tiempo y muestreo configurable; retención acotada y configurable. Una métrica
   no soportada falla explícitamente; no se inventa ni se presenta como disponible. Por defecto no
   se emiten métricas por línea.
6. **Autorización plural.** Se implementan ambas formas de credencial: permisos granulares
   separados `telemetry.read`, `config.write` y `runtime.control`, y una credencial de
   administrador que concede explícitamente los tres. Ninguna forma omite autenticación; denegación
   por defecto, mínimo privilegio y auditoría de aceptados/rechazados. La credencial admin no es un
   bypass invisible: queda registrada como tal.
7. **Cifrado y secretos.** TLS obligatorio en ambos modos. En `relay`, AES-128-GCM con IV de 12
   bytes por transferencia; la clave y el topic se referencian mediante `authRef`, nunca se
   guardan en `mirrors.yml`. En `direct`, WSS más token de aplicación firmado y de vida corta; TLS
   no sustituye autenticación. La revocación invalida credenciales y limpia suscripciones/topics.
8. **Frames de 16 bits sin techo global de 256 MiB.** El protocolo de transporte usa frames con
   campos de 16 bits para longitud, índice relativo y ventana, con ACK/ventana para reutilizar
   índices; no usa un contador total de 16 bits como techo del ZIP. El tamaño total se acota por
   los límites de PL-4, la cuota de sesión y la validación previa a reservar memoria. Cualquier
   transferencia que exceda el límite de la sesión se rechaza explícitamente antes de aplicar.
9. **Navegador sin MQTT.** El editor web no incorpora cliente MQTT ni dependencia nueva para el
   navegador. Su UI usa únicamente `direct` por WSS en el navegador; `relay` queda fuera del
   navegador y, si se implementa, lo hace el backend Java con contrato explícito. No se reutiliza
   `sync-websocket` como broker público.
10. **Operación acotada.** Timeout por defecto de 10 s configurable; reintentos con backoff y
    máximo explícito; cancelación idempotente; limpieza de topic/suscripción al revocar; cola
    acotada con backpressure explícito; rate limit por principal. Un fallo de red nunca se
    presenta como sincronización correcta: se informa y se ofrece el fallback ZIP de PL-4.

### Consecuencias

**Positivas**

- La edición incremental reduce el tráfico de cambios de ROM/configuración y permite conflicto
  detectable mediante `baseHash`/SHA-256 en vez de sobrescritura.
- La separación `direct`/`relay` y la autorización granular permiten operar servidores expuestos y
  detrás de NAT sin acoplar el editor al broker público.
- El editor web evita la superficie de un cliente MQTT y sus dependencias; el backend Java conserva
  la posibilidad de implementar relay bajo contrato.
- Los límites por sesión y el fallback explícito evitan declarar éxito falso o agotar memoria.

**Negativas**

- El estado de sincronización incremental exige seguimiento de `baseHash`, `opId`, ventanas y
  reconciliación de conflictos; aumenta la complejidad frente a reemplazo completo.
- El navegador no podrá usar `relay` directamente; los casos que lo necesiten quedan limitados a
  `direct` o a un futuro cliente/backend autorizado.
- El protocolo de frames con ventana y la telemetría con retención acotada requieren pruebas de
  pérdida, duplicado, orden, reconexión y presión de memoria.
- La credencial de administrador debe rotarse y auditarse como cualquier credencial; su
  convivencia con permisos granulares exige pruebas de no escalada.

### Alternativas consideradas

1. **Cliente MQTT v5 en el navegador con dependencia fijada frente a framing propio o solo WSS.**
   - Ventajas: habilitaría relay desde el navegador y reutilizaría un protocolo conocido.
   - Limitaciones: añade dependencia/licencia/superficie CSP y obliga a auditar el cliente WebSocket;
     el framing propio multiplica riesgo de interoperabilidad.
   - Evaluación: se descarta para el navegador y se elige `direct` WSS; el relay queda como
     capacidad opcional del backend Java, no como dependencia del editor.
2. **Techo total derivado de 16 bits para ZIP de red.**
   - Ventajas: implementación simple y cota fija fácil de verificar.
   - Limitaciones: impediría transferencias mayores y acoplaría el límite al contador de frames.
   - Evaluación: se descarta; se usan frames de 16 bits con ventana/ACK y límites explícitos de
     PL-4/cuota de sesión, sin techo global derivado de 16 bits.
3. **Reemplazo completo de archivo/ROM en cada edición.**
   - Ventajas: no requiere delta ni estado de base.
   - Limitaciones: reenviar ROM de 64 MiB por cambio es inaceptable en red y agrava conflictos.
   - Evaluación: se descarta como camino normal; solo se admite como operación completa explícita.
4. **Un único token administrador o solo permisos granulares.**
   - Ventajas: un solo modelo reduce código de autorización.
   - Limitaciones: el token único impide delegar lectura sin edición; solo granular complica el
     arranque administrativo.
   - Evaluación: se implementan ambos de forma plural, con auditoría y denegación por defecto.

### Implementación y evidencia pendiente

`C0.2` debe crear el contrato neutral, esquema/validación de `mirrors.yml`, protocolo incremental
con pruebas de conflicto/idempotencia, autorización y auditoría, telemetría con capacidades
explícitas, topología multi-servidor, límites por sesión y fallback ZIP; además debe cubrir
pruebas de fallo y documentación de módulo. Ninguna capacidad de este ADR se considera implementada
hasta que existan código, tests y gate verde.

---

## ADR-049 — Presencia sync por `HOST`, cachés coherentes, partición ext4 y editor de nodos estructurado

**Estado:** Aceptada (2026-12-22); implementación pendiente. Fija decisiones para `PL-6`/`C0.3`;
no modifica por sí sola `docs/prompts/` ni los contratos congelados ADR-037/ADR-047. Cualquier
cambio de ISA, ABI, layout de ROM o semántica de memoria exige la enmienda contractual
correspondiente antes de implementar.

### Contexto

`PL-6` agrupa cuatro decisiones estructurales que bloqueaban la consolidación: presencia dinámica
de sync en las dos líneas iFlow, modelo de cachés L1/L2, almacenamiento persistente en `iflow-32`
y compilación de grafos con bucles y condicionales en el editor web. Las propuestas iniciales
están en `docs/workdir/PLAN.md` §PL-6; este ADR registra las decisiones aprobadas y su plan de
fases.

**Hechos verificados.** El contrato congelado de `iflow-32` fija TLB coherente con page table
(`docs/prompts/diseno/iflow-32-contract.md:236-240`), `SFENCE.VMA` por core con IPI manual para
invalidar otros cores (`:373-377`), `FENCE` como barrera observable (`:358`), bit estático de sync
en `SYSINFO.FEATURES` (`:260-263`) y, en el estado previo a este ADR, ausencia de cachés de datos
(`:360`). El editor web exporta el grafo dentro de `rules.yml`
(`src/tools/web-editor/js/model.js:341-350`) y hoy usa nodos planos sin un bloque de bucle
estructurado ni salidas condicionales explícitas.

**Supuestos y límites.** El diseño asume que el guest valida y usa ext4 mediante un contrato de E/S
que se definirá en la fase de implementación; no se asume memoria normal ni XIP para la partición.
No hay métricas de rendimiento de caché ni corpus real de grafos en este ADR. **Por verificar:**
rendimiento de las cachés, integración del guest con ext4, compatibilidad de herramientas externas
sin tabla de particiones y revisión legal/patentes de FAT32. Todo lo no probado queda
**desconocido** hasta sus pruebas; el E2E real sigue en `E2E.1`.

### Decisión

#### 1. Presencia de sync por `HOST` (`B1`)

1. Se expone **consulta dinámica explícita por `HOST` y capacidad/estado en el envelope**. La
   disponibilidad se revalida en cada llamada; no se infiere por existencia de módulo, directorio
   ni configuración. El bit estático de `SYSINFO.FEATURES` puede anunciar soporte de la capacidad,
   pero no sustituye la consulta de disponibilidad ni la lista de superficies.
2. Sin backend o sin bus, la consulta devuelve ausencia explícita y la invocación/acción devuelve
   `UNSUPPORTED` o `DENIED` según corresponda. No hay fallback local, no-op ni éxito falso.
3. `iflow-16` e `iflow-32` aplican la misma semántica de presencia y fallo, adaptando nombres y
   estados a ABI v2 y v3. La consulta de superficies no concede por sí sola `sync.invoke`; las
   capacidades existentes se conservan.

#### 2. Cachés L1/L2 (`B2`)

Se distingue «caché L1/L2» de los niveles de page table homónimos.

1. **Topología.** L1 separada de instrucciones y datos por core y L2 unificada compartida por VM.
   `iflow-16` tiene un único vCPU por diseño, por lo que conserva un par L1 y una L2; `iflow-32`
   tiene L1 por core y L2 compartida. ROM de programa, BIOS, almacenamiento persistente y MMIO
   nunca se cachean.
2. **Geometría.** Línea de 64 B. Por defecto: `iflow-16` con L1I/L1D de 4 KiB 2-way y L2 de
   16 KiB 4-way; `iflow-32` con L1I/L1D de 32 KiB 4-way y L2 de 256 KiB 8-way. Los tamaños son
   configurables al compilar con límites y alineación validados; una configuración inválida falla
   explícitamente.
3. **Política y coherencia.** Write-through y no-write-allocate; RAM es la copia autoritativa y
   las etiquetas son físicas. Las atómicas se resuelven en RAM e invalidan la línea en todas las
   cachés; `FENCE` drena y ordena operaciones observables e invalida copias obsoletas; `SFENCE.VMA`
   solo vacía la TLB del core y conserva el modelo existente de IPI/shootdown manual. Las
   escrituras a memoria ejecutable invalidan L1I en todos los cores antes de un fetch posterior.
   Snapshot o apagado detienen todos los cores; al no haber líneas sucias write-back, no existe
   flush opcional de datos que pueda omitirse. La coherencia secuencial de ADR-037 se conserva.
4. **Compatibilidad contractual.** El contrato congelado de `iflow-32` dice hoy que no hay cachés
   de datos (`iflow-32-contract.md:360`). La implementación de esta sección requiere enmienda
   explícita de ADR-037/contrato delegado y pruebas de coherencia, atómicas, MMIO, `FENCE`,
   auto-modificación, snapshot y multicore; hasta entonces no se implementan cachés.

#### 3. Partición persistente y ejecutables (`B3`)

1. **Formato.** Solo `ext4` para la línea 1.0. FAT32 se declara explícitamente no soportado hasta
   completar revisión legal/patentes; si se aprueba después, se incorpora como módulo separado, no
   como lector doble ni formato alternativo silencioso.
2. **Layout.** Sector 0 reservado estilo MBR sin tabla de particiones; la partición `ext4` empieza
   después, alineada a 4 KiB. Su tamaño es independiente de BIOS, firmware y ROM de programa; el
   SO, kernel y bootloader viven como archivos dentro del sistema de archivos. El tamaño se
   configura al compilar/editar en bytes con alineación de 4 KiB y límites derivados del espacio
   ROM; el editor y el compilador rechazan explícitamente si no cabe o solapa BIOS/ROM.
3. **Ejecutables y E/S.** Los ejecutables son archivos definidos cargados en RAM con ABI explícita
   y W^X; no se ejecutan por XIP ni directamente desde la partición. El almacenamiento queda fuera
   de las cachés; las escrituras pasan por la imagen de respaldo del host con journal `ext4` y los
   errores de E/S se propagan de forma explícita. La interfaz concreta de E/S de la partición
   (servicio `HOST` dedicado o dispositivo) queda pendiente de contrato derivado antes de
   implementar; no se expone como RAM normal ni se asume un default silencioso.

#### 4. Editor de nodos estructurado (`B4`)

1. **Primitivas.** Un único bloque de bucle estructurado con variantes para `for` sobre arrays,
   `while (i < N)`, `while (i > N)` y rangos, más un bloque condicional con salidas explícitas
   `true`/`false`. Las aristas representan dirección lógica.
2. **Compilación.** El grafo se compila de forma determinista a fuente/ROM canónica de `flow`
   mediante un IR neutral versionado; la compilación falla cerrada antes de generar salida. No hay
   intérprete de grafo en runtime.
3. **Validación previa.** Antes de compilar se validan IDs, aristas huérfanas, ciclos permitidos
   solo dentro de bucles, tipos de puertos, alcance y límites de anidación/nodos; los errores
   identifican nodo o arista y no producen salida parcial.
4. **Formato guardado.** El nuevo documento de grafo usa versión `1.0`; el formato anterior se
   rechaza con error explícito. No hay lector doble, migración silenciosa ni compatibilidad
   automática pre-1.0.

### Consecuencias

#### Positivas

- La consulta dinámica evita declarar sync disponible por presencia de módulo o por un bit
  estático; el fallo explícito impide no-ops y éxito falso.
- Write-through y no-write-allocate eliminan líneas sucias y reducen el estado necesario para
  snapshot, MMIO y atómicas; las etiquetas físicas desacoplan la caché de cambios de traducción.
- Separar `ext4` de BIOS/firmware con validación de tamaño y cargar ejecutables en RAM con W^X
  evita solapamientos y ejecución directa desde almacenamiento; el journal y los errores
  explícitos hacen visible el fallo de E/S.
- El bloque de bucle único y las salidas `true`/`false` modelan control estructurado sin nodos
  ad-hoc; la validación previa y el IR versionado hacen el resultado determinista y testeable.
- Romper el formato de grafo ahora evita deuda de doble lector y migraciones implícitas antes de
  1.0.

#### Negativas

- Write-through/no-write-allocate puede aumentar tráfico hacia RAM y latencia de escritura;
  además exige invalidar copias en todos los cores y probar la coherencia con atómicas y MMIO.
- La geometría configurable añade superficie de validación y costes de memoria; L1 por core y L2
  compartida complican las pruebas multicore y de auto-modificación.
- `ext4` exclusivo reduce compatibilidad con herramientas que esperan FAT32; el layout sin tabla
  de particiones y el contrato de E/S pendiente son costes de integración. FAT32 no desaparece
  como posibilidad, pero queda pospuesto y fuera de 1.0.
- El nuevo formato de grafo invalida grafos guardados; el compilador determinista, el IR y las
  validaciones exigen implementación y suites nuevas.

### Alternativas consideradas

1. **Solo capacidad estática en el envelope o inferencia por módulo.**
   - Ventajas: menor coste de consulta y menos superficie ABI.
   - Limitaciones: un módulo instalado o un bit estático no garantiza bus/backend activo ni
     superficies disponibles; puede producir éxito falso.
   - Evaluación: descartada; se exige consulta dinámica y estado explícito en el envelope.

2. **Caché write-back/write-allocate con snooping MESI.**
   - Ventajas: mejor rendimiento de escritura y menor tráfico en cargas con localidad.
   - Limitaciones: requiere protocolo de coherencia, líneas sucias, flush en snapshot y más casos
     de carrera con atómicas, MMIO y `FENCE`.
   - Evaluación: descartada para esta fase; se elige write-through/no-write-allocate para hacer
     emerger la coherencia de un modelo más simple y verificable.

3. **Soportar `ext4` y FAT32 a la vez.**
   - Ventajas: mayor compatibilidad de intercambio con herramientas de escritorio.
   - Limitaciones: FAT32 tiene incertidumbre legal/patentes y añadiría un segundo formato,
     validaciones y pruebas de compatibilidad antes de 1.0.
   - Evaluación: descartada; solo `ext4` queda aprobado y FAT32 se rechaza explícitamente hasta
     revisión legal y eventual módulo separado.

4. **Tabla de particiones estándar o XIP desde la partición.**
   - Ventajas: familiaridad con herramientas MBR/GPT y ejecución sin copia a RAM.
   - Limitaciones: más parsers y superficie de ataque; el XIP sobre almacenamiento persistente
     dificulta W^X, coherencia y separación de ROM/BIOS.
   - Evaluación: descartadas; se elige sector 0 reservado sin tabla y carga de ejecutables a RAM
     con ABI explícita.

5. **Conservar el formato de nodos actual o auto-migrarlo.**
   - Ventajas: continuidad de grafos guardados y menos trabajo de UI.
   - Limitaciones: perpetúa nodos planos sin bucles estructurados y añade lector doble o
     migración silenciosa, contraria a la regla pre-1.0.
   - Evaluación: descartada; se declara versión nueva `1.0` incompatible y rechazo explícito.

### Plan de implementación y evidencia pendiente

1. **Contrato y paridad sync:** enmienda/actualización del ABI aplicable, consulta dinámica y
   superficies, fallo `UNSUPPORTED`/`DENIED` sin bus; tests de contrato en `iflow-16` e `iflow-32`.
2. **Cachés:** enmienda contractual de ADR-037, geometría configurable validada, caché L1/L2 y
   tests de coherencia secuencial, atómicas, MMIO, `FENCE`, `SFENCE.VMA`/IPI, auto-modificación,
   snapshot y multicore.
3. **Partición persistente:** layout y validación de tamaño en editor/compilador, contrato de E/S
   pendiente, journal/errores, cargador de ejecutables RAM/W^X y tests de límites/desbordamiento;
   FAT32 queda fuera y debe fallar como no soportado.
4. **Editor:** modelo de grafo versionado `1.0`, bloque de bucle/condicional, IR neutral,
   compilador determinista, validación fail-closed y pruebas de rechazo del formato anterior.

`C0.3` no se declara implementado hasta que cada fase tenga código, tests, documentación y gate
verde. El E2E real en plataformas y el rendimiento bajo carga permanecen **desconocidos** hasta
`E2E.1` y mediciones específicas.
