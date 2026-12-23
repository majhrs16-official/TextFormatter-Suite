# iflow-32 — VM de 32 bits (núcleo v3)

> **Estado:** motor v3 integrado en el hub. V3-1 (tiempo, quantum y watchdog configurable)
> implementado; V3-2 completado (`CORE_COUNT` 1..64, `COREID`, `SYSINFO`, atómicas, PIC por core,
> IPI, `TARGET`, vista `CoreMemory` por core, `MachineRuntime` por core, journal concurrente por
> mensaje, backend `.flowasm` v3 `iflow-as -f iflow-32` con ROM `FLOWROM` v4/`PRG3` y BIOS/XIP separado por ADR-047); V3-3
> completado (snapshot COW, apagado y reinicio en frío con NVRAM persistente); V4 completo: loader,
> hub/Router, kernel persistente, datos/bss, load addresses arbitrarias, aislamiento por unidad,
> bus de eventos V4-2, V4-3a.1 (`PIDENT` de 32 bits y capacidad dinámica), V4-3b (trabajadores de
> bus y paralelismo entre eventos), V4-4 (orden, herencia, cancelación, `EVENT_ANY`, conflicto y
> `DECISION_CONFLICT`) y aceptación V4. El scheduler de procesos guest está validado por
> `GuestSchedulerTest`: tres contextos, timer IRQ 0, round-robin y `CORE_COUNT` 1/2. La suite y el
> gate están verdes.
>
> Este módulo implementa el contrato de ADR-037: ISA v3 de 32 bits, MMU paginada, bus MMIO,
> dispositivos, PIC/timer y ABI `HOST` v3. No comparte núcleo, decoder, MMU, formato ROM ni ABI con
> [`iflow-16`](../16/); el hub selecciona una sola línea.

## Contenido

- `rom`: parser de la ROM v4 (`FLOWROM`), cabecera/TOC, `PRG3`, hashes, capacidades y separación de bytes de BIOS/programa; rechazo explícito de v3.
- `isa/v3`: decoder, ALU, registros, flags, CPU, CSR, traps, interrupciones y `VirtualClock`.
- `memory/v3`: `MachineMemory` compartida (RAM/ROM, MMIO, PIC, timer, UART, display, NVRAM, SYSINFO
  y mailbox con `TARGET` por core) y `CoreMemory` por core con CSR, MMU, TLB y reserva atómica
  propios.
- `execution/v3`: slice de ejecución del host con quantum de preempción, watchdog de paso
  configurable y avance de tiempo en `HALT`; `MachineRuntime` crea un `Cpu`, una vista `CoreMemory`
  y un `ExecutionEngine` por core, ejecuta solo el core que elige el llamador y marca core y VM como
  `FAULTED` si un paso supera el watchdog. No es un scheduler de guest: la política de procesos vive
  en el kernel y el quantum no es fuel ni un límite total de ejecución.
- `host/v3`: envelope TLV, identidad, capacidades y puente de servicios `HostBridge`; `HostAbi`
  abre un `HostContext` por `MIDENT` y `MessageJournal` conserva el write set provisional y el
  latch único de `ROUTE_DECISION` hasta el commit o aborto de la unidad. `V3HostBridge` resuelve el
  vocabulario `scope`/`property` de `docs/prompts/diseno/iflow-32-contract.md` §7.14 contra la
  unidad abierta, confirma la decisión y su write set como una sola operación atómica y valida que
  el canal consultado en `PERMISSION_CHECK` exista en el catálogo. Solo las políticas
  (`PIDENT 1..0xFFFFFFFE`) se registran en el bridge; el bus (`PIDENT 0`) no recibe capacidades y
  cualquier `HOST` suyo se deniega; `0xFFFFFFFF` es inválido.
- `engine/v3`: `Iflow32Router` implementa `Router`; carga `policy.flow` con al menos dos
  `PROGRAM` (bus primero, políticas `1..0xFFFFFFFE` después), arranca el kernel una vez por recarga,
  publica cada mensaje en el mailbox y mapea `DELIVER`→`LOG`, `CANCEL_EVENT`→`DROP` y
  `ERROR`→`REJECT`.
  El bus despacha en orden `(runlevel, reg_order)` y una segunda decisión de la misma unidad
  devuelve `DECISION_CONFLICT`. `Iflow32Activator` publica el router y el `IflowBackend`
  `iflow-32` para el hub.

## Tiempo y ejecución

- `VirtualClock` es un contador `u64` de nanosegundos virtuales. Avanza durante ejecución y espera,
  compara deadlines sin signo y solo se reinicia con la VM.
