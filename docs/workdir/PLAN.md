# PLAN — TextFormatter Suite

> **Obligatorio leer y seguir [La Filosofía](/docs/prompts/contexto/philosophy.md)** antes de trabajar en este documento o en el código.
>
> Documento vivo: conserva **estado operativo y trabajo activo**. Las decisiones estructurales viven
> en `docs/workdir/ADR.md`; las especificaciones, en `docs/prompts/`. El historial cerrado vive en Git.
>
> Última actualización: 2026-12-19.

## Estado operativo

Base **1.0** en régimen pre-release: no hay versión estable ni producción. Los artefactos usan
`1.0.0` y los YAML `config-version: 1.0`. El E2E real en Spigot/Paper, Fabric y Velocity se ejecuta
después de `1.0.0`; los fallos beta se corrigen en la línea beta.

Gate vigente:

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew build checkArchitecture checkLocks --no-daemon
cd src/web-editor && npm run check
git diff --check
```

Estado verificado:

- **`iflow-16`:** línea de 16 bits cerrada funcionalmente. `.flow` v2 es una imagen ROM2 con
  cabecera, TOC, segmentos tipados, hash SHA-256 y little-endian único en cabecera, TOC,
  instrucciones, inmediatos, direcciones, constantes, memoria y MMIO. `FLOW`/`ROM2` son firmas de
  bytes. Los fixtures se regeneraron y el compilador, desensamblador, editor y parser comparten el
  mismo layout. No hay lector big-endian ni migración en runtime.
- **`iflow-32`:** línea activa de 32 bits. V0–V3 cerrados; V4 tiene loader, hub/Router, kernel
  persistente, datos/bss, load addresses arbitrarias, aislamiento por unidad y contrato de bus de
  eventos formales. V4-2 implementado: bus en userspace (`PIDENT 0`), política (`PIDENT 1`),
  `BUS_WAIT`, registro por `ECALL`, página compartida, anillos de entrada cruda y peticiones, y
  activación por evento. V4-3a.1 implementado: `PIDENT` de 32 bits (`0` bus,
  `1..0xFFFFFFFE` políticas, `0xFFFFFFFF` inválido), cargador de bus + N políticas sin tope de
  64/63, descriptores/contextos y tablas L1/L2/frames por política asignados desde la RAM, petición
  de 20 B, suscripción de 16 B e instantánea inmutable por evento con orden
  `(runlevel, reg_order)`, herencia de marco/`cancelled`/payload y una única decisión por unidad.
  V4-3b implementado: eventos distintos se ejecutan en paralelo o intercalados en contextos
  trabajadores del bus sobre cores secundarios, con frame/L2 por evento, flag `busy` por política y
  serialización estricta de un mismo evento; `CORE_COUNT = 1` conserva el camino inline. El TOC v3
  admite 65535 entradas (máximo 65532 `PROGRAM`) en parser y assembler. V4-4 y la aceptación V4
  están cerrados; el scheduler de procesos guest se valida con `GuestSchedulerTest` (timer IRQ 0,
  tres contextos y round-robin). La suite y el gate están verdes.
- **`iflow-wasm`:** W1–W3 cerrados (contrato, runtime, router con SHA-256 y hot-reload). W3.5
  cerrado: paridad de contrato v3, matriz ejecutable y entrega N de `Formats`.
- **T6 — Fuzzing/property-based:** cerrado con jqwik 1.8.5 y pruebas de propiedades en
  `MiniEscapePropertyTest`, `MessagesCatalogPropertyTest`, `ProgramImagePropertyTest` y
  `WasmModuleLoaderPropertyTest`. La campaña nocturna `.github/workflows/nightly.yml` ejecuta
  `./gradlew propertyCampaign -PpropertyCampaign=true --rerun-tasks --no-daemon` con 10 000
  intentos por propiedad. La propiedad de escape destapó que `MiniEscape` escapaba caracteres sin
  significado sintáctico en MiniMessage y los renderizaba con barra visible; queda limitado a `<`
  y `\` (ADR-003 actualizado).
- **T7 — Performance/soak:** cerrado con JMH en `loadtest` (`MessageProcessingBenchmark`,
  `:src:loadtest:jmh`) y `performance` (`PerformanceComponentsBenchmark`,
  `:src:performance:jmh`). `PerformanceProbe` mide p99, throughput y heap retenido usando la
  mediana de varias rondas; `PerformanceRegressionGate` compara contra
  `src/loadtest/config/performance-baseline.properties` con umbral del 10 % por métrica.
  `./gradlew :src:loadtest:performanceGate --no-daemon` imprime `ALERTA` y termina con código 1
  si p99, throughput o heap regresan más del 10 %; `-PsoakUpdateBaseline=true` regenera el baseline.
- **`iflow-firewall`:** motor legacy independiente con SpEL; no es shim ni compite con el hub.
- **Pipeline y sync:** ADR-036 implementado en su alcance; `outputs`/`outputs-parallel` están
  implementados y cubiertos por `OutputPlanResolverTest`, `ConfigLoaderTest` y `PipelineEngineTest`;
  la precedencia mensaje → suite → default está verificada. Las superficies nativas de
  `sync-discord`, `sync-telegram`, `sync-http`, `sync-websocket`, `sync-socket`,
  `sync-velocity-core`, `sync-bukkit` y `sync-fabric` están publicadas; la federación Velocity de
  ADR-039 las reemplaza y aún no está implementada. PL-2 cerrado: superficies nativas y conformidad
  VM/Wasm cubiertas.
- **Plataformas:** Spigot/Paper solo tiene un smoke test; Fabric compila y ejecuta el probe;
  Velocity compila y pasa tests de paquete. No hay E2E real. Cualquier combinación no listada es
  **desconocida**.

## Trabajo activo

| ID | Estado | Siguiente acción | Bloqueo | Referencia |
|---|---|---|---|---|
| **V5 — herramientas v3** | Cerrado: assembler v3, validador `iflow-val`, firmware de referencia y corpus `examples/v3` con build reproducible | Ninguno | Ninguno | ADR-037 |
| **V6 — compilador C** | C0–C5 cerrados: IR/backend escalar, de agregados (incluido paso y retorno por valor), de 64 bits, de asm inline, atómicos de 1/2/4/8 bytes, soft-float binary32/binary64, `crt0`, `libiflow` bajo demanda (`mem*`/`str*`, helpers de 64 bits y soft-float, arena explícita), `stdatomic.h`, optimización `-O1` determinista y CLI `iflow-cc` con múltiples unidades | Ninguno | Ninguno | ADR-023, ADR-037 |
| **W3.5 — paridad** | Cerrado: matriz `.flow` v3 ↔ `.wasm`, tests negativos, entrega N de `Formats` y render de redirect con recipient original | Ninguno | Ninguno | ADR-031, ADR-036 |
| **PL-2 — sync restante** | Cerrado: superficies nativas y conformidad VM/Wasm cubiertas | Ninguno; `iflow-16` conserva fuel por diseño e `iflow-32` no cobra fuel | Ninguno | ADR-036, ADR-038; docs/prompts/diseno/pipeline-sync-v1.md §16 |
| **Velocity — federación** | Contrato corregido; sin implementar. Sustituye plugin/sink actual por `host-velocity` + `sync-velocity-core` neutral + roles `sync-velocity-proxy`/`sync-velocity-client`; incluye `MessageOrigin`, codec lossless, ACK local, `deliverTo` y `Ordering.NONE` | Próximo paso: implementar fases de `docs/prompts/diseno/velocity.md` (§11) con tests, docs y gate | Ninguno técnico; requiere bases consolidadas | ADR-039/ADR-043; `docs/prompts/diseno/velocity.md` |
| **CON-1 — consolidación** | Cerrado: auditoría agéntica completada y `AUDITORIA.md` reemplazado; rúbrica global 69/100, 0/44 módulos declarados consolidados por E2E y ADR pendientes; sin código modificado | Siguiente: EST-1 (ADR-043 y ADR-042) | Gate y autorización de implementación | ADR-046; `docs/workdir/AUDITORIA.md`; `docs/prompts/diseno/consolidacion.md` |
| **VM-1 — bloques hardware** | Documentado ADR-040; sin implementar | Separar bloques de VM y capa suite con tests | CON-1 | ADR-040; `docs/prompts/diseno/iflow-vm-blocks.md` |
| **VM-2 — BIOS/XIP** | Diseño ADR-041; sin implementar | Modelo de amenaza, layout nuevo y XIP | VM-1 y CON-1 | ADR-041; `docs/prompts/diseno/iflow-vm-blocks.md` |
| **EST-1 — bootstrap, nombres y taxonomía** | Documentado ADR-042/ADR-043; sin implementar | Empaquetado del host, rename y movimiento mecánico | CON-1 | ADR-042/ADR-043 |
| **STG-1 — storage-core/storage** | Documentado ADR-044; sin implementar | Contratos y backend YAML/JSON | CON-1 | ADR-044; `docs/prompts/diseno/storage-module.md` |
| **SYN-1 — ingreso sync** | Documentado ADR-045; sin implementar | `MessageOrigin` genérico, anti-eco y ACK | CON-1 | ADR-045; `docs/prompts/diseno/sync-ingress.md` |
| **PL-4 — decisiones** | Editor web implementado en su alcance | Recalibrar límites anti-bomba; decidir exclusiones v3 | Requiere datos reales y contrato v3 | ADR-036, PL-4 |
| **PL-5 — config en vivo** | Propuesta, sin ADR aceptado | Cerrar esquema, protocolo y autorización | Ninguno; requiere ADR aceptado | Propuesta PL-5 |
| **PL-6 — caches/persistencia** | Etapa 1 en curso | Cerrar coherencia, ext4/FAT32 y editor de nodos | Revisión legal y modelo de memoria | Propuesta PL-6 |
| **AUD-1/AUD-2** | Pendientes | Revisión manual función por función | Humano; no la ejecuta un agente | `AUDITORIA.md` |
| **T5** | Cerrado: regresiones P0/P1 y matriz inline | Ninguno | Ninguno | Este PLAN |
| **T7 — Performance/soak** | Cerrado: JMH en `loadtest`/`performance`, soak con umbrales p99/throughput/heap y alerta >10 % | Ninguno | Ninguno | Este PLAN |
| **T6 — Fuzzing/property-based** | Cerrado: jqwik 1.8.5 en `textformatter`, `messages`, bytecode `iflow-16`, loader `iflow-wasm` y campaña nocturna | Ninguno | Ninguno | Este PLAN |
| **TF-008 — `/debug/*`** | Cerrado: `SuiteRuntime` arranca `DebugEndpoint` opt-in con token obligatorio en `Secret`, cierre en `stop()`, sin rutas stub; README/observability corregidos | Ninguno | Ninguno | AUDITORIA TF-008 |
| **TF-011 — dispatch síncrono** | Cerrado por medición: benchmark de 50 destinatarios reales y comparativa secuencial/paralela; contrato de bloqueo documentado en `MessageDispatch` y `host/README`; caché y dedup de traducción ya cubiertos | Ninguno | Ninguno | AUDITORIA TF-011 |
| **TF-012 — integración web/E2E** | Parcial: `npm run check` incluye `test:integration`; fixture `.flow` actualizado a ROM2 y suite de integración verde; E2E real permanece en E2E.1 | E2E real posterior a `1.0.0` | Release `1.0.0` | AUDITORIA TF-012, ADR-034 |
| **E2E.1** | Pendiente | E2E real posterior a `1.0.0` | Release `1.0.0` | ADR-034 |

### Velocity — aceptación del contrato

La corrección documental está cerrada; la implementación sigue pendiente. Antes de declarar el
contrato implementado deben existir pruebas verdes para:

1. round-trip de `MessageCodec` con `Formats`, tooltips, idioma de actor y canal de
   `Direction.SPECIFIC`;
2. supresión del sink `velocity` por `origin.sinkBackend()` en plan heredado y declarado;
3. `deliverTo` con lista explícita no vacía, sin dedup global por `message.id`, y lista vacía como
   fallo;
4. `ACK delivery` con `READY`, `failed==0`, `discarded==0` y outcome local exitoso; NACK en
   `NO_PIPELINE`/`INVALID`/ausencia de backend local/fallo local;
5. servicios de proxy que fallan localmente y nunca simulan éxito;
6. dedup multi-mundo por `(origin, messageId, targetWorld)`, incluidos `null` frente a mundo;
7. `Ordering.NONE` sin promesa FIFO.

Los nombres concretos de los tests se fijan al implementar cada fase; no se declaran verdes antes
de existir. El detalle normativo vive en `docs/prompts/diseno/velocity.md` y ADR-039.

### Programa de consolidación — planes nuevos

La consolidación precede a cualquier feature nueva (ADR-046). CON-1 quedó cerrado con la
auditoría agéntica en `docs/workdir/AUDITORIA.md`; los planes restantes siguen **documentados, sin
implementar** y no autorizan por sí solos cambios de código:

1. **CON-1 — consolidación y auditoría:** `@consolidar` con rúbrica verificable; reemplaza
   `docs/workdir/AUDITORIA.md` por ciclo agéntico sin confundirlo con AUD-1/AUD-2. Referencia:
   ADR-046 y `docs/prompts/diseno/consolidacion.md`.
2. **VM-1 — VM iFlow por bloques hardware:** CPU/registros, decodificación, operaciones, contexto,
   memoria/MMU/MMIO, bus/IRQ y ROM/loader; integración TextFormatter separada. Referencia: ADR-040 y
   `docs/prompts/diseno/iflow-vm-blocks.md`.
3. **VM-2 — BIOS separado de ROM y XIP:** diseño sujeto a modelo de amenaza, MMU, layout nuevo y
   pruebas; no altera ADR-037/ADR-038 antes de su fase. Referencia: ADR-041 y
   `docs/prompts/diseno/iflow-vm-blocks.md`.
4. **EST-1 — bootstrap, nombres y taxonomía:** JAR final con bootstrap/manager/apt/dpkg y sin
   features; seed embebido con prioridad instalado > seed y actualización normal; nombres `host-*` y
   taxonomía `/src`. Referencia: ADR-042/ADR-043.
5. **STG-1 — configuración modular:** `storage-core` neutral y módulo `storage` con backend YAML o
   JSON, una fuente de verdad y cambio explícito. Referencia: ADR-044 y
   `docs/prompts/diseno/storage-module.md`.
6. **SYN-1 — ingreso sync común:** el bus ya es bidireccional; generalizar `MessageOrigin`, exclusión
   del origen, entrega local, dedup/ACK y nombre de conector. Referencia: ADR-045 y
   `docs/prompts/diseno/sync-ingress.md`.

Cada plan requiere actualizar código, tests, documentación y gate en su fase; las ideas de sync
social/Minecraft ampliado, backends de traducción y UI embebida permanecen como planes futuros y no
se inician antes de cerrar esta consolidación.

## V4 — `iflow-32`

V4 integra la línea de 32 bits en el hub sin despacho dual ni retirada de `iflow-16`.

Completado:

- Loader: el kernel guest escanea la TOC, valida `PRG3`, copia cada `PROGRAM` desde su
  `loadAddress`, hace zero-fill hasta `memSize`, mapea con `W^X` y `U = 1`, asigna `PIDENT`/`MIDENT`
  y entra en modo usuario. Acepta el bus y N políticas con N limitado por la TOC (máximo 65532
  `PROGRAM`), la RAM y las tablas; rechaza menos de dos programas, `loadAddress` no alineada o
  fuera de rango, `memSize > 64 KiB`, datos/bss que compartan página con el código y agotamiento
  del heap o de las tablas. Los descriptores (64 B por programa), contextos (128 B por programa),
  contexto idle y las L1/L2/código/pila de cada política se asignan desde un heap físico que empieza
  en `0x02B00000`; el bus conserva frames fijos.
- Hub/Router: `Iflow32Activator` publica `IflowBackend`/`Router` con nombre `iflow-32`;
  `Iflow32Router` carga `policy.flow`, arranca el kernel una vez por recarga y lo reutiliza por
  mensaje; abre una unidad `(message × recipient)` con `MIDENT`, commitea el journal y traduce
  `ROUTE_DECISION` a `RouteOutcome` (`DELIVER`→`LOG`, `CANCEL_EVENT`→`DROP`, `ERROR`→`REJECT`).
- Aislamiento por unidad: el kernel recopia el segmento de cada política desde la ROM, hace
  zero-fill hasta `memSize` y limpia su pila antes de cada activación. La NVRAM persiste; la RAM
  de cada política se reinicia por unidad y la tabla/cola del bus se conserva. Falla cerrado ante
  ROM inválida, fault, watchdog o ausencia de decisión.
- Bus de eventos: contrato adoptado en ADR-037 §6.2. El kernel conserva la captura IRQ, la cola de
  ingreso y `MIDENT`; el bus formal, las suscripciones, el orden `(runlevel, reg_order)` y el
  traspaso de estado viven en userspace. El bus es un `PROGRAM` dedicado con `PIDENT=0` y sin
  acceso `HOST`; las políticas usan `PIDENT=1..0xFFFFFFFE`. Cada `PIDENT` conserva las capacidades
  de su `PRG3`. El host reserva `PIDENT 0` y registra las políticas `1..0xFFFFFFFE` en el mapa de
  identidades; `0xFFFFFFFF` es inválido.
- V4-1 fijado en ADR-037 §6.2.1: marco de evento de 32 B + payload/metadatos, entradas de
  suscripción de 16 B, registro en caliente por `ECALL BUS_REGISTER`/`BUS_UNREGISTER` y despacho
  por `BUS_ACTIVATE`, con estados y layout de petición. V4-3a.1 fija el PID de 32 bits, la petición
  de 20 B, la suscripción de 16 B y la capacidad dinámica. La tabla se congela por evento.
- Identidad del host: `V3HostBridge` recibe un mapa `PIDENT → ProgramIdentity`, rechaza `PIDENT 0`
  y `0xFFFFFFFF`, y registra las políticas `1..0xFFFFFFFE`; `POLICY_PIDENT = 1` es la primera.
  Cubierto por `V3HostBridgeTest`; el scheduler guest se cubre aparte con `GuestSchedulerTest`.
- **V4-2 completado:** el kernel carga el bus y las políticas, captura la IRQ 5 del mailbox,
  normaliza la entrada cruda en la página compartida (`0x052C0000`), despierta al bus y
  transporta las peticiones de suscripción. El bus (`PIDENT 0`, sin `HOST`) mantiene su tabla
  dinámica de suscripciones y activa a las políticas con `BUS_ACTIVATE`; cada política se registra
  al arrancar, lee el mensaje por `HOST` y emite una única `ROUTE_DECISION`.
- **V4-3a.1 completado:** el cargador acepta el bus y N políticas —bus primero y
  `PIDENT 1..0xFFFFFFFE` después—; N lo limitan la TOC (máximo 65532 `PROGRAM`), la RAM y las
  tablas. El bus construye una instantánea inmutable dimensionada por las suscripciones que
  coinciden, ordena por `(runlevel, reg_order)` y activa a cada una una vez; el marco, `cancelled`
  y el payload se heredan entre suscriptores. `Iflow32Router` valida todas las políticas y publica
  el mapa `PIDENT → ProgramIdentity`; `V3HostBridge` rechaza una segunda decisión con
  `DECISION_CONFLICT`. `policy-bus.rom`, `Iflow32RouterTest`, `V3HostBridgeTest` e
  `Iflow32HubIntegrationTest` cubren el flujo, incluido el rechazo de una ROM con un solo
  `PROGRAM`, el orden invertido y una política sin capacidades.
- **V4-3b completado:** el bus principal (`PIDENT 0`) crea trabajadores en cores secundarios con
  `BUS_SPAWN`/`BUS_DONE`; cada evento usa un contexto, una pila, un frame de 64 KiB y una L2
  aislados. La capacidad es `min(CORE_COUNT - 1, 4)`; sin core o slot libre el evento se conserva y
  se reintenta con `BUSY`. El flag `busy` por política impide que dos eventos activen la misma
  política a la vez; un mismo evento usa un único trabajador y conserva la cadena secuencial,
  mientras eventos distintos avanzan en paralelo o intercalados. `Iflow32Router` publica varias
  unidades con `MIDENT` único, ejecuta un slice por core en paralelo y cierra la unidad cuando todos
  los cores están en `HALT`; `CORE_COUNT = 1` conserva el camino inline de V4-3a. Con esto V4-3
  queda cerrado en su alcance. La regresión está en
  `Iflow32RouterTest.runsDistinctEventsInParallelAcrossSecondaryCores()` y
  `Iflow32RouterTest.dispatchesThroughBusWorkersWhenSecondaryCoresExist()`.
- **V4-4 completado:** `policy-bus.flowasm` cubre el orden `(runlevel, reg_order)` con una política
  `EARLY` registrada después de las `NORMAL`, la herencia de payload y `cancelled`, `EVENT_ANY`, el
  rechazo `CONFLICT` de una suscripción exacta solapada, una única decisión normal y
  `DECISION_CONFLICT` sin sustituir la primera. Cada suscriptor valida `mident` y `event_seq` del
  marco, y el test paralelo liga cada resultado a su mensaje y a su frame. Las regresiones están en
  `Iflow32RouterTest.ordersByRunlevelThenRegistrationOrderAndInheritsState()`,
  `Iflow32RouterTest.acceptsEventAnyAndRejectsOverlappingRegistration()`,
  `Iflow32RouterTest.keepsFirstDecisionWhenSecondConflicts()` y
  `Iflow32RouterTest.runsDistinctEventsInParallelAcrossSecondaryCores()`.
- **Aceptación V4 completada:** `Iflow32PipelineAcceptanceTest` activa los activadores reales de
  `iflow-32`, `iflow-16` y el hub, construye el `PipelineEngine` real sobre `route`/`format`/`sync` y
  despacha un mensaje real. La política `.flow` v3 cancela `block me` y entrega `allow me`; el hub
  mantiene `iflow-32` como backend activo y expone `iflow-16` como router seleccionable y funcional
  (pass-through), sin usarlo en el despacho. El caso bloqueado falla cerrado si el hub cayera a la
  línea de 16 bits, que sí entregaría ese texto.
- **Scheduler de procesos guest completado:** `scheduler.flowasm`/`scheduler.rom` arrancan por
  BIOS/BOOT/KERNEL y crean tres procesos con contexto y pila propios. El timer periódico de IRQ 0
  interrumpe, el handler guarda GPR/SP/PC/STATUS/FLAGS, reconoce la IRQ, elige el siguiente proceso
  por round-robin y restaura con `ERET`; el host solo ejecuta slices y no elige procesos.
  `GuestSchedulerTest` cubre `CORE_COUNT = 1` y `2`, nueve ticks, ocho cambios de contexto,
  contadores por proceso, guardias de registros y ausencia de traps inesperados.
- **TOC v3 ampliado:** `RomParser` y el assembler aceptan hasta 65535 entradas (máximo 65532
  `PROGRAM`); el runtime carga hasta ese máximo según la RAM y las tablas. La regresión está
  cubierta por `RomParserTest.acceptsTocAboveLegacyLimit` y `test/v3/run.js`.

**Cierre V4:** aceptación de pipeline y scheduler guest completos; no queda trabajo abierto en V4.

## V5 — herramientas de ensamblado

El assembler v3 ya existe en `tools/iflow-compiler` y se selecciona con `iflow-as -f iflow-32`.
Incluye secciones BIOS/BOOT/KERNEL/PROGRAM/DATA/FONT/CONFIG, directivas, encoder completo, CSR,
atómicas, alias `Jcc`, ROM `FLOWROM` v3 y `PRG3` con hashes. `RomParser` e `InstructionDecoder`
aceptan la ROM generada.

**Cierre V5:** validador `iflow-val` en TypeScript con paridad funcional con `RomParser` sobre
todos los fixtures v3; firmware de referencia BIOS/BOOT/KERNEL extraído del loader probado; corpus
`examples/v3/` con programas `PROGRAM` y `examples/v3/build.js`, que ensambla dos veces cada ROM,
valida el contenedor y exige paridad byte a byte entre `loader.rom` y `program-loader.rom`.
`npm test` incluye `test:examples`. No queda trabajo abierto en V5.

## V6 — compilador C

Diseño en ADR-023. No se inicia antes de V5. El compilador es una herramienta offline
(`tools/iflow-c/`, CLI `iflow-cc`) que emite `.flowasm` v3; el assembler v3 sigue siendo el único
codificador y productor de ROM.

Alcance: C11 freestanding, ABI C v3 little-endian, `libiflow`, `crt0`, soft-float, atómicos, inline
asm y optimización `-O0`/`-O1` determinista. Exclusiones explícitas: `_Complex`, hilos,
`setjmp`/`longjmp`, VLA, bitfields, caracteres anchos, `_Generic`, `typeof`, `asm goto` y variádicas.
Lo no soportado falla con diagnóstico.

Fases: C0 contrato, C1 frontend, C2 IR/backend, C3 ABI/runtime, C4 optimización/robustez y C5
toolchain. El host no compila C ni añade toolchain nativa.

**Cierre C0:** `tools/iflow-c/src/contract.ts` congela target, pipeline, tipos, ABI C v3,
subconjunto, exclusiones, modelo de programa, optimización, CLI y códigos de diagnóstico.
`tools/iflow-c/test/contract/run.js` verifica los valores contra ADR-023 y el contrato v3; el
contrato es inmutable y determinista. C1 construye el frontend sobre esos datos sin redefinirlos.

**Cierre C1:** el lexer de preprocesador está en `src/frontend/lexer.ts`, con traducción de
trígrafos, empalmes de línea, comentarios, literales, dígrafos, UCN y ubicaciones físicas. El
preprocesador está en `src/frontend/preprocessor.ts` y `pp-expression.ts`: macros de objeto/función,
`#`/`##`, includes, `#pragma once`, guardas, condicionales, `#undef`, `#error` y expresiones
enteras de 64 bits con cortocircuito. El parser está en `src/frontend/parser.ts` y el AST
sintáctico en `src/frontend/ast.ts`: declaradores con precedencia, typedefs y sombreado por
alcance, agregados, inicializadores, expresiones, control de flujo, `_Static_assert`, asm inline y
diagnósticos explícitos para las exclusiones. El AST tipado y el análisis semántico viven en
`src/frontend/typed-ast.ts`, `ctype.ts`, `literals.ts` y `semantic.ts`: tipos canónicos, layouts,
ámbitos, typedefs y tags, linkage y duración, expresiones y conversiones, plegado de constantes,
inicializadores con elisión de llaves y designadores, control de flujo, asm inline y
`_Static_assert`. Los runners `test/frontend/{lexer,preprocessor,parser,semantic}/run.js` cubren
los caminos válidos y los errores explícitos. No queda trabajo abierto en C1.

**Cierre C3 — `crt0`, `libiflow` y `stdatomic.h`:** el backend emite
`.entry $iflow$crt0`; el crt0 llama a `main`, carga `R0 = 0` y sale con `ECALL`
(`USER_EXIT`). `src/backend/libiflow.ts` compila una vez con el mismo pipeline
las fuentes C freestanding de `src/backend/libiflow-source.ts` (`mem*`/`str*` y
arena), `src/backend/integer64-source.ts` (helpers privados de 64 bits) y
`src/backend/softfloat-source.ts` (helpers privados soft-float), y emite por
demanda solo las funciones requeridas por símbolos indefinidos y por los
operadores de 64 bits o flotantes del módulo, cerrando sobre llamadas entre
rutinas. Los nombres internos `__iflow_*` se publican como `$iflow$*`. Las
rutinas `mem*`/`str*` son `memcpy`, `memmove`, `memset`, `memcmp`, `memchr`,
`strlen`, `strcmp`, `strncmp`, `strcpy`, `strncpy`, `strcat`, `strncat`,
`strchr`, `strrchr` y `strstr`; `include/string.h` declara sus prototipos con
`size_t` de 4 bytes. Una definición del usuario conserva prioridad y no se
duplica.

La arena explícita vive en `include/iflow_arena.h` y en `libiflow`: el llamador
aporta el buffer, `iflow_arena_init` fija base y capacidad, `iflow_arena_alloc`
asigna por bump pointer con alineación potencia de dos, `iflow_arena_reset`
reutiliza el buffer y `iflow_arena_used`/`iflow_arena_remaining` informan del
consumo. Tamaño cero, alineación inválida, arena vacía o agotada devuelven
`NULL`; no hay `malloc`, `free` ni heap oculto. Los tests ejecutan las rutinas
`mem*`/`str*`, los helpers de 64 bits contra `BigInt` y la arena en el
intérprete ISA, y comprueban el enlace selectivo, la precedencia del usuario y
la aceptación real por el assembler v3.

La superficie `tools/iflow-c/include/stdatomic.h` expone `memory_order`, los alias atómicos
enteros y de puntero de 1/2/4/8 bytes, `atomic_flag`, `atomic_init`, carga, almacén, intercambio,
compare-exchange fuerte/débil, `atomic_fetch_{add,sub,and,or,xor}`, `atomic_is_lock_free`,
`atomic_thread_fence`, `atomic_signal_fence`, `kill_dependency` y `ATOMIC_{VAR,FLAG}_INIT`. Como
`_Generic` está excluido, las macros llaman a builtins privados `__iflow_atomic_*` que el semántico
resuelve con el tipo del objeto y bajan a instrucciones `atomic-load`, `atomic-store`,
`atomic-exchange`, `atomic-compare-exchange` y `atomic-rmw` (con `returnPrevious` para fetch). El
backend implementa intercambio con `AMOSWAP.W`/`AMOSWAP.D` o bucle `LR.W`/`SC.W` para estrechos, y
compare-exchange con un bucle LR/SC que actualiza `expected` al fallar; las secuencias atómicas
restantes se emiten directamente sin funciones de runtime. Los órdenes explícitos se evalúan y se
aceptan sobre operaciones secuencialmente consistentes.

**Cierre C4 — optimización `-O1` y robustez:** `tools/iflow-c/src/ir/optimize.ts`
aplica un punto fijo acotado y determinista de propagación local de constantes
y copias, plegado entero con ancho/signo del IR (incluidos `_Bool`, conversiones
estrechas y 64 bits), peepholes de identidad, eliminación de código muerto puro,
poda de ramas constantes y bloques inalcanzables, y reenvío/eliminación de
almacenes en locales escalares cuya dirección no escapa. Conserva `volatile`,
atómicos, ensamblador inline y el orden de efectos; no pliega aritmética ni
comparaciones flotantes para preservar IEEE-754; no pliega ni elimina divisiones
o restos con divisor cero o desconocido; no muta la entrada y es idempotente.
`emitModule` acepta `optimization` y `compileSources` mapea excepciones internas
a `IFC0009`. `tools/iflow-c/test/optimizer/run.js` ejecuta los programas en el
intérprete ISA y cubre límites, determinismo y regresiones.

**Cierre C5 — CLI `iflow-cc` y toolchain:** `tools/iflow-c/src/cli.ts` implementa
`-o`, `-I`, `-D`, `-U`, `-O0`, `-O1`, `--version` y `--help`, formas adjuntas,
stdout sin `-o` o con `-o -`, stdin con `-`, y códigos 0/1/2 del contrato.
`tools/iflow-c/src/compile.ts` publica `compileSources`/`compileFiles`; cada
archivo es una unidad de traducción independiente que se preprocesa, parsea,
analiza y baja por separado, y los módulos IR se fusionan renombrando símbolos
internos y ocultos por unidad y rechazando definiciones externas duplicadas con
`IFC0008`. `tools/iflow-c/test/cli/run.js` ejecuta el CLI real y cubre opciones,
diagnósticos, códigos de salida, `-D`/`-U` en orden, `-I`, `-O0`/`-O1`, stdout y
la fusión de varias unidades. C3–C5 quedan cerrados; no hay trabajo abierto en
V6.

**C2 cerrado:** slices escalar, de agregados, de 64 bits, de ensamblador
inline, atómicos de 1, 2, 4 y 8 bytes y soft-float binary32/binary64. `src/ir/` define el
IR de tres direcciones independiente del target, el builder de bloques y
temporales, el lowering desde el AST tipado y el verificador estructural.
`src/backend/` asigna frame con spill de todos los registros virtuales y emite
`.flowasm` v3 con el ABI C v3: argumentos de derecha a izquierda, slots de 4
bytes y de 8 bytes alineados a 8 para los de 64 bits, área de argumentos múltiplo
de 8, limpieza del llamador, retorno en `R0`/`R1:R0`, un puntero oculto al
resultado como primer argumento cuando el retorno es agregado, y scratch fijo
`R0`–`R4`, con `R3` para el bucle de copia byte a byte.

El slice escalar cubre enteros de 32 bits, `_Bool`, `enum`, punteros, control de
flujo completo (incluidos `case`/`label` anidados en bucles o condicionales),
funciones y llamadas, globales, literales de cadena, `.data`/`.bss` y
conversiones escalares. El slice de agregados cubre `struct`/`union`/arrays por
campo, inicialización local con zero-fill y escritura recursiva de subobjetos,
inicialización global aplanada a piezas, elisión de llaves, designadores,
cadenas, copia de agregados, condicionales y expresiones coma de agregados, y
acceso a miembros sobre valores rvalue. Los literales compuestos usan
almacenamiento automático en bloque y un global oculto en ámbito de archivo; el
`static` de bloque se emite como global oculto con inicialización de carga.
`struct` y `union` también se pasan y devuelven por valor: el llamador copia cada
argumento agregado a un temporal y pasa su dirección; el callee usa esa copia
como almacenamiento del parámetro, de modo que modificarlo no altera el
original. Un retorno agregado recibe un puntero oculto como primer argumento y
copia el valor en el destino reservado por el llamador.

El slice de 64 bits cubre `long long` con y sin signo: frame de 8 bytes
alineado, cargas y almacenes, suma y resta con acarreo, multiplicación,
división y módulo con signo y sin signo, negación, bitwise, desplazamientos
variables, comparaciones lexicográficas con y sin signo, conversiones 32↔64 y
`_Bool`, constantes, parámetros alineados a 8 y retorno en `R1:R0`. La
multiplicación, división y módulo se compilan como helpers privados `$iflow$*`
desde `integer64-source.ts` y se consolidan en `libiflow` dentro del programa:
suma y desplazamiento para el producto, división restauradora de 64 bits y
resto como `a - (a / b) * b`; el divisor cero usa un `DIVU` nativo para trapar
con `DIVIDE_BY_ZERO`. La fuente evita `*`, `/` y `%` de 64 bits para no depender
de sí misma. Se emiten solo si el módulo usa el operador y siguen el ABI C v3
sin cambiar el IR. La suite los ejecuta con un intérprete ISA v3 mínimo y los
compara con `BigInt`, porque el assembler valida la codificación pero no el
comportamiento.

El slice de ensamblador inline cubre `asm`/`asm volatile` con forma extendida,
sustitución `%N`/`%%`, constraints `r`/`m`/`i` y outputs `=`/`+`. El IR conserva
plantilla, operandos y clobbers; el backend asigna `R5`–`R12`, carga entradas,
emite el template y escribe de vuelta cada output `r`. Los clobbers no requieren
salvar registros porque todos los valores virtuales viven en el frame.
`asm goto`, `asm inline`, el asm de ámbito de archivo y los operandos de
registro de 8 bytes fallan con `IFC0008` localizado. El runner ejecuta el
programa con el intérprete ISA v3, no solo lo ensambla.

El slice atómico cubre objetos `_Atomic` enteros, enum y puntero de 1, 2, 4 y
8 bytes. Los estrechos de 1 y 2 bytes ocupan un objeto de 4 bytes alineado a 4
y preservan sus bytes con `LR.W`/`SC.W` sobre la palabra contenedora; los de 4
bytes usan accesos alineados de 32 bits. La carga, el almacén, `++`/`--` y las
asignaciones compuestas `+=`, `-=`, `*=`, `/=`, `%=`, `&=`, `|=`, `^=`, `<<=` y
`>>=` se convierten en instrucciones `atomic-load`, `atomic-store` y
`atomic-rmw` del IR. El backend usa `AMOADD.W`, `AMOAND.W` y `AMOOR.W` para
suma, resta, AND y OR, y un bucle `LR.W`/`SC.W` para XOR, multiplicación,
división, resto y desplazamientos. Los de 8 bytes se alinean a 8 y usan la
extensión atómica de 64 bits de ADR-037 (`LR.D`, `SC.D`, `AMOADD.D`,
`AMOSWAP.D`, `AMOAND.D`, `AMOOR.D`), con el mismo reparto de operaciones y
`LR.D`/`SC.D` para el resto; los helpers privados de 64 bits se insertan cuando
el módulo los usa. Un compuesto atómico cuyo tipo de operación efectivo no sea
de 4 bytes, o de 8 cuando el objeto es de 8, falla con `IFC0008`. Los `_Atomic`
flotantes y agregados también fallan con `IFC0008`. El intercambio, compare-exchange y fetch
públicos con `stdatomic.h` están cubiertos por el slice C3 descrito arriba. Un operando atómico en
ensamblador inline falla con `IFC0008`: el compilador no puede garantizar la atomicidad de un
almacén de salida `r` generado fuera del IR atómico.

`test/backend/{ir,emit}/run.js` cubre el IR, las exclusiones explícitas, el
frame, el ABI, los enteros de 64 bits y sus helpers de multiplicación, división
y módulo, el ensamblador inline en IR y en ejecución, los atómicos de 1, 2, 4 y
8 bytes en IR y en ejecución (incluidos los opcodes `.D` en el intérprete ISA y
en el runner Java), la superficie `stdatomic.h` con intercambio, compare-exchange y fetch de 1, 2,
4 y 8 bytes y punteros, los datos, las cadenas, la inicialización y copia de
agregados, el paso y retorno de agregados por valor con puntero oculto, el
almacenamiento, ABI, negación, comparación, aritmética y conversiones soft-float
de `float`/`double` ejecutadas con el intérprete ISA v3, la ejecución de los
helpers contra `BigInt`, el determinismo y la aceptación real del `.flowasm` por
el assembler v3. El runner de emisión exige `tools/iflow-compiler/dist/v3`
compilado y falla si falta; no se salta la verificación. El backend emite
`.entry $iflow$crt0` y enlaza por demanda las rutinas `libiflow`, incluidos
`mem*`/`str*`, helpers de 64 bits, helpers soft-float y la arena explícita.

El slice flotante cubre `float` binary32 y `double`/`long double` binary64:
constantes, inicializadores locales y globales, carga, almacenamiento, paso y
retorno por el ABI, negación unaria, comparaciones IEEE-754 con detección de NaN
y normalización de `-0.0`, aritmética `+`, `-`, `*`, `/`, `++`/`--` y
asignaciones compuestas, y conversiones de runtime entero↔flotante de 32 y 64
bits con y sin signo y `float`↔`double`. Los helpers `$iflow$sf_*` se compilan en tiempo de compilación con el propio
pipeline a partir de una fuente C freestanding solo de enteros
(`src/backend/softfloat-source.ts`), sin libc ni helpers de 64 bits: significando
normalizado de 64 bits, producto de 128 bits con limbos de 16 bits, división
restauradora y redondeo a par, incluidos subnormales, infinitos y NaN. Los
selecciona `libiflow` y se emiten en el mismo `.program` solo si el módulo usa
aritmética o conversiones flotantes de runtime; los inicializadores constantes se
pliegan en lowering. C3 cubre `stdatomic.h`. Los inicializadores
globales de agregados se aplanan a piezas; una expresión agregada no constante,
un inicializador agregado de archivo desde una expresión o un solapamiento
parcial de designadores falla con `IFC0008`. C2–C5 quedan cerrados; no hay
trabajo abierto en V6.

## W3.5 — paridad `iflow-32` (v3) ↔ `iflow-wasm`

La paridad es de **contrato**, no de implementación. La base es la spec v3
(`docs/prompts/diseno/iflow-cpu-implement.md`), no el código v2 de `iflow-16`.
**Cerrado:** `IflowEngineParityTest` arranca el `policy-bus.rom` real y el router
Wasm sobre el mismo corpus; la sesión Wasm y `V3HostBridge` comparten valores
TLV tipados para metadatos, canal y actores.

| Área | Contrato v3 | Verificación |
|---|---|---|
| Contexto | Tipo, dirección, emisor, destinatario, canal e identidad del mensaje | `IflowEngineParityTest.metadataAndTlvMatchTheWasmSession`; `V3HostBridgeTest.readsTypedPropertiesAndKeepsNullDistinctFromAbsent`; `PolicySessionTest.readsMessageProperties` |
| Contenido | `TRANSFORM_APPLY` sobre texto, placeholders y formato | `IflowEngineParityTest.contentDecisionsMatchTheReferenceEngine`; `PolicySessionTest.transformsPlaceholdersAndDetectsLanguage` |
| Metadatos | Idioma, color, flags y `PROP_TRANSLATE` booleano | Misma matriz; `formatPapi`/`translate` se leen como `bool`, no como texto |
| Canal | `textformatter.channel.set` como única mutación de canal | `V3HostBridgeTest.appliesChannelMutationAndRejectsSecondChange`; `WasmPolicyEngineTest.syncInvokeAppliesTheChannelMutationReturnedByTheBus` y `syncInvokeRejectsASecondChannelMutation`; `ChannelSetHandlerTest` cubre existencia y permisos |
| Routing | Decisión explícita y tipada, default deny, `DELIVER` explícito | `IflowEngineParityTest.contentDecisionsMatchTheReferenceEngine`; `PolicySessionTest.decisionIsSingleAndDefaultsToError` |
| Journal | Solo write set del mensaje, atómico | `HostAbiTest.propertyWriteUsesReadYourWritesAndDiscardsTheOverlayOnAbort` y `failedCommitDiscardsTheWriteSetAndClosesTheUnit`; `WasmPolicyEngineTest.failedDecisionDiscardsPartialJournalWrites`; `PolicySessionTest.writePropertyUpdatesJournalReadYourWrites` |
| Rate limit/tiempo | Política en userspace; host solo aplica un cap duro | `now_nanos` es el único reloj importado; `RATE_LIMIT` no existe en `PolicyAbiV3`; `WasmPolicyRouter` no calcula backoff |
| Input ABI | TLV, UTF-8 sin cortar, ausencia distinta de `"null"` | Matriz de metadatos con `"hola ñandú 😀"`; canal ausente = `TYPE_NULL`; propiedad desconocida = `NOT_FOUND`/`present=false` |
| Negativos | Propiedad desconocida, enum inválido, buffer insuficiente, capability denegada, canal inexistente | `PolicySessionTest`/`IflowEngineParityTest` (propiedad y enum), `WasmPolicyEngineTest.readPropertyWithoutOutputBufferReturnsBufferTooSmall`, `HostAbiTest` (capability), `WasmModuleLoaderTest` (import no permitido), `ChannelSetHandlerTest` (canal inexistente) |

Criterios de cierre:

1. El mismo corpus `.flow` v3 y `.wasm` produce la misma decisión y el mismo mensaje observable.
2. `textformatter.channel.set` valida existencia y permisos igual en ambos motores.
3. El journal es atómico y cubre solo el write set del mensaje.
4. Rate limit y tiempo viven en el guest; el host no calcula backoff.
5. El ABI TLV no trunca UTF-8 y distingue ausencia de `"null"`.
6. La matriz y los tests negativos quedan documentados: propiedad desconocida, enum inválido,
   buffer insuficiente, capability denegada y canal inexistente.
7. `Formats` entrega N mensajes separados y el render de redirect conserva el recipient original.

**Cierre W3.5:** los siete criterios tienen test ejecutable. La entrega N está en
`DefaultTextFormatterTest.rendersEveryChannelFormatInOrder` y
`pairsEveryMessageTextWithItsOwnFormat`, `PipelineEngineTest.everyRenderedOutputBecomesASeparateDelivery`
y `PipelineDispatchTest.deliversEveryChannelFormatAsASeparateMessage`. El redirect conserva el
recipient original en `RouteStageTest` y `PipelineDispatchTest.redirectRendersWithTheOriginalRecipient`.
No queda trabajo abierto en W3.5; V6 puede iniciar cuando se autorice.

## PL-2 — superficie de acciones sync: cerrado

Las superficies nativas principales están publicadas y la conformidad VM/Wasm quedó cubierta por
`SyncBridgeParityTest`: mismas peticiones TLV en ambos motores, respuestas idénticas byte a byte,
todos los estados de `SyncResult`, peticiones inválidas, límites de buffer y ausencia de puente.
No queda trabajo abierto en este slice.

- **Fuel:** `iflow-16` conserva el fuel como límite de ejecución de su línea embebida de 16 bits y
  64 KB (ADR-038). `iflow-32` no cobra fuel (ADR-037). No hay retirada de fuel pendiente en la base
  actual ni migración entre líneas.

Deuda de nomenclatura (prioridad baja): evaluar `SyncSink` frente a `SyncBackend`/`SyncEndpoint`.
No se renombra sin un plan y sin actualizar contratos, tests y documentación.

## PL-4 — decisiones abiertas del editor

El editor web importa/exporta la suite completa, gestiona ROM, valida YAML y conserva archivos
opacos. Quedan dos decisiones:

- **Límites anti-bomba:** baseline provisional de 100.000 entradas, 1 GiB total, 256 MiB por archivo
  y ratio 500:1 solo por encima de 1 MiB. Se recalibra con carpetas reales antes de congelarlo. Los
  límites viven en código, no en YAML.
- **Secciones de exclusión:** la exclusión completa de firmware, BIOS, bootloader, kernel y stdlib
  pertenece a v3; en `.flow` v2 solo existe el corte de usuario (`>= 0x1000`). Se revisa cuando el
  contrato v3 esté implementado.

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

**Bloqueos:** V4 está cerrado y el gate de `iflow-32` está verde. Sigue requiriendo aceptar la
propuesta y resolver `mirrors.yml`, protocolo, autorización y telemetría.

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

## Tests T5–T7 y cobertura

T0–T4 están cerrados: inventario, scaffold, gates por módulo, contratos SPI/API e integración por
dominio. Alcance y estado:

- **T5 — Regresión (cerrado):** cada bug/fix P0/P1 de `AUDITORIA.md` y cada commit `fix:` tiene un test que falla sin el fix y pasa con él. Matriz bug→test inline en este PLAN.
- **T6 — Fuzzing/property-based (cerrado):** `textformatter`, `messages`, bytecode `iflow-16` y loader `iflow-wasm` con jqwik 1.8.5; campaña nocturna con 10 000 intentos por propiedad.
- **T7 — Performance/soak (cerrado):** `loadtest` y `performance` tienen benchmarks JMH
  (`MessageProcessingBenchmark` y `PerformanceComponentsBenchmark`). `performance` publica
  `PerformanceProbe`, `PerformanceRegressionGate`, `PerformanceBaselineStore` y el snapshot
  p99/throughput/heap; `loadtest` ejecuta el soak real con `performanceGate` contra
  `src/loadtest/config/performance-baseline.properties`, con umbrales independientes de 10 % por
  defecto y alerta + salida distinta de cero ante regresión superior al umbral. La medición usa
  mediana de 5 rondas para amortiguar ruido transitorio; el baseline se regenera explícitamente con
  `-PsoakUpdateBaseline=true`.

### Matriz T5 — regresión P0/P1 (cerrada)

| Hallazgo | Causa corregida | Fix | Test de regresión |
|---|---|---|---|
| **TF-001** | El pipeline exigía features concretas y bloqueaba el arranque si faltaban | `f106f904`, `da526380`, `7cb6ff8f` | `PipelineContractsTest.emptyPlanIsValidButHasNoPipeline`; `PipelineEngineTest.absentStageIsTracedAsSkipped`, `emptyPlanReturnsNoPipelineAndDeliversNothing` |
| **TF-002** | `PERMISSION`/`WORLD` sin qualifier entregaban a todos | `9009bdc8` | `PipelineIntegrationTest.permissionDirectionWithoutQualifierDeliversNobody`, `permissionDirectionWithBlankQualifierDeliversNobody`, `worldDirectionWithoutQualifierDeliversNobody` |
| **TF-003** | Telegram conservaba el token en `baseUrl` y en `String` temporales | `18baec3e` | `TelegramSinkTest.tokenIsNeverKeptInAStringFieldAndCloseZeroesTheBuffer` |
| **TF-004** | HTTP/WebSocket guardaban secretos en `String` y comparaban con `equals` | `18baec3e` | `SecretTest.constantTimeEqualsRejectsNullsAndDifferentValues`, `closeClearsStoredCharactersAndFailsClosed`; `HttpSinkTest.secretsAreStoredAsCharBuffersAndClearedOnClose`; `WebSocketSyncSinkTest.secretsAreStoredAsCharBuffersAndClearedOnClose` |
| **TF-005** | `broadcast` devolvía éxito aunque los sinks descartaran el mensaje | `37e2c488` | `DefaultSyncBusTest.sendReportsFailureWhenQueueIsFullAndAllowsRetry`, `broadcastFansOutOnlyTheLeastCommonMultiple` (regresión original en `37e2c488`) |
| **TF-006** | `broadcastAsync` sondeaba la cola sin timeout ni identidad de mensaje | `553365ca` | `DefaultSyncBusTest.sendWaitsForThisMessageNotForAnEmptyQueue`, `sendTimesOutWhenTheSinkNeverReturns`, `sendFailsAfterRetriesAreExhausted`, `duplicateReturnsNoResultsAndDoesNotDeliverAgain` |
| **TF-007** | `ExtensionManager` vivía paralelo al runtime y no se cargaba | `fb933a5e` | `ExtensionModuleIntegrationTest.loadsExampleExtensionThroughModuleHostAndStopsIt` |
| **TF-009** | Repositorios remotos aceptaban HTTP y paquetes de otro origen; `file://` sin contención local | `fb933a5e` | `RepositoryUrlPolicyTest.acceptsHttpsRemoteAndSameOriginPackage`, `rejectsRemoteHttpRepositoryAndCrossOriginPackage`, `allowsFileOnlyInsideLocalRepository`; `RepositoryManagerTest.parseRepoConfig_rejectsHttpRemoteAndNonLocalFile`, `rejectsLocalIndexPackageEscapingRepositoryDirectory` |
| **TF-010** | El rebuild/cierre del pipeline podía rechazar un dispatch en vuelo o perder su trabajo | `fb933a5e` | `PipelineEngineTest.closeWaitsForInFlightDispatchAndDoesNotShutDownWorkersUnderIt` |

TF-009 no implementa firma de paquetes: ADR-003 y ADR-029 excluyen firmas, pinning y certificados
en esta fase. La garantía vigente es HTTPS obligatorio para repositorios y paquetes remotos,
`file://` solo para repositorios `LOCAL`, mismo origen entre paquete e índice y contención del
paquete local dentro del directorio del repositorio.

TF-011 se cerró con medición, no con paralelismo por defecto. El benchmark
`MessageProcessingBenchmark.dispatcherMultipleRecipients` ahora resuelve 50 actores reales vía
`Direction.all()` (antes el fixture devolvía uno y los 50 destinatarios se descartaban) y
`dispatcherMultipleRecipientsParallel` repite el despacho con `iflow.engine.parallel=true`. Perfil
de humo con `:src:loadtest:jmh`: 50 destinatarios secuenciales ≈0,5–1,4 ms/op; el fan-out
paralelo fue ≈0,7–1,4 ms/op, sin mejora a esa escala;
un destinatario ≈12–36 µs/op. `TranslationService` ya cachea por backend/texto/idioma y deduplica
peticiones en vuelo (`TranslationServiceCacheTest`), así que la latencia remota no crece linealmente
con destinatarios del mismo idioma. Se documentó el contrato síncrono en `MessageDispatch` y en
`src/host/README.md`: los adaptadores que despachan desde un hilo de tick deben descargar la
llamada; `iflow.engine.parallel` solo reparte destinatarios y no hace `dispatch` asíncrono.

TF-012 queda parcial: la integración web ya corre en `npm run check` (y CI la ejecuta además como
paso propio). `tests/integration/suite.cjs` construía un `.flow` con el contenedor anterior a
ROM2 y por eso la hidratación de ROMs fallaba; el fixture se actualizó al layout ROM2 con trailer
SHA-256 y los 10 harnesses de integración pasan. El E2E real con servidores Paper/Fabric/Velocity
sigue bloqueado por la release `1.0.0` y vive en E2E.1.

Objetivo de cobertura: líneas/branches ≥ 70 % en producción y ≥ 90 % en SPI/API pública. Los gaps
conocidos por debajo de 70 % son `sync-fabric`, `sync-discord-jda`, `fabric-host`, `spigot-host`,
`transport`, `sync-velocity`, `sync-discord`, `messages`, `coretranslator`, `iflow-firewall`,
`sync-websocket`, `sync-velocity-core` y `observability`. La tabla completa es un snapshot histórico;
se regenera con `tools/project-metrics/`.

## E2E.1 — betatesting posterior a `1.0.0`

Probar manualmente todas las features en Spigot/Paper, Fabric y Velocity reales, con matriz de
versiones y evidencia. No es un smoke test de carga. Registrar el resultado y declarar **desconocida**
toda combinación no probada. Los fallos se corrigen en la línea beta; estabilidad y producción se
declaran solo al cerrar este ciclo.

## Decisiones abiertas y deuda

- **PL-2:** cerrado; el detalle de superficies, conformidad VM/Wasm y deuda de nomenclatura está
  en «PL-2 — superficie de acciones sync: cerrado».
- **`iflow-wasm`:** falta decidir nombre/artefacto definitivo, compilador/WASI y límites. El ABI de
  imports, la validación de exports, el hash y el hot-reload están cerrados en ADR-031/ADR-033.
- **ChatTranslator CT5:** el panel de backend de traducción sigue diferido con el editor web.
- **Plataformas:** Spigot/Paper smoke, Fabric probe y Velocity tests de paquete; todo lo demás es
  desconocido hasta E2E.1.
- **ADR-005:** su ventana MMIO de 256 B en `0x0F00–0x0FFF` rige `iflow-16`; `iflow-32` se rige por
  ADR-037. La nota de ámbito está en el ADR.

## Bloqueos y autorizaciones

- V6 cerrado; C0–C5 cerrados contra el ISA v3 (con la extensión atómica de
  64 bits de ADR-037): slices escalar, de agregados (incluido paso y retorno por
  valor), de 64 bits, de asm inline, atómicos de 1/2/4/8 bytes, soft-float
  binary32/binary64, `crt0`, `libiflow` con helpers consolidados y arena
  explícita, `stdatomic.h`, optimización `-O1` determinista y CLI `iflow-cc` con
  múltiples unidades verificados; no queda trabajo abierto en V6.
- PL-5 y PL-6 ya no están bloqueados por V4; mantienen sus decisiones abiertas.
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
