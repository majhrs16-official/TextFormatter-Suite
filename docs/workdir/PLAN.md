# PLAN — TextFormatter Suite

> **Obligatorio leer y seguir [La Filosofía](/docs/prompts/contexto/philosophy.md)** antes de trabajar en este documento o en el código.
>
> Documento vivo: conserva **estado operativo y trabajo activo**. Las decisiones estructurales viven
> en `docs/workdir/ADR.md`; las especificaciones, en `docs/prompts/`. El historial cerrado vive en Git.
>
> Última actualización: 2026-12-22.

## Estado operativo

Base **1.0** en régimen pre-release: no hay versión estable ni producción. Los artefactos usan
`1.0.0` y los YAML `config-version: 1.0`. El E2E real en Spigot/Paper, Fabric y Velocity se ejecuta
después de `1.0.0`; los fallos beta se corrigen en la línea beta.

Gate vigente:

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew build checkArchitecture checkLocks --no-daemon
cd src/tools/web-editor && npm run check
git diff --check
```

Estado verificado:

- **`iflow-16`:** línea de 16 bits cerrada funcionalmente. `.flow` v2 es una imagen ROM2 con cabecera,
  TOC, segmentos tipados, hash SHA-256 y little-endian único en cabecera, TOC, instrucciones,
  inmediatos, direcciones, constantes, memoria y MMIO. `FLOW`/`ROM2` son firmas de bytes; compilador,
  desensamblador, editor y parser comparten el mismo layout, sin lector big-endian ni migración en
  runtime.
- **`iflow-32`:** línea activa de 32 bits. Dispone de loader, hub/Router, kernel persistente,
  datos/bss, load addresses arbitrarias, aislamiento por unidad, bus de eventos con políticas,
  contexto y trabajo en paralelo sobre cores secundarios, y scheduler guest con round-robin. La
  suite y el gate están verdes.
- **`iflow-wasm`:** contrato, runtime, router con SHA-256 y hot-reload implementados; paridad de
  contrato v3 con `iflow-32`, matriz ejecutable y entrega N de `Formats` cubiertas.
- **Pipeline y sync:** `outputs`/`outputs-parallel` implementados con precedencia mensaje → suite →
  default y cobertura de `OutputPlanResolverTest`, `ConfigLoaderTest` y `PipelineEngineTest`. Las
  superficies nativas de `sync-discord`, `sync-telegram`, `sync-http`, `sync-websocket`,
  `sync-socket`, `sync-bukkit` y `sync-fabric` están publicadas. La federación Velocity de ADR-039
  está implementada en código y tests automatizados (fases 1–6): puertos neutrales en `core-api`,
  `MessageCodec` lossless, retiro del sink/plugin viejo y del default `* -> chat.hub`,
  `sync-velocity-core` (frame `TSV1`/HMAC/replay, envelopes estrictos, dedup multi-mundo,
  reintentos, ledger atómico y motores proxy/backend), `host-velocity` (bootstrap `SuiteRuntime`,
  `PlatformPorts`, transporte real con origen `ServerConnection`, entrega local y permisos
  fail-closed), `sync-velocity-proxy` y `sync-velocity-client` con configuración estricta separada
  y adaptadores neutrales de transporte/directorio en `sync-bukkit`/`sync-fabric`. Las pruebas
  cubren configuración/seguridad, motores proxy↔dos backends con transporte fake, rutas,
  `WORLD_QUERY`, dedup, ACK local, NACK en `DOWN`, `RESULT`/`RESULT_ACK`, restart y adaptador
  Bukkit; los defaults y distribuciones de los tres artefactos se empaquetan. El E2E real con
  Velocity/Paper/Fabric y la prueba directa de adaptadores Fabric sin dependencias nuevas siguen
  fuera de verde hasta E2E.1.
- **Plataformas:** Spigot/Paper solo tiene un smoke test; Fabric compila y ejecuta el probe. El
  plugin/sink Velocity viejo fue retirado; `host-velocity`, `sync-velocity-proxy` y
  `sync-velocity-client` compilan y sus motores tienen tests automatizados (transporte fake), pero
  no hay E2E real con Velocity/Paper/Fabric. Cualquier combinación no listada es **desconocida**.
- **Bootstrap y manager (ADR-042/ADR-043):** taxonomía `/src` y nombres `host-*` aplicados. El
  JAR del host contiene bootstrap mínimo y seed embebido `manager-spi`/`manager-core`/`manager-apt`
  con `SHA256SUMS`, sin features, con relocalización, servicios fusionados, build reproducible y
  guard de empaquetado. El arranque prioriza manager instalado validando estado/hashes; fallo
  instalado es explícito y nunca cae al seed. Actualizaciones de manager o `host-*` usan las etapas
  normales y quedan `RESTART_REQUIRED`.
- **Configuración modular (ADR-044, STG-1/STG-2):** `storage-core` (contrato neutral con
  `api.config`, `ConfigDocument` y puertos) y `storage` (codecs YAML/JSON estrictos, bootstrap
  `config/storage/config.yml`, rutas canónicas, escritura atómica, export/import y rechazo de layout
  mixto) implementados y enlazados al runtime. `SuiteRuntime` publica `StorageService`;
  `DefaultConfigInstaller` instala defaults con el backend activo y todos los consumidores de
  configuración modular usan `ConfigStorage`: `textformatter`, `chattranslator`, `sync-common` y
  consumidores `sync-*`, `sync-velocity-*`, `observability`, `iflow-firewall`, `iflow` (hub),
  `presets`, `extension-api` e `iflow-32` (adaptador de integración fuera de los bloques VM). Los
  documentos canónicos usan la extensión del backend activo; cada documento escribible declara
  `config-version: 1.0` y los presets personalizados/exportados lo incluyen. Host `config/suite/`,
  bootstrap `config/storage/config.yml`, configuración propia del manager, `storage.yml` de idiomas
  y el binario `policy.flow` no son documentos de configuración modular. La independencia JSON
  está cubierta por tests enfocados por consumidor; el E2E real de backend JSON sigue en `E2E.1`.
- **Bloques VM (VM-1, ADR-040):** los bloques de hardware de `iflow-16` (ISA, ejecución, IRQ,
  memoria, vídeo) y `iflow-32` (ISA/ALU/CPU, memoria/MMU/MMIO, ejecución, ROM) no importan tipos
  del runtime de la suite; `VmCoreIsolationTest` lo verifica en cada línea. La CPU 16 depende de
  los puertos `HostCallPort` y `VmDebug`, con adaptador de logger en la capa de integración; las
  configuraciones de watchdog y cores de 32 viven como registros neutrales en `execution/v3` y su
  adaptador `Iflow32Config` en la capa de integración valida la versión a través de `storage-core`,
  fuera de los bloques VM. Existen tests de bloque, de integración raw de hardware y de la línea 32
  sin runtime de suite;
  ROM/loader y dispositivos conservan sus contratos y pruebas propias.
- **BIOS/XIP (VM-2, ADR-047):** `iflow-32` implementa `FLOWROM` v4 con ROM de programas y BIOS
  separados: programa en `0x0000_0000–0x00EF_FFFF` (solo lectura, datos supervisores, sin fetch) y
  BIOS XIP en `0x00F0_0000–0x00FF_FFFF` (R/X, supervisor, inmutable). `RomParser` rechaza v3 y
  expone `programRomBytes()`/`biosBytes()`; `PhysicalMemory`/`MachineMemory`/`Mmu`/`CoreMemory`
  imponen la separación con MMU encendida y apagada, stores/atómicas fallan y la TLB conserva la
  coherencia. El compilador emite v4, exige BIOS en `0x00F00000`, migra fixtures `.flowasm`/`.rom`
  y `iflow-16` permanece sin cambios. Tests de parser, memoria, MMU, integración del ensamblador,
  arranque guest y validador TypeScript cubren el contrato y el rechazo explícito del layout
  anterior.
- **Ingreso sync (SYN-1, ADR-045):** `MessageOrigin(sinkBackend, remoteMessageId, sourceServer)`
  vive en `core-api` y se propaga inmutable; `SyncListener.onMessage` devuelve `SyncResult` y los
  conectores reconstruyen el origen y propagan ACK/NACK. El ingreso despacha por el pipeline
  `route -> format -> sync`; el stage terminal excluye el sink de origen, fuerza la entrega local y
  usa `deliverTo` con lista explícita no vacía. Dedup/ACK por origen y mundo (o alcance del backend
  sin mundo), NACK explícito por pipeline no listo, backend local ausente/fallido o resultado vacío.
  `SyncSink` conserva su nombre; el renombrado a `SyncEndpoint` queda para el cambio de nombres
  acordado, sin alias. El sink `velocity` viejo fue retirado en la fase 1 de ADR-039.
- **Cobertura:** objetivo ≥ 70 % en producción y ≥ 90 % en SPI/API pública. El snapshot y los gaps
  vigentes se regeneran con `tools/project-metrics/`.
- **Auditoría vigente:** `docs/workdir/AUDITORIA.md` contiene la auditoría agéntica vigente; las
  revisiones manuales AUD-1/AUD-2 siguen pendientes de revisión humana.

## Trabajo activo

| ID | Estado | Siguiente acción | Bloqueo | Referencia |
|---|---|---|---|---|
| **PL-4 — decisiones** | Editor web implementado, incluidos v2, `FLOWROM` v4 y `.wasm`; exclusiones v3 resueltas | Recalibrar límites anti-bomba | Requiere datos reales | ADR-036, ADR-047, PL-4 |
| **PL-5 — config en vivo** | Propuesta, sin ADR aceptado | Cerrar esquema, protocolo y autorización | Ninguno; requiere ADR aceptado | Propuesta PL-5 |
| **PL-6 — caches/persistencia** | Etapa 1 en curso | Cerrar coherencia, ext4/FAT32 y editor de nodos | Revisión legal y modelo de memoria | Propuesta PL-6 |
| **AUD-1/AUD-2** | Pendientes | Revisión manual función por función | Humano; no la ejecuta un agente | `AUDITORIA.md` |
| **TF-012 — integración web/E2E** | Parcial: `npm run check` incluye `test:integration`; fixture `.flow` actualizado a ROM2 y suite de integración verde; E2E real permanece en E2E.1 | E2E real posterior a `1.0.0` | Release `1.0.0` | AUDITORIA TF-012, ADR-034 |
| **E2E.1** | Pendiente | E2E real posterior a `1.0.0` | Release `1.0.0` | ADR-034 |

### Programa de consolidación — planes activos

El orden vigente es: **consolidación total `C0` → nuevas features `NF-1`…`NF-8` → release
`1.0.0` → E2E.1**. Ninguna feature de `NF-*` inicia antes de completar `C0`. La consolidación es
auditoría de código, contratos e interconexión; no equivale al E2E real de plataformas, que se
mantiene posterior a `1.0.0` según ADR-034 y no sustituye el gate automatizado.

#### C0 — Consolidación total (prerrequisito bloqueante)

| ID | Trabajo | Dependencia / bloqueo | Referencia |
|---|---|---|---|
| **C0.1** | Cerrar PL-4: recalibrar límites anti-bomba del editor con datos reales y congelarlos | Requiere datos reales | PL-4, ADR-036 |
| **C0.2** | Cerrar PL-5: ADR, esquema, protocolo, autorización, telemetría, multi servidor, UI y fallback ZIP | Requiere ADR aceptado y pruebas de fallo | PL-5 |
| **C0.3** | Cerrar PL-6: ADR y plan de caches, presencia de sync por `HOST`, partición persistente y editor de nodos | Revisión legal ext4/FAT32 y modelo de memoria | PL-6 |
| **C0.4** | STG-2 completado en código y tests enfocados: consumidores restantes migrados a `ConfigStorage`/`StorageService` con cobertura JSON; E2E real de backend JSON sigue en `E2E.1` | Contrato `storage` vigente (ADR-044) | §6.3, ADR-044 |
| **C0.5** | Cerrar nomenclatura y deuda contractual: `PluginLogger`→`SuiteLogger`/`Logger`, `SyncSink`→`SyncEndpoint` si se aprueba, nombre/artefacto/WASI/límites de `iflow-wasm` | ADR/plan aprobados; sin aliases ni lectores dobles | §8.3, deuda de `PLAN.md` |
| **C0.6** | Cerrar auditoría integral de todo el repo usando `AUDITORIA.md` como inventario: incoherencias, stubs/no-ops, completitud razonada por módulo (funciones críticas, UI/UX, estabilidad, consolidación interna y con otros módulos, preparación para escala tipo Hypixel), skill `@consolidar` como base, P0/P1 en cero, AUD-1/AUD-2 manuales, rúbrica con evidencia, ADR/PLAN/docs sincronizados y gate verde | Revisión humana para AUD-1/AUD-2 | §11, ADR-034, ADR-046 |
| **C0.7** | Verificar filosofía y contexto: sin carga automática de ADR en compactación (C15) y revisión de huecos en `philosophy.md` (casos límite, pragmas, estilos de desarrollo, pautas generales) | Solo lectura de `docs/prompts/`; cualquier cambio exige autorización explícita | §1.3, C15 |

**Criterio de salida de `C0`:** todas las filas cerradas con evidencia, `./gradlew build
checkArchitecture checkLocks --no-daemon`, `npm run check` y `git diff --check` verdes; sin deuda
P0/P1 abierta ni decisiones estructurales pendientes que cambien los contratos de `NF-*`.

#### Cobertura de `new-features.md` ya satisfecha por la base actual

Sin trabajo nuevo, salvo verificación de regresión en `C0`/`NF-8`: §1 filosofía, C15/C16 y
eliminación de la carga automática del ADR en compactación (la revisión de huecos queda en `C0.7`);
§2 separación de bloques VM y BIOS/ROM (ADR-040/ADR-041/ADR-047); §5 nicho de texto mantenido y
expansión genérica descartada (otras suites con nichos propios), con JAR host de bootstrap + seed
`manager`/`apt`/`dpkg` embebido y sin features (ADR-042/ADR-043); §6 infraestructura `storage` y
`config/storage/config.yml` (ADR-044; migración/inconsistencias YAML-JSON en `C0.4`); §8.1–8.2
nombres `sync-bukkit`/`host-*` (ADR-043; la compatibilidad estricta CraftBukkit se verifica en
`NF-2`); §9 taxonomía `/src` (ADR-043); §11 skill `@consolidar` y auditoría agéntica como base de
`C0.6`; §7 la primitiva Inworld ya vive en `sync-bukkit`/`sync-fabric` (ADR-043), su absorción
completa queda en `NF-2`; §13 y §14 son relaciones y dirección ya reflejadas en dependencias y
compuertas.

#### Fases de nuevas features (después de `C0`)

| ID | Alcance | Depende de | ADR/contrato exigido antes de codificar | Pruebas, gate y E2E |
|---|---|---|---|---|
| **NF-1** | Sync: definir primero el alcance teórico completo, luego la abstracción común de proveedores, descubrimiento de capacidades, separación transporte/dominio y selección explícita por configuración (§3.3–3.4) | `C0` | ADR de alcance, capacidades y modelo de proveedores Sync | Contratos, dobles, matriz de capacidades y `checkArchitecture`; sin E2E externo |
| **NF-2** | Capacidades ampliadas de Minecraft en Bukkit/Fabric (carteles, libros, chat, tab list, scoreboards, MOTD, nametags, actionbar, bossbar y elementos persistentes), absorción total de Inworld y compatibilidad estricta CraftBukkit (§3.1, §7, §8.1) | `NF-1` | ADR de capacidades de mundo Minecraft y retiro de duplicados Inworld | Tests de contrato y adaptadores con dobles; E2E real Spigot/Paper/Fabric en `E2E.1` |
| **NF-3** | Plataformas sociales: Discord, Telegram, sockets/transportes y proveedores futuros con capacidades reales sin equivalencia fingida (§3.2) | `NF-1` | ADR de capacidades por proveedor y matriz de soporte/errores | Fakes de transporte/API por proveedor y contrato de fallo explícito; integración real con credenciales opt-in antes de declarar `probado`; E2E.1 para la matriz de plataformas |
| **NF-4** | ChatTranslator: SPI común y módulos separados para Google Cloud, Bing/Microsoft, DeepL, Yandex y llama.cpp; en llama.cpp, prompt en inglés con restricciones estrictas y validación de salida/estructura; panel CT5 (§4) | `C0`; panel CT5 depende de `NF-5` | ADR de SPI de traducción, credenciales/cuotas, formatos y backend llama.cpp | Pruebas deterministas con dobles HTTP/locales, placeholders/etiquetas, errores/cuotas y validación de salida LLM; prueba real opt-in con credenciales antes de declarar `probado`; E2E.1 |
| **NF-5** | Web Editor independiente de Manager, contrato/servicio de edición compartido, UI de PL-5 y relación con editor in-game (§10.1–10.2) | `C0` (PL-5); panel CT5 con `NF-4` | ADR de independencia y contrato de edición | Tests de contrato, integración con hosts falsos, `npm run check` y seguridad/autorización; E2E real de navegador/Velocity en `E2E.1` |
| **NF-6** | iFlow como orquestador de operaciones sobre Sync mediante servicios de integración externos; VM agnóstica (§3.5, §13.1) | `NF-1`, `NF-2`, `NF-3` | ADR de integración iFlow–Sync/HOST sin imports de suite en VM | Tests de integración con host/Sync falsos, `VmCoreIsolationTest` y paridad aplicable; E2E real en `E2E.1` |
| **NF-7** | Editor gráfico in-game Minecraft 1.21: spike go/no-go y luego resource/texture packs, UI, cámara, estado y representación/embebido de Web Editor en una pantalla de Minecraft (§12) | `NF-5`, `NF-2`; gate go/no-go | ADR del spike go/no-go y, si GO, ADR de editor in-game | Spike con evidencia de interacción, estado, cámara/restauración, resource packs y límites de protocolo; si GO, tests de estado/acciones y E2E manual real en `E2E.1`; si NO-GO, ADR explícito y retiro documentado del alcance, sin stubs |
| **NF-8** | Integración final pre-`1.0.0`: contratos cruzados, documentación/wiki, matriz de features y gate de release | `NF-1`…`NF-7` o NO-GO explícito | Actualización de ADR/PLAN/wiki; sin contrato nuevo | Gate completo, revisión de completitud con evidencia, P0/P1 en cero y estado E2E declarado honestamente; luego `1.0.0` y `E2E.1` |

**Orden de ejecución recomendado.** `C0` bloquea todo. Después: `NF-1`; luego `NF-2`, `NF-3` y
`NF-4` pueden avanzar en paralelo con dueños y gates independientes; `NF-5` puede iniciar su parte
no dependiente de `NF-4` una vez cerrado `C0`; `NF-6` espera `NF-1`–`NF-3`; `NF-7` inicia su spike
tras `C0` y solo implementa con `NF-5`/`NF-2` cerrados y ADR GO; `NF-8` cierra la integración.

**Criterio común de cierre por feature.** ADR/contrato aceptado, implementación sin stubs/no-ops/
aliases, tests nuevos y de regresión verdes, documentación de módulo/wiki actualizada, gate completo
verde y estado E2E declarado. Un proveedor o plataforma sin evidencia real queda **desconocido**,
nunca `probado` por usar dobles.

## PL-4 — decisiones abiertas del editor

El editor web importa/exporta la suite completa, gestiona ROM, valida YAML y conserva archivos
opacos. Soporta `.flow` v2 de `iflow-16`, `FLOWROM` v4 de `iflow-32` (ADR-047) y `.wasm` v1;
detecta el tipo de `.flow` por ruta o magic, y desensambla solo el código de usuario en v2 y los
segmentos `PROGRAM` en v4, excluyendo firmware, BIOS, bootloader, kernel y datos del listado.
Queda una decisión:

- **Límites anti-bomba:** baseline provisional de 100.000 entradas, 1 GiB total, 256 MiB por archivo
  y ratio 500:1 solo por encima de 1 MiB. Se recalibra con carpetas reales antes de congelarlo. Los
  límites viven en código, no en YAML.

Los grafos desde ROM están resueltos: el proceso inverso usa desensamblado y CFG, no metadatos de
grafo dentro de la ROM.

## PL-5 — configuración en vivo, telemetría y relay ZIP E2EE

**Estado:** propuesta revisada (2026-11-16). No hay ADR aceptado ni contrato vigente; no autoriza
dependencias nuevas. Origen: `docs/prompts/diseno/web-editor-transmission.md`, que no se modifica.

**Objetivo.** Permitir que el editor web configure y observe servidores en caliente sin backend
autoalojado ni servicio de pago. La vía primaria transporta solo cambios y consultas; el ZIP de PL-4
queda como fallback offline y como intercambio explícito de una suite completa.

**Diseño propuesto.**

1. **Hosts en configuración, nunca hardcodeados.** La lista vive en
   `config/web-editor/mirrors.yml` con `config-version: 1.0`. Un archivo ausente o inválido falla de
   forma explícita; no hay lista de emergencia.
2. **Dos modos.** `relay` usa brokers públicos MQTT sobre WebSocket con E2EE; `direct` usa WSS
   contra el plugin Velocity. El navegador bajo HTTPS solo intenta WSS para evitar *mixed content*.
3. **Sincronización incremental.** Operaciones por archivo o ruta con hash/versión base; aplicación
   atómica, conservación de comentarios y detección de conflictos. El ZIP completo solo se usa para
   la primera carga o para exportación/importación explícita.
4. **Acciones y telemetría.** Petición/respuesta y suscripciones para estado de la máquina iFlow,
   CPU virtual, RAM, núcleos, quantum/watchdog y journal. Una métrica no soportada falla de forma
   explícita; no se inventa.
5. **Jerarquía multi servidor.** En `direct`, Velocity coordina servidores hijos y publica topología.
   Bungee solo se soporta si se implementa de forma explícita.
6. **Seguridad y autorización.** En `relay`, AES-128-GCM con IV de 12 bytes y código de 48 hex; topic
   y clave son secreto portador. En `direct`, TLS no sustituye autenticación de aplicación.
   Consultar telemetría, editar configuración y ejecutar control son permisos distintos, con
   fail-closed y auditoría.
7. **Fallback explícito.** Si el canal no está disponible, se usa el ZIP de PL-4; se reporta y nunca
   se presenta como sincronización en vivo correcta.
8. **ZIP de uno o varios servidores.** El ZIP normal representa un servidor, pero el esquema debe
   admitir jerarquía multi servidor. No se añade lector doble ni se reinterpreta un ZIP de un
   servidor como multi servidor.

**Decisiones abiertas.**

- Esquema de `mirrors.yml`: `id`, `kind` (`relay`/`direct`), URL, TLS, prioridad, `enabled` y
  credenciales por referencia; recarga inmediata o solo al reconectar.
- Relay frente a directo: SLA, autenticación, autorización y protección contra exposición.
- Protocolo incremental: formato de operaciones, hash base, idempotencia, conflictos y notificación.
- Multi servidor: identificador estable, padre/hijo, aislamiento y formato del contenedor.
- Telemetría: identidad de proceso, unidades, muestreo, coste, retención y métricas por línea.
- Autorización: separar lectura, edición y control; auditoría y fail-closed.
- Cifrado y secreto: relay y directo; TLS no sustituye autenticación.
- ZIP y relay: el techo de 16 bits de `CHUNK_INDEX`/`TOTAL_CHUNKS` limita a ≈ 256 MiB; el canal
  incremental no hereda ese límite y cualquier ZIP por red rechaza tamaños mayores.
- Cliente del navegador: dependencia MQTT/WebSocket o framing mínimo propio, con CSP y sin
  dependencias nuevas sin ADR aceptado. No se reutiliza `sync-websocket` como broker público.
- Operación: timeout, reintentos, cancelación, limpieza de topic, backpressure y rate limiting.

**Fases (sin implementar).**

1. `mirrors.yml`: esquema, carga, validación, recarga y selección.
2. Canal `relay`/`direct`: TLS, autenticación, E2EE y reconexión.
3. Sincronización incremental: operaciones, hash base, aplicación atómica y conflictos.
4. Telemetría y acciones en caliente con capacidades y auditoría.
5. Topología multi servidor y coordinación desde Velocity.
6. UI de selección, edición en vivo y fallback ZIP; pruebas de fallo.

**Requisitos para aceptar:** esquema de hosts, modelo de amenaza, protocolo versionado,
idempotencia de QoS 1, techo ZIP, contrato de telemetría, topología multi servidor, pruebas de fallo,
separación de `sync-websocket` y conservación del ZIP de PL-4.

**Bloqueos:** sigue requiriendo aceptar la propuesta y resolver `mirrors.yml`, protocolo,
autorización y telemetría.

## PL-6 — caches, HOST sync, partición persistente y editor de nodos

**Estado:** documentación de revisión. No hay ADR, contrato ni implementación. Las tres etapas son:
(1) documentar y acotar, (2) debatir alcance, alternativas, riesgos y mejoras, y (3) escribir el ADR
y el plan de implementación cuando el diseño esté cerrado.

**`iflow-16`.**

1. **Presencia de sync por `HOST`:** consulta explícita de si hay un backend de sincronización y qué
   superficies ofrece. No se infiere por la existencia de un módulo ni se usa un default silencioso.
   Hay que decidir si es un servicio nuevo, una capacidad del envelope o ambos, y cómo falla sin sync.
2. **Caché L2:** caché de RAM, no de ROM ni de la imagen del programa. Definir línea, asociatividad,
   política de escritura, coherencia con RAM y comportamiento ante `FENCE`.
3. **Caché L1:** separada de instrucciones y datos; se llena desde L2 y L2 desde RAM. Definir línea,
   asociatividad, escritura, coherencia con L2, MMU/TLB, `SFENCE`/`FENCE` y auto-modificación.
4. **Sin almacenamiento en ROM:** la ROM sigue siendo la imagen de programa; L2 es caché de RAM.

**`iflow-32`.**

1. **Presencia de sync por `HOST`:** misma consulta, adaptada al ABI v3 y a las capacidades.
2. **Almacenamiento persistente en ROM:** sin tabla de particiones por ahora; formato ext4; tamaño
   de partición separado de BIOS/firmware; SO dentro del sistema de archivos, incluidos kernel y
   bootloader; primer sector estilo MBR sin tabla de particiones; ejecutables como copias de memoria
   RAM, análogos a `.COM` pero mejor definidos. **FAT32 queda como pregunta abierta** por licencias,
   patentes y compatibilidad.
3. **Caché L2:** caché de RAM, no de la partición persistente ni de la ROM. Coherencia con RAM,
   `FENCE`, MMIO, MMU/TLB, atómicas y multicore; el almacenamiento queda fuera.
4. **Caché L1:** instrucciones y datos; coherencia intra-VM compatible con ADR-037. Decidir si es por
   core y cómo participa en TLB shootdown y coherencia de datos compartidos.

**Editor web.**

1. **Tamaño de partición configurable al compilar:** opción validada, con límites, unidad,
   alineación, impacto en ext4/FAT32 y errores cuando no cabe. No se confunde con BIOS/firmware.
2. **Rediseño del editor de nodos:** bloque de bucle único para `for` sobre arrays, `while (i < N)`,
   `while (i > N)` y rangos; condicional con salidas `true`/`false`; arista como dirección lógica;
   validación de ciclos, aristas huérfanas, tipos, alcance y límites antes de compilar.
3. **Compatibilidad del formato de nodos:** decidir si el rediseño rompe el formato guardado, si hay
   exportación/importación explícita o si se declara incompatible. Sin lector doble ni migración
   silenciosa.

| Etapa | Contenido | Salida | Estado |
|---|---|---|---|
| 1. Documentación | Propuesta, límites, preguntas y dependencias | Este PLAN | **En curso** |
| 2. Debate | Alcance, alternativas, coste, riesgos, licencias e impacto en ISA/ABI, ROM, MMU, caches y editor | Decisiones cerradas | Pendiente |
| 3. Planificación | ADR aceptado y plan de implementación por fases | ADR + fases + tests + gate | Pendiente |

**Bloqueos:** revisión legal y de formato para ext4/FAT32; coherencia y modelo de memoria para
caches; IR y formato guardado para el editor de nodos.

## Revisiones manuales AUD-1/AUD-2

La revisión es **humana**, función por función, y explica qué hace cada una, cuándo se ejecuta, qué
efecto produce y qué deja fuera. El diagnóstico se escribe en `docs/workdir/AUDITORIA.md` mientras
la auditoría manual está en curso y se congela al terminar. Una auditoría agéntica se reemplaza por
completo. Un agente no ejecuta esta revisión ni la sustituye por otra: solo registra o corrige lo que
la persona indique. Las correcciones son trabajo aparte; si son P0/P1, llevan test de regresión.

| ID | Alcance | Estado |
|---|---|---|
| **AUD-1** | `sync` función por función: contratos `api.sync.*`, autoridad y cuotas de `DefaultSyncBus`, superficies nativas, entrega, puente `SYNC_SURFACE`/`SYNC_INVOKE` y auditoría | Pendiente |
| **AUD-2** | Manager función por función: `manager-spi`/`core`/`apt`, instalar → activar → desactivar, dependencias, metadatos, classloading, hot unload/upgrade y descargas | Pendiente |

## E2E.1 — betatesting posterior a `1.0.0`

Probar manualmente todas las features en Spigot/Paper, Fabric y Velocity reales, con matriz de
versiones y evidencia. No es un smoke test de carga. Registrar el resultado y declarar **desconocida**
toda combinación no probada. Los fallos se corrigen en la línea beta; estabilidad y producción se
declaran solo al cerrar este ciclo.

## Decisiones abiertas y deuda

- **Sync:** evaluar `SyncSink` frente a `SyncBackend`/`SyncEndpoint` (prioridad baja); no se renombra
  sin plan y sin actualizar contratos, tests y documentación.
- **`iflow-wasm`:** falta decidir nombre/artefacto definitivo, compilador/WASI y límites. El ABI de
  imports, la validación de exports, el hash y el hot-reload están cerrados en ADR-031/ADR-033.
- **ChatTranslator CT5:** el panel de backend de traducción sigue diferido con el editor web.
- **Plataformas:** Spigot/Paper smoke, Fabric probe; `host-velocity`/`sync-velocity-proxy`/
  `sync-velocity-client` compilados con tests automatizados, sin E2E real. Todo lo demás es
  desconocido hasta E2E.1.
- **ADR-005:** su ventana MMIO de 256 B en `0x0F00–0x0FFF` rige `iflow-16`; `iflow-32` se rige por
  ADR-037. La nota de ámbito está en el ADR.

## Bloqueos y autorizaciones

- PL-5 y PL-6 mantienen sus decisiones abiertas.
- PL-6: FAT32 requiere revisión legal/patentes; ext4 y el modelo de memoria siguen abiertos.
- Los documentos de `docs/prompts/` son de solo lectura salvo autorización explícita. Cualquier
  cambio de rutas, esquema o contrato en ellos se pregunta antes.
- No se hace `git push` sin autorización explícita. Los commits se escriben en español.

## Índice documental

- Decisiones estructurales: `docs/workdir/ADR.md`.
- Filosofía y costumbres: `docs/prompts/contexto/philosophy.md`.
- Especificaciones: `docs/prompts/especificaciones/` y `docs/prompts/diseno/storage.md`.
- Auditoría vigente: `docs/workdir/AUDITORIA.md` (solo se consulta; no es lectura obligatoria).
- Documentación de usuario: `docs/wiki/` (contexto, no fuente de verdad).
- Skills: `.opencode/skills/` (procedimientos, no contratos).