- `ExecutionEngine` aplica el slice de host de 1.000.000 de instrucciones o 50 ms de reloj de
  pared, lo que ocurra primero, configurable y no expuesto al ABI. Agotarlo devuelve `PREEMPTED`:
  conserva el estado arquitectónico, la RAM y el journal abierto, y el host puede reanudar el mismo
  core. No es un fallo, no termina el mensaje y no limita la vida de la VM.
- `WATCHDOG` solo se devuelve si el watchdog está activo y un único paso de guest tarda más de
  50 ms en retornar (excluyendo `HOST`). Marca el core como `FAULTED` y no confirma el journal
  abierto; no es una política de entrega ni un límite para programas largos. La comprobación es por
  paso: no interrumpe asíncronamente un `cpu.step()` que nunca retorne.
- El tiempo de pared consumido dentro de `HOST` no se cobra al quantum ni al watchdog. La acción
  queda acotada por su propio timeout; `TIMEOUT` solo describe esa acción, no la VM.
- No hay fuel, gas ni presupuesto total de ejecución en el ABI v3. `LIMIT` solo significa capacidad
  insuficiente del buffer de resultado. Antes de escribir un resultado, `HostAbi` verifica que todo
  el buffer sea escribible para no dejar bytes parciales si una página posterior falla. La
  admisión, la cola y el backoff son política del guest.
- Cuando el vCPU está en `HALT`, el motor avanza el reloj virtual hasta el siguiente deadline en vez
  de hacer busy-wait; el timer dispara la IRQ 0 y despierta la CPU.
- El timer compara `CMP` con `RDTIME` en orden unsigned, de acuerdo con el contador de 64 bits.

## Journal concurrente

- Cada mensaje tiene su propio `HostContext` y `MessageJournal`, indexado por `MIDENT`. Dos
  unidades en cores distintos no comparten escrituras ni el latch de `ROUTE_DECISION`.
- `PROPERTY_WRITE` valida la propiedad en el `HostBridge` y la guarda en el overlay; las lecturas
  posteriores de la misma unidad la ven (*read-your-writes*), pero otra unidad no la ve antes del
  commit.
- `DELIVER` compromete el write set y registra la decisión en una sola operación atómica.
  `CANCEL_EVENT` y `ERROR` registran la decisión sin aplicar escrituras; sin decisión, el journal
  se descarta.
- Una segunda decisión o una segunda mutación de canal en la misma unidad devuelve `CONFLICT` e
  invalida la unidad: se restaura el mensaje original y no se entrega nada. Las operaciones de una
  unidad se serializan por `MIDENT`; el commit usa además el lock de mutaciones globales del host,
  sin tomar un `machineLock` para ejecutar guest.
- Si el host rechaza la validación o el lote, el journal no publica escrituras y la unidad se cierra
  de forma explícita.

## Configuración

`Iflow32Config.load(ConfigStorage, Consumer<String>)` (capa de integración, paquete
`me.majhrs16.suite.iflow.config`) lee la clave `config` del módulo `iflow-32`; el backend activo
decide si el archivo canónico es `config/iflow-32/config.yml` o `config.json`. Los registros
`WatchdogConfig` y `CoreCountConfig` permanecen neutrales en `execution/v3`, sin imports de
runtime de la suite. El archivo debe declarar `config-version: 1.0`; el watchdog está activo por
defecto y solo se desactiva de forma explícita. `core-count` es 1 por defecto:

```yaml
config-version: 1.0
core-count: 1
watchdog:
  enabled: false
```

Un documento ausente mantiene el watchdog activo y un único core. Un valor que no sea booleano, un
documento inválido o una versión ausente/incorrecta fallan de forma explícita. Desactivar el
watchdog registra un `warn`, no cambia el quantum y deja sin recuperación un `cpu.step()` que no
retorne. `core-count` acepta el rango arquitectónico completo 1..64: el host crea un vCPU por core
y el kernel guest decide qué se ejecuta en cada uno. `Iflow32Activator` carga ambos ajustes al
activar el módulo.

