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
  `SyncConnector` es el nombre canónico del SPI de conector de borde, sin alias. El sink `velocity`
  viejo fue retirado en la fase 1 de ADR-039.
- **Cobertura:** objetivo ≥ 70 % en producción y ≥ 90 % en SPI/API pública. El snapshot y los gaps
  vigentes se regeneran con `tools/project-metrics/`.
- **Auditoría vigente:** `docs/workdir/AUDITORIA.md` contiene la auditoría agéntica vigente; las
  revisiones manuales AUD-1/AUD-2 siguen pendientes de revisión humana.

## Trabajo activo

| ID | Estado | Siguiente acción | Bloqueo | Referencia |
|---|---|---|---|---|
| **PL-4 — editor web** | Implementado, incluidos v2, `FLOWROM` v4 y `.wasm`; límites anti-bomba congelados | — | Ninguno | ADR-036, ADR-047, PL-4 |
| **PL-5 — config en vivo** | ADR-048 aceptado; implementación pendiente | Implementar contrato neutral, esquema, protocolo incremental y pruebas de fallo | Implementación y pruebas de `C0.2` | ADR-048, PL-5 |
| **PL-6 — caches/persistencia** | ADR-049 aceptado; implementación pendiente | Implementar sync HOST, cachés, partición ext4 y editor estructurado por fases | Enmienda contractual y pruebas de fallo | ADR-049, PL-6 |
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
| **C0.1** | Completado: límites anti-bomba congelados a 10.000 entradas, 48 MiB totales, 8 MiB por archivo y ratio 4:1 sobre 1 MiB, a partir del ≈2× del meta-paquete sintético | — | PL-4, ADR-036 |
| **C0.2** | Cerrar PL-5: implementar y probar ADR-048 (esquema `mirrors.yml`, protocolo incremental, autorización plural, telemetría, multi servidor, frames de 16 bits, UI directa y fallback ZIP) | ADR-048 aceptado; faltan implementación y pruebas de fallo | ADR-048, PL-5 |
| **C0.3** | ADR-049 aceptado y plan de fases de PL-6 documentado; implementación de sync por `HOST`, cachés, partición ext4 y editor estructurado pendiente | Implementación, contrato derivado y pruebas de fallo | ADR-049, PL-6 |
| **C0.4** | STG-2 completado en código y tests enfocados: consumidores restantes migrados a `ConfigStorage`/`StorageService` con cobertura JSON; E2E real de backend JSON sigue en `E2E.1` | Contrato `storage` vigente (ADR-044) | §6.3, ADR-044 |
| **C0.5** | Completado: `SuiteLogger`, `SyncConnector` (capacidad `sync-connector`) e `iflow-wasm` (`iflow-wasm`/`suite-iflow-wasm`, sin WASI, `.wasm` libre, 256 páginas, 4 MiB, 1 memoria, `start` denegado) aplicados sin alias; nombre `IfowWasmModule` corregido | — | §8.3, ADR-033, ADR-043 |
| **C0.6** | Auditoría agéntica reemplazada en `f1a94999` sin P0/P1 de código en lo inspeccionado; pendientes AUD-1/AUD-2 manuales, implementación PL-5/PL-6 y E2E de `E2E.1` | Revisión humana para AUD-1/AUD-2 y decisiones abiertas | §11, ADR-034, ADR-046 |
| **C0.7** | Verificación read-only completada: C15 sin carga automática de ADR y huecos no bloqueantes de `philosophy.md` documentados en `AUDITORIA.md`; sin cambios en `docs/prompts/` | Cambios en `docs/prompts/` requieren autorización explícita si se decide aplicarlos | §1.3, C15 |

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

## PL-4 — editor web y límites anti-bomba

El editor web importa/exporta la suite completa, gestiona ROM, valida YAML y conserva archivos
opacos. Soporta `.flow` v2 de `iflow-16`, `FLOWROM` v4 de `iflow-32` (ADR-047) y `.wasm` v1;
detecta el tipo de `.flow` por ruta o magic, y desensambla solo el código de usuario en v2 y los
segmentos `PROGRAM` en v4, excluyendo firmware, BIOS, bootloader, kernel y datos del listado.

