# Especificación de Reorganización Documental y Operativa (`AGENTS.md`, `docs/workdir`, `docs/prompts`)

## 1. Contexto esencial y diagnóstico de funcionamiento
- **Entorno y modelo:** Agente de programación **OpenCode** usando **DeepSeek V4.1 Flash** (alternando el nivel de razonamiento según convenga a cada tarea o momento) sobre un repositorio mono-agente mediano/grande de **49 módulos Gradle**, políglota (**Java, Python, Assembler, C, JS, HTML, CSS**) y con un componente crítico de ~8,000 líneas (máquina virtual con CPU propio, ABI, IR, intérprete y compilador incremental como `tools/iflow-c`).
- **Por qué funciona esta base:** El alto rendimiento en este código base no depende de improvisar en un razonamiento largo, sino de anclar el trabajo en **documentación estructurada, slices pequeños y verificaciones deterministas** (suites de tests, `build`, `checkArchitecture`, `checkLocks`, commits acotados y sin push salvo orden explícita). Apoyarse en esta base permite sostener el trabajo tanto en tareas acotadas como en análisis profundos en zonas críticas (ABI, decodificación/ejecución de VM/CPU, cruces entre lenguajes e invariantes entre módulos).
- **Multi-arquitectura adoptada (mono-agente):**
  1. **Spec-Driven / Contract-First:** Especificaciones y diseños previos antes de codificar (`docs/prompts/diseno`, `docs/prompts/especificaciones`), fijando alcance, invariantes, ABI/contratos y criterios de aceptación.
  2. **Roles Separados:** El humano lidera el diseño teórico y el criterio arquitectónico del sistema; la IA genera/refina prompts técnicos de ejecución y ejecuta slices acotados con la profundidad de razonamiento que requiera cada paso.
  3. **Memoria en Capas:** Separación explícita entre corto plazo/estado vivo (`PLAN.md` y bitácoras de trabajo en `docs/workdir`), mediano plazo/decisiones de diseño (ADR) y largo plazo/principios rectores y reglas de uso documental (`filosofia.md`).
  4. **Bucles de Verificación Determinista y Control de Contexto:** Validación objetiva mediante tests y gates de Gradle, minimizando re-lecturas masivas tras compactaciones mediante notas puntuales en el plan activo.

## 2. Principios de estructura documental obligatorios

### 2.1 `AGENTS.md`: puntero puro sin duplicación
- Contendrá **únicamente** la referencia a `filosofia.md` (y, si aplica, la ruta canónica de `docs/workdir/PLAN.md` o `docs/prompts/` solo como punteros de ubicación sin explicaciones).
- **Prohibido** incluir en `AGENTS.md` resúmenes de arquitectura, reglas de estilo, listas de comandos o descripciones de cómo trabajan los módulos: todo resumen duplicado arriesga desincronizarse de `filosofia.md` y contamina el contexto innecesariamente.

### 2.2 `filosofia.md`: eje normativo y de gobernanza
- **Estilo de programación y criterios técnicos:**
  - Priorizar cambios pequeños, legibles y trazables por slice frente a reescrituras amplias.
  - Explicitar y preservar invariantes (ABI, registros/pares, alineación, tamaño de slots, semántica de tipos/signo/cero/NaN, fronteras de módulos y cruces Java ↔ C/Assembler/Python/JS).
  - No ocultar errores ni inventar comportamientos no especificados; fallar o rechazar explícitamente (`IFC0008` o equivalente) cuando un feature aún no está implementado en la fase actual.
  - Mantener el árbol limpio y no hacer `push` salvo instrucción explícita.
- **Función de cada archivo/carpeta:**
  - `AGENTS.md`: punto de entrada mínimo que apunta a `filosofia.md`.
  - `filosofia.md`: normativa estable de estilo, flujo de trabajo, uso de documentos y gobernanza estructural.
  - `docs/workdir/PLAN.md` (y bitácoras de trabajo en `docs/workdir/`): estado vivo del slice actual, decisiones operativas puntuales, notas críticas que deben sobrevivir a compactaciones, estado de verificación y siguiente paso concreto.
  - `docs/prompts/diseno/` y `docs/prompts/especificaciones/`: diseños previos, contratos técnicos, criterios de aceptación y prompts accionables por slice.
  - ADR (si aplica en el repo): decisiones arquitectónicas de mediano/largo plazo con contexto, decisión y consecuencias.
- **Cuándo leer cada documento:**
  - Al iniciar sesión o **tras una compactación de memoria**: leer `filosofia.md` (si no está ya cargado o se requiere reanclaje) y `docs/workdir/PLAN.md` (más las notas/especificación del slice activo).
  - Al diseñar o iniciar un slice nuevo: leer la especificación/diseño correspondiente en `docs/prompts/` y los ADR relevantes antes de tocar código.
  - Al depurar un fallo o bloqueo: consultar las notas activas de `docs/workdir/` y los tests/contratos del módulo afectado antes de proponer parches.
- **Cuándo escribir/actualizar cada documento:**
  - `docs/workdir/PLAN.md`: al abrir un slice, al registrar hallazgos/reglas puntuales que no pueden perderse si se compacta la sesión, y al cerrar un slice (dejando claro qué quedó hecho, verificado y cuál es el siguiente slice).
  - `docs/prompts/diseno/` y `docs/prompts/especificaciones/`: al definir o refinar el contrato/alcance de un feature o slice antes de implementarlo (o al actualizar criterios acordados).
  - `filosofia.md`: solo cuando cambie la filosofía técnica, las reglas operativas o el contrato de uso documental (respetando la regla de autorización explícita para cambios estructurales).
  - `AGENTS.md`: prácticamente nunca; solo si cambia la ubicación canónica de `filosofia.md`.