El router exige además `config/iflow-32/policy.flow`, una ROM `FLOWROM` v4 con BIOS, BOOT y KERNEL
más al menos dos `PROGRAM` en orden bus → políticas. El primer `PROGRAM` es el bus, debe declarar
cero capacidades y se ejecuta como `PIDENT 0`; cada uno de los siguientes es una política, declara
al menos una capacidad y recibe `PIDENT 1..0xFFFFFFFE` en orden. `RomParser` valida cabecera, TOC
(hasta 65535 entradas), `PRG3`, SHA-256 y capacidades. El router acepta cualquier número de
programas que quepa en la TOC (máximo de formato 65532) y en la RAM; no hay tope de 64. Si el
archivo falta, está corrupto, declara menos de dos programas, invierte el orden o incumple las
capacidades, el backend se publica como no disponible, el hub aplica su política y cada ruta falla
con `REJECT` y el motivo explícito. No hay política por defecto ni ROM embebida.

## BIOS y ROM separados (ADR-047)

La ROM física de 16 MiB se divide en dos ventanas. La ROM de programas vive en
`0x0000_0000–0x00EF_FFFF` (hasta 15 MiB, solo lectura, datos supervisores, sin fetch) y el BIOS
XIP en `0x00F0_0000–0x00FF_FFFF` (hasta 1 MiB, R/X, supervisor, inmutable). El parser v4 extrae
el BIOS de su offset compacto, rellena esos bytes con cero en la imagen de programa y la máquina
mapea cada región por separado. El reset ejecuta el BIOS directamente desde `0x00F0_0000`; el
kernel guest sigue copiando BOOT/KERNEL/PROGRAM/RAM según TOC. Cualquier store, atómica o alias
escribible falla; un fetch de ROM de programa es `INSTRUCTION_FAULT` y una asignación con `U`, `W`
o sin `X` para BIOS falla de forma explícita. `RomParser` rechaza `formatVersion 3` y versiones
distintas de 4; no hay lector doble ni migración en runtime. El compilador emite v4 y exige
`.section .bios` en `0x00F00000` con `memSize == size`. `iflow-16` no cambia.

## Límites actuales

- El espacio de direcciones es de 32 bits (máximo arquitectónico 4 GiB); la RAM física configurable
  de ADR-037 es 16 MiB–1 GiB.
- No acepta el `.flow` de `iflow-16`; esa línea pertenece a ese módulo.
- V3 está completado: reloj, quantum, watchdog, multinúcleo y persistencia. V3-1 cubre reloj,
  quantum de preempción, watchdog de paso configurable y sleep/wake. V3-2 está completado: `CoreCountConfig`, `COREID`
  (`0x10A`, RO), `SYSINFO.CORE_COUNT`, `FEATURES` bit 6 y las atómicas `LR.W`/`SC.W`/`AMOADD.W`/
  `AMOSWAP.W`/`AMOAND.W`/`AMOOR.W` con reserva por core, invalidación por trap y rechazo de MMIO.
  También entrega el PIC con banco por core, `SOFT_IRQ` con línea/destino (IPI y broadcast) y
  `TARGET` en `TIMER` y `HOST_MAILBOX`; un destino fuera de `CORE_COUNT` es `BUS_ERROR`.
  `MachineMemory` comparte RAM, MMIO, PIC y reservas atómicas, `CoreMemory` separa CSR, MMU, TLB y
  reserva por core, y `MachineRuntime` crea CPU, quantum y watchdog por core. Las palabras alineadas
  de 32 bits se leen y escriben sin tearing sobre frames concurrentes; los dispositivos MMIO
  mutables serializan sus transacciones entre cores. Un cambio de page table no vacía la TLB ajena:
  el core destino debe ejecutar `SFENCE.VMA` tras la IPI; no hay shootdown automático del host. El
  journal concurrente por unidad de mensaje está implementado con overlay aislado, read-your-writes
  y commit solo en `DELIVER`. El backend `.flowasm` v3 (`tools/iflow-compiler/src/v3`, formato
  `iflow-32` de `iflow-as`) entrega secciones tipadas, directivas, encoder completo, ROM `FLOWROM`
  v4 y `PRG3`; `RomParser` acepta la ROM emitida y `InstructionDecoder` la decodifica. El kernel
  guest valida el multinúcleo con cola `AMOADD.W`, la IPI broadcast de línea 16, `SFENCE.VMA` y el
  TLB shootdown (`MulticoreKernelTest`), y el scheduler de procesos con timer IRQ 0, tres contextos
  y round-robin (`GuestSchedulerTest`). `MachineRuntime`
  conserva RAM, registros, timer y page tables entre slices y mensajes mientras la VM sigue
  encendida; `snapshotMemory()` toma un snapshot COW por frame solo con todos los cores detenidos y
  rechaza la operación si alguno ejecuta, `powerOff()` devuelve únicamente la NVRAM confirmada y
  `coldReset()` limpia RAM y registros conservando esa NVRAM. `CORE_COUNT` 1..64 está habilitado.