- **Límites anti-bomba congelados (`C0.1`, 2026-12-22):** 10.000 entradas, 48 MiB totales
  (50.331.648 bytes), 8 MiB por archivo (8.388.608 bytes) y ratio 4:1 solo por encima de 1 MiB.
  Base aceptada: meta-paquete sintético de 32 paquetes `*-1.0.0.zip` fusionados y expandidos con
  4.427 archivos, 23.017.086 bytes sin comprimir, ZIP de 14.707.018 bytes, ratio 1,57, entrada
  máxima 3.425.076 bytes y ratio máximo sobre 1 MiB 1,11. Límites ≈2× el peor caso sintético.
  Viven en código (`src/tools/web-editor/js/zip.js` y fallback de `suiteArchive.js`), no en YAML;
  el E2E real de navegador/servidor sigue en `E2E.1`.

Los grafos desde ROM están resueltos: el proceso inverso usa desensamblado y CFG, no metadatos de
grafo dentro de la ROM.

## PL-5 — configuración en vivo, telemetría y relay ZIP E2EE

**Estado:** ADR-048 aceptado (2026-12-22). Implementación y pruebas de fallo pendientes en `C0.2`;
no hay código remoto ni dependencias nuevas aprobadas. Origen histórico:
`docs/prompts/diseno/web-editor-transmission.md`, que no se modifica.

**Decisiones vigentes (ADR-048).**

1. **`mirrors.yml`:** esquema estricto con `id`, `kind`, `url`, `tls`, `priority`, `enabled` y
   `authRef`; `config-version: 1.0`; credenciales por referencia; recarga solo al reconectar;
   configuración ausente o inválida falla de forma explícita.
2. **Modos:** `direct` es la vía principal WSS; `relay` MQTT sobre WebSocket con E2EE queda opt-in
   para backend Java. Ambos exigen TLS y autenticación/autorización de aplicación.
3. **Incremental atómico:** operaciones por ruta con `opId`, `baseHash` y SHA-256 esperado;
   aplicación atómica e idempotente; conflicto explícito sin auto-merge. Cubre también ROM
   `FLOWROM`, `.flow` y `.wasm` mediante delta/bloques contra `baseHash`, nunca reenvío completo de
   64 MiB por edición; reemplazo completo solo explícito.
4. **Multi-servidor:** `serverId` estable y `parentId`; ZIP con manifiesto de topología y raíz
   aislada por servidor; solo `host-velocity` publica topología y los hijos no pueden suplantarla.
5. **Telemetría:** capacidades explícitas; identidad de instancia, unidad, timestamp y muestreo;
   retención acotada; métrica no soportada falla explícito; sin métricas por línea por defecto.
6. **Autorización plural:** permisos separados `telemetry.read`, `config.write` y
   `runtime.control`, más credencial de administrador que concede los tres explícitamente; ambas
   auditadas, denegación por defecto y sin bypass de autenticación.
7. **Cifrado/secreto:** TLS obligatorio; relay AES-128-GCM con IV de 12 bytes; directo con token
   firmado de vida corta; secretos fuera de `mirrors.yml`; revocación limpia suscripciones/topics.
8. **Límites:** frames con campos de 16 bits (longitud, índice relativo y ventana) con ventana/ACK
   para reutilizar índices; sin techo global de 256 MiB derivado del contador de 16 bits. El
   tamaño total se acota por límites PL-4 y cuota de sesión antes de reservar memoria.
9. **Navegador:** sin cliente MQTT ni dependencia nueva; la UI web usa solo `direct` WSS. `relay`
   no se ofrece en navegador; no se reutiliza `sync-websocket` como broker público.
10. **Operación:** timeout de 10 s configurable, reintentos con backoff y máximo, cancelación
    idempotente, limpieza al revocar, cola acotada con backpressure y rate limit por principal;
    fallo de red explícito y fallback ZIP de PL-4.

**Fases pendientes:** contrato y `mirrors.yml`; canal `direct`/`relay` con TLS y E2EE; protocolo
incremental y conflictos; telemetría y control con auditoría; topología multi-servidor; UI de
selección/edición y fallback ZIP con pruebas de fallo.

**Bloqueo:** implementación y verificación de `C0.2`; el diseño ya no está bloqueado por ADR.

## PL-6 — caches, HOST sync, partición persistente y editor de nodos

**Estado:** ADR-049 aceptado (2026-12-22); implementación pendiente por fases. No hay contrato
derivado ni código nuevo; el ADR no modifica `docs/prompts/` ni los contratos congelados
ADR-037/ADR-047. E2E real y rendimiento bajo carga permanecen **desconocidos** hasta `E2E.1` y
mediciones específicas.

**Decisiones vigentes (ADR-049).**

