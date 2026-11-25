## Especificación: Bus de Eventos Formales en *Userspace* (Modelo Pub/Sub con `runlevel`)

### 1. Decisión Arquitectónica y Frontera de Responsabilidades

Para evitar condiciones de carrera sobre eventos únicos en un entorno multinúcleo y multiproceso sin inflar la complejidad del núcleo, el sistema separa el manejo de interrupciones físicas del despacho lógico de eventos:

* **Kernel (Capa de Interrupción / IRQ):**
* Captura la interrupción física o entrada cruda de hardware/host.
* Normaliza la entrada y la encola hacia el espacio de usuario sin exponer la mecánica de IRQ ni permitir que múltiples procesos compitan directamente por el registro de interrupción.


* ***Userspace* (Bus de Eventos Formales):**
* Transforma la entrada en un **Evento Formal** tipado con un ciclo de vida definido.
* Orquesta el enrutamiento, el orden de entrega por `runlevel` y el traspaso de estado entre los procesos suscritos.



---

### 2. Contrato de Suscripción

Cada `PROGRAM` o proceso registra sus suscripciones en el bus indicando:

| Campo | Tipo | Descripción |
| --- | --- | --- |
| `pid` / `program_id` | `uint32` | PID del proceso suscriptor destino. `0` es el bus; `1..0xFFFFFFFE` son procesos; `0xFFFFFFFF` es inválido. |
| `event_type` | `uint16` / Enum | Tipo de evento concreto al que responde (ej. `MSG_RECEIVED`, `CMD_EXEC`, `SYNC_UPDATE`), o el valor reservado `EVENT_ANY` (`0xFFFF`) para suscripción genérica. |
| `runlevel` | `uint8` / Enum | Nivel de prioridad/fase de ejecución dentro del ciclo del evento. |
| `reg_order` | `uint32` | Secuencia monotónica asignada en el momento del registro (desempate determinista). |

* **Regla de despertar:** El despachador solo invoca a los procesos suscritos al `event_type` exacto del evento o a `EVENT_ANY`.
* **Filtrado fino:** Es responsabilidad del proceso suscriptor evaluar condiciones específicas (canal, emisor, destinatario, correlación de variables o estado sincronizado) y retornar prematuramente si el filtro no se cumple.

### 2.1. Identificadores, contadores y capacidad

Los identificadores no se codifican en campos de 6 u 8 bits ni se derivan de un tope fijo de 64
programas o suscripciones. La máquina es de 32 bits y el espacio de direcciones es de 4 GiB; la
capacidad real la fija la RAM física y las tablas, no un contador estrecho.

| Identificador | Tipo | Regla |
| --- | --- | --- |
| `pid` / `program_id` | `uint32` | `0` es el bus; `1..0xFFFFFFFE` son procesos; `0xFFFFFFFF` es inválido. Contador monotónico; no se reutiliza antes de agotarse y agotarlo es error explícito. |
| `event_type` | `uint16` | Tipo exacto o `EVENT_ANY = 0xFFFF`. |
| `runlevel` | `uint8` | `0..3` canónicos (`EARLY`, `NORMAL`, `LATE`, `MONITOR`); el campo admite `0..255`. |
| `reg_order` | `uint32` | Orden de registro monotónico; sin wrap; agotarlo es error. |
| `event_seq` | `uint32` | Secuencia global monotónica; sin wrap; agotarla es error. |
| `mident` | `uint32` | Unidad de mensaje y journal compartida por la cadena. |
| `request_id` | `uint32` | Petición kernel → bus; monotónica; sin wrap. |
| `cancelled` | `uint32` atómico | `0` o `1`; único campo mutable de la cabecera. |

**Programas.** No hay un máximo contractual de 64 `PROGRAM` ni de 63 políticas. El cargador acepta
el bus y tantas políticas como permitan la RAM física, las tablas de páginas y el espacio de
direcciones. El TOC v3 admite hasta 65535 entradas (u16), lo que deja hasta 65532 `PROGRAM`; ese
límite de formato no se convierte en un tope de 64. Si no hay frames o tablas, la carga falla
explícitamente y no reutiliza un `pid` en silencio.

**Suscripciones.** La tabla es una estructura de capacidad dinámica; cada entrada activa ocupa
16 B y el bus mantiene su cuenta en 32 bits. La instantánea de un evento tiene exactamente el
tamaño de las suscripciones que coinciden, no un array fijo de 256. Si no puede asignar una
entrada, el registro falla con `FULL`; no hay un tope contractual de 64 ni de 256. Los anillos de
entrada y peticiones son buffers de tránsito: su tamaño es un parámetro de implementación y un
anillo lleno devuelve `BUSY`/`RAW_OVERFLOW`, nunca descarta una entrada.