- `Iflow32Router` está cableado al hub: publica `Router`/`IflowBackend` con nombre `iflow-32` y no
  participa en el fallback de 16 bits. El motor v2 (`VmPolicyEngine`/`VmConfigLoader`/
  `Iflow16Activator`) no forma parte de esta línea.
- Ciclo de vida V4-3a.1: el kernel guest acepta el bus y N políticas —bus primero y políticas
  después— con N limitado por la TOC, la RAM y las tablas; no hay tope de 64/63. Los carga durante
  el arranque. El bus arranca con `PIDENT 0` y llama a `BUS_WAIT`; el kernel ejecuta cada política
  una vez, en orden de `PIDENT`, para que registre sus suscripciones y salga. A partir de ahí el
  kernel queda en `HALT` dentro de un bucle de espera. Cada mensaje se publica con `TYPE_MESSAGE`
  + IRQ 5: el kernel hace `ACK`, normaliza el descriptor crudo en la página compartida y despierta
  al bus; el bus construye el marco de evento, congela una instantánea de suscriptores, la ordena
  por `(runlevel, reg_order)` y ejecuta `BUS_ACTIVATE` para cada uno. El marco, `cancelled` y el
  payload se heredan entre suscriptores; `cancelled` es cooperativo y no corta la cadena. Cada
  política lee `message.content`, puede emitir `ROUTE_DECISION` y sale con `USER_EXIT`; el kernel
  restaura el bus, que responde y vuelve a `BUS_WAIT`. El router arranca el kernel **una sola vez**
  por recarga y reutiliza la VM; antes de cada activación el kernel recopia el segmento de cada
  política desde la ROM, hace zero-fill hasta `memSize` y limpia su pila, de modo que la RAM de la
  política no se hereda entre unidades. La tabla del bus, su cola y su estado sí persisten. Un
  fallo de ROM, un trap, el watchdog o la ausencia de decisión en toda la cadena producen `REJECT`
  explícito; tras un fault la máquina no se reutiliza y las rutas siguientes responden
  `RESTART_REQUIRED` hasta `reload()`. `boots()` expone el número de arranques para verificar la
  reutilización en tests.
- V4-3a.1 loader y mapa: el kernel asigna desde un heap físico que empieza en `0x02B00000` un
  descriptor de 64 B por programa, un contexto de 128 B por programa y un contexto idle de una
  página. Cada política recibe L1 y L2 propias, páginas de código para `memSize` y una página de
  pila; el bus conserva frames fijos. La base virtual de la política `p` es
  `0x06000000 + (p-1)*0x20000`, con pila en `... + 0x10000` y `SP = ... + 0x11000`. La página
  compartida vive en `0x052C0000` (solo bus); el marco de evento de 64 KiB en
  `0x053D0000..0x053DFFFF` usa las mismas páginas físicas en bus y políticas. Físico fijo del bus:
  compartida `0x028C0000`, marco `0x028C1000..0x028D0FFF`, pila `0x028D1000`, código `0x028D2000`;
  heap del bus `0x05400000..0x055FFFFF` -> `0x02900000..0x02AFFFFF` (tabla de 1 MiB con 65536
  entradas de 16 B y snapshot de 1 MiB, con high-water de 32 bits; si la tabla se llena, el alta
  devuelve `FULL`). Las tablas L1/L2 y los frames de cada política salen del heap
  dinámico, no de un stride físico fijo. El kernel valida magic/estructura `PRG3`,
  `memSize <= 64 KiB`, `loadAddress` alineada y rangos de código/datos; el bus debe declarar cero
  capacidades y cada política al menos una. `BUS_ACTIVATE` comprueba `PIDENT 1..0xFFFFFFFE`,
  alineación y el marco fijo; no revalida la suscripción, que pertenece al bus. El host sigue siendo
  el único que verifica SHA-256 y nombres de capacidad (`RomParser`); el guest revalida los rangos
  que consume. Un número de programas menor que dos o mayor que 65532, el orden invertido,
  capacidades incorrectas, `loadAddress` no alineada o fuera del rango, `memSize` mayor o datos que
  compartan página con código fallan con un marcador `BADxxxxxx` explícito, sin relocación ni
  fallback. Si el heap o las tablas se agotan, el kernel falla con `out_of_memory`; no reutiliza un
  `PID` en silencio. V4-3b y V4-4 están completados; el scheduler guest se cubre con
  `GuestSchedulerTest` y `scheduler.rom`.