1. **Presencia sync por `HOST`:** consulta dinámica explícita por `HOST` y capacidad/estado en el
   envelope, revalidada en cada llamada; nunca se infiere por módulo/configuración. Sin backend o
   bus devuelve ausencia explícita y las acciones fallan con `UNSUPPORTED`/`DENIED`, sin fallback
   ni no-op. `iflow-16` e `iflow-32` comparten semántica adaptada a ABI v2/v3; consultar
   superficies no concede `sync.invoke`.
2. **Cachés L1/L2:** L1 I/D por core y L2 unificada compartida por VM; `iflow-16` tiene un par
   L1 y L2; `iflow-32` tiene L1 por core y L2 compartida. ROM, BIOS, almacenamiento y MMIO nunca
   se cachean. Línea de 64 B; por defecto `iflow-16`: L1I/L1D 4 KiB 2-way y L2 16 KiB 4-way;
   `iflow-32`: L1I/L1D 32 KiB 4-way y L2 256 KiB 8-way; configurable al compilar con límites
   validados. Write-through/no-write-allocate, RAM autoritativa, etiquetas físicas; atómicas en
   RAM invalidan línea; `FENCE` drena/ordena e invalida copias, `SFENCE.VMA` solo TLB del core con
   IPI/shootdown manual existente; escritura de código invalida L1I en todos los cores. La
   implementación exige enmienda de ADR-037/contrato de `iflow-32`, que hoy declara ausencia de
   cachés de datos.
3. **Partición persistente:** solo `ext4` en 1.0; FAT32 explícitamente no soportado hasta
   revisión legal/patentes y, si se aprueba, módulo separado. Sector 0 reservado estilo MBR sin
   tabla de particiones; `ext4` alineado a 4 KiB después; tamaño independiente de BIOS/firmware/
   ROM, configurable al compilar/editar en bytes con alineación 4 KiB y límites validados; SO,
   kernel y bootloader como archivos. Ejecutables cargados a RAM con ABI explícita y W^X, sin XIP
   desde partición; almacenamiento fuera de cachés; escritura con journal `ext4` y errores de E/S
   explícitos. Interfaz concreta de E/S pendiente de contrato derivado.
4. **Editor de nodos:** bloque de bucle estructurado único para `for` sobre arrays,
   `while (i < N)`, `while (i > N)` y rangos; condicional con salidas explícitas `true`/`false`;
   aristas con dirección lógica. Compilación determinista de grafo a fuente/ROM canónica de
   `flow` con IR neutral versionado y fallo cerrado; sin intérprete de grafo en runtime.
   Validación previa de IDs, aristas huérfanas, ciclos permitidos solo en bucles, tipos, alcance
   y límites de anidación/nodos. Documento de grafo con versión nueva `1.0`; formato anterior
   rechazado explícitamente, sin lector doble ni migración silenciosa.

**Fases de implementación pendientes:** (1) contrato y paridad sync `HOST`; (2) enmienda de
ADR-037 y cachés con pruebas de coherencia/atómicas/MMIO/auto-modificación/multicore; (3) layout
`ext4`, contrato de E/S, cargador RAM y validación de tamaño en editor/compilador; (4) modelo de
grafo `1.0`, IR, compilador y validaciones. Cada fase exige código, tests, documentación de módulo
y gate verde; `C0.3` no se considera cerrado hasta completar la implementación y sus pruebas de
fallo.

**Bloqueos:** enmienda contractual de ADR-037/`iflow-32` para cachés/ABI y definición del contrato
de E/S de la partición; FAT32 queda fuera de 1.0 hasta revisión legal/patentes y eventual módulo
separado.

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

- **ChatTranslator CT5:** el panel de backend de traducción sigue diferido con el editor web.
- **Plataformas:** Spigot/Paper smoke, Fabric probe; `host-velocity`/`sync-velocity-proxy`/
  `sync-velocity-client` compilados con tests automatizados, sin E2E real. Todo lo demás es
  desconocido hasta E2E.1.
- **ADR-005:** su ventana MMIO de 256 B en `0x0F00–0x0FFF` rige `iflow-16`; `iflow-32` se rige por
  ADR-037. La nota de ámbito está en el ADR.

## Bloqueos y autorizaciones

- PL-5 tiene ADR-048 aceptado; su implementación y pruebas de fallo siguen pendientes en `C0.2`.
- PL-6: ADR-049 aceptado; implementación pendiente y enmienda contractual de ADR-037/`iflow-32`
  y del contrato de E/S. FAT32 queda fuera de 1.0 hasta revisión legal/patentes y eventual módulo
  separado.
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