---

### 3. Jerarquía de `runlevel` y Orden de Ejecución

El orden global de entrega para un mismo evento queda totalmente determinado por la tupla `(runlevel, reg_order)`:

1. **`EARLY` (Pre-validación y seguridad):** Filtros de acceso, bloqueo temprano, normalización inicial de metadatos.
2. **`NORMAL` (Procesamiento estándar):** Lógica principal de negocio, formateo, traducción o mutación de propiedades del mensaje.
3. **`LATE` (Post-procesamiento):** Ajustes finales dependientes de transformaciones previas o enrutamiento de salida.
4. **`MONITOR` (Observabilidad):** Auditoría, *logging*, métricas y telemetría (por contrato, no deben mutar ni cancelar el evento).

`LOWEST` y `HIGH` no son alias válidos de `EARLY` y `LATE`; el ABI solo acepta los cuatro valores
canónicos.

---

### 4. Semántica de Concurrencia, Mutación y Cancelación

* **Serialización por evento (mismo mensaje):**
* Un mismo evento/mensaje **nunca** se entrega en paralelo a dos procesos.
* Se despacha de forma estrictamente secuencial siguiendo `(runlevel, reg_order)`.
* Al finalizar cada suscriptor, los cambios realizados sobre el *payload* o metadatos del evento se heredan íntegramente al siguiente suscriptor en la cadena (garantizando consistencia de memoria antes del traspaso de turno).


* **Paralelismo entre eventos (mensajes distintos):**
* Eventos/mensajes independientes sí pueden despacharse y ejecutarse de forma paralela o concurrente en distintos núcleos (o intercalarse mediante *preemption* del *scheduler*), siempre manteniendo aislado el contexto de cada evento.


* **Propiedad de cancelación explícita:**
* El evento incluye un campo booleano/atómico `cancelled` (inicializado en `false`).
* Si un proceso establece `cancelled = true`, el bus **no interrumpe** la cadena ni oculta el evento a los suscriptores restantes.
* Es responsabilidad de cada proceso subsiguiente inspeccionar `cancelled` al inicio de su ejecución y decidir si aborta su procesamiento o actúa explícitamente sobre el evento cancelado.



---

### 5. Compromisos (*Trade-offs*) Aceptados

* **Latencia secuencial por mensaje:** Un suscriptor lento retrasa a los siguientes suscriptores del mismo mensaje; se acepta como costo necesario para garantizar mutaciones deterministas sin bloqueos complejos ni carreras de datos.
* **Estados parcialmente mutados tras cancelación:** Si un proceso modifica campos y posteriormente (él u otro proceso) marca `cancelled = true`, los suscriptores posteriores observarán el estado acumulado hasta ese punto.
* **Desacoplamiento del despachador:** El bus no interpreta reglas de negocio ni filtros complejos; se mantiene como una pieza genérica, agnóstica y reutilizable.

---

### Resumen para `PLAN.md` (Tareas de V4)

* [ ] **V4-1 — Estructura del Evento Formal y Bus en *Userspace*:** Definir cabecera de evento (`event_type`, `cancelled`, metadatos y *payload*) y tabla de suscripciones ordenada por `(runlevel, reg_order)`.
* [ ] **V4-2 — Puente Kernel IRQ → Evento Formal:** Implementar en el *kernel* la captura de entrada cruda/IRQ y su publicación limpia hacia la cola del bus en *userspace*.
* [ ] **V4-3a.1 — Contadores anchos y capacidad dinámica:** Sustituir el `PIDENT` de 16 bits, el tope de 63/64 programas, la tabla de 256 suscripciones y la instantánea fija por un PID de 32 bits y capacidad derivada de la RAM; actualizar ABI, kernel, bus, router, fixture y pruebas. El contrato delegado (`iflow-32-contract.md` §6/§8/§9/§10) ya quedó alineado en esta corrección.
* [ ] **V4-3 — Despachador Secuencial por Evento / Paralelo entre Eventos:** Asegurar herencia de estado mutado entre suscriptores del mismo evento y ejecución concurrente en multinúcleo para eventos distintos.
* [ ] **V4-4 — Pruebas de Contrato:** Validar orden por `runlevel` + `reg_order`, herencia de mutaciones, propagación de `cancelled`, suscripción por tipo + `EVENT_ANY` y aislamiento bajo carga multinúcleo.