- **Gobernanza de cambios estructurales en el uso de archivos:**
  - **Cuándo NO cambiar estructuralmente:** durante la ejecución normal de un slice, al corregir bugs, al compactar memoria, para "simplificar por cuenta propia" o para fusionar/repartir responsabilidades entre `AGENTS.md`, `filosofia.md`, `docs/workdir` y `docs/prompts` sin que se haya pedido.
  - **Cuándo SÍ puede cambiarse estructuralmente:** cuando una limitación real del flujo lo justifique (por ejemplo, fricción recurrente tras compactaciones, solapamiento grave entre carpetas o incorporación de un nuevo tipo de artefacto de proyecto) **y exista autorización explícita del usuario**.
  - **Regla absoluta:** **Queda estrictamente prohibido cambiar estructuralmente el uso de los archivos de forma autónoma; cualquier cambio estructural requiere autorización explícita previa del usuario.**

### 2.3 Alineación entre `docs/workdir` y `docs/prompts`
- `docs/workdir` responde a **"¿en qué estamos ahora, qué debemos recordar si se compacta y qué pasó al verificar?"** (estado vivo y de corto plazo).
- `docs/prompts` responde a **"¿qué vamos a construir, bajo qué contrato/diseño y con qué prompt o especificación?"** (especificaciones, diseños y prompts accionables).
- Evitar duplicar especificaciones largas dentro de `PLAN.md` o mezclar notas efímeras de depuración dentro de `docs/prompts/especificaciones/`.

## 3. Pasos de reimplementación y reorganización

### Paso 1: Auditar el estado actual del repositorio
- Inspeccionar `AGENTS.md`, el contenido actual de `docs/workdir/`, `docs/prompts/` y cualquier referencia existente a filosofía o reglas de agente en el repo.
- Identificar duplicaciones de instrucciones, información obsoleta, archivos huérfanos y mezclas entre notas de trabajo temporal y especificaciones de diseño.
- No modificar nada antes de tener claro qué información se conserva, se consolida en `filosofia.md` o se reubica.

### Paso 2: Redactar o actualizar `filosofia.md` como fuente maestra de reglas y uso documental
- Consolidar en `filosofia.md`:
  - Estilo de programación y disciplina de cambios incrementales con validación automática.
  - Contrato de uso de `AGENTS.md`, `docs/workdir` y `docs/prompts` (propósito, momento de lectura, momento de escritura).
  - Protocolo de continuidad tras compactaciones de memoria (qué anotar de forma breve y puntual en el plan activo para no perder contexto ni gastar tokens re-explorando).
  - Sección explícita de **Gobernanza Estructural de Documentos**: reglas claras de cuándo *no* alterar la estructura/uso de los archivos y la condición obligatoria de **autorización explícita del usuario** antes de cualquier cambio estructural en el uso de los documentos.

### Paso 3: Podar `AGENTS.md` para dejar solo referencias a `filosofia.md`
- Reescribir `AGENTS.md` para que contenga **únicamente** la referencia a `filosofia.md` (sin párrafos explicativos, listas de reglas repetidas ni resúmenes paralelos).
- Verificar que no quede contexto duplicado entre `AGENTS.md` y `filosofia.md`.

### Paso 4: Reorganizar `docs/workdir` y `docs/prompts`
- **En `docs/workdir`:** Estructurar el espacio de trabajo activo y seguimiento (incluyendo `PLAN.md` y archivos de trabajo/bitácora correspondientes) orientado a estado vivo del slice, notas clave que sobreviven a compactaciones, verificación ejecutada y próximo paso concreto.
- **En `docs/prompts`:** Ordenar los documentos de diseño, especificaciones y prompts técnicos (por ejemplo, `diseno/`, `especificaciones/` o convenciones coherentes con la estructura ya existente del repo) para que sirvan como contratos claros de entrada a cada slice.
- Actualizar referencias rotas entre `PLAN.md`, `docs/workdir`, `docs/prompts` y `filosofia.md` sin alterar la lógica del código fuente ni los tests del proyecto.

### Paso 5: Verificación de integridad documental y del repo
- Revisar el `git diff` y `git status` para confirmar que:
  - `AGENTS.md` solo referencia `filosofia.md` sin duplicar descripciones.
  - `filosofia.md` contiene estilo de programación, reglas de lectura/escritura de cada archivo de `docs` (incluido `AGENTS.md`) y la regla de autorización explícita para cambios estructurales.
  - No se tocaron archivos de código fuera de lo necesario (o se mantuvieron intactos si el slice es solo documental).
  - Si aplica, ejecutar los checks/gates correspondientes del repo para asegurar que todo sigue limpio y coherente.

## 4. Criterios de aceptación y restricciones
- **Restricción de alcance:** Ejecutar únicamente la reorganización documental especificada; no realizar cambios estructurales no autorizados en el uso de los archivos ni hacer `push` si no se solicita explícitamente.
- **Criterio de cierre:** Entregar un resumen claro de los archivos creados/actualizados, dónde quedó cada responsabilidad y qué verificar antes de hacer commit.
