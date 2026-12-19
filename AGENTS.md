# AGENTS.md — TextFormatter Suite

> Instrucciones persistentes para agentes. Se cargan al iniciar la sesión y se reaplican después de cada compactación.

## Lectura obligatoria y compactación

Antes de la primera acción de cada sesión o tarea, lee completo:

- `docs/prompts/contexto/philosophy.md`

No sustituyas esta lectura inicial por un resumen, checkpoint, memoria previa ni por el contenido de
este archivo. La relectura tras compactación es una obligación adicional, no la única.

`docs/workdir/PLAN.md` y `docs/workdir/ADR.md` no se cargan automáticamente. Consulta `PLAN.md`
cuando la tarea toque estado o planificación, y `ADR.md` (índice, ADR, enmiendas y contratos
delegados aplicables) cuando la tarea toque una decisión estructural o sus contratos.

Siempre que se limpie el contexto de trabajo por compactación, la primera acción obligatoria es
releer completo `docs/prompts/contexto/philosophy.md`. No se edita, ejecuta ni reanuda ninguna tarea
hasta terminar esa lectura. `PLAN.md` y `ADR.md` no se releen por compactación: se consultan cuando la
tarea los requiera. El resumen de compactación es una ayuda, no la autoridad: no sustituye la
relectura de los documentos.

`docs/workdir/AUDITORIA.md` no es lectura obligatoria: es el diagnóstico de la auditoría vigente y se
consulta cuando el trabajo afecta a uno de sus hallazgos. Se edita solo mientras una auditoría
**manual** está en curso; en una auditoría **agéntica**, o con el diagnóstico terminado, no se
modifica: se reemplaza (véase «Documentación»).

La primera respuesta tras una compactación debe incluir literalmente esta frase:

> Siempre que se limpie el contexto de trabajo por compactación, la primera acción obligatoria es releer el contexto normativo completo. (véase docs/prompts/contexto/philosophy.md - C15)

Un resumen, un checkpoint o un reinicio de sesión que conserven el contexto no exigen esta relectura
por compactación; no eximen de la lectura inicial indicada arriba.

- En cada inicio o reinicio/compactación de contexto, carga y aplica siempre la skill `caveman` (modo `full`), adaptando sus reglas de compresión telegráfica al idioma español (sin artículos, saludos ni muletillas, manteniendo código y términos técnicos intactos).

## Reglas operativas derivadas de `philosophy.md`

`docs/prompts/contexto/philosophy.md` es la fuente de verdad. Esta sección es la descripción
operativa que debe aplicarse en el punto de uso; si una regla C cambia en `philosophy.md`, actualiza
su descripción aquí en el mismo cambio. Ante divergencia, prevalece `philosophy.md`.

- **C1 — Documento vivo.** Al cerrar una tarea o tocar `PLAN.md`/`ADR.md`, poda el historial cerrado:
  solo queda lo vigente y Git conserva el historial. `PLAN.md` y `ADR.md` no acumulan secciones,
  filas ni notas de trabajo cerrado. Verificación: revisar el diff y ejecutar la comprobación
  documental del gate.
- **C2 — Romper para reestructurar.** Si la arquitectura actual no sostiene el modelo, reestructura y
  elimina el camino viejo; no parchees acoplamiento ni dejes implementaciones a medias.
- **C3 — Tests obligatorios por fase.** No cierres una fase sin código, tests, documentación,
  eliminación del camino viejo y gate verde.
- **C4 — Cada bug tiene su test.** Todo bug exige un test de regresión que falle sin el arreglo y pase
  con él.
- **C5 — No stubs silenciosos.** No devuelvas `parent`, `false`, vacío ni éxito fingido; lo no
  soportado falla de forma explícita o se marca `RESTART_REQUIRED`.
- **C6 — Pluralidad sobre monolito.** Mantén motores, backends e implementaciones como módulos
  independientes instalables y reemplazables; no fuerces un monolito.
- **C7 — Sin retrocompatibilidad prematura.** En pre-1.0 elimina el camino viejo en el mismo cambio;
  no conserves adaptadores, aliases, shims ni dobles lectores. Los módulos legacy independientes no
  son shims.
- **C8 — E2E real después de 1.0.0.** El betatesting/E2E manual de todas las features en
  Spigot/Paper, Fabric y Velocity reales va después de `1.0.0`; no declares probado, estable ni
  producción algo no probado. Fallos beta se corrigen en la línea beta.
- **C9 — Seguridad compartida.** El dueño del repositorio responde por lo publicado; el manager
  verifica SHA-256; hay sandbox por módulo; firmas y allowlists son defensa opcional.
- **C10 — `force` forzando de verdad.** `force` no omite conflictos en silencio: permite forzar
  instalaciones excluyentes con advertencia explícita.
- **C11 — `library/status` solo instalados.** El estado de ejecución no vive en `library/status`; si
  hace falta rastrearlo, va en un directorio temporal del manager.
- **C12 — Organización por capa técnica.** `src/` se organiza en `core`, `manager`, `host`, `sync`,
  `packages`, `tools` y `harness`; nombres y taxonomía exactos en ADR-043.
- **C13 — Hipótesis con evidencia.** No cierres fases ni recortes capacidades con supuestos; cita
  especificación, invariante, prueba o código real. Sin evidencia el estado es `desconocido`. Ante
  discrepancia entre ADR, PLAN y código, detente y pregunta; toda desviación requiere justificación y
  aprobación explícitas. Verifica paridad de capacidades e invariantes/rollback y no silencies
  asimetrías.
- **C14 — Documentación mínima y autorizada.** No agregues documentación en `docs/workdir/` ni
  `docs/prompts/` sin pregunta explícita y autorización; no crees auxiliares temporales;
  `docs/wiki/` es documentación de usuario; `AUDITORIA.md` solo se edita o reemplaza según su ciclo.
- **C15 — Relectura tras compactación.** Tras compactación, primera acción: releer completo
  `philosophy.md`; incluir la frase obligatoria; no reanudar hasta terminar. No releer `PLAN.md` ni
  `ADR.md` por compactación; `AUDITORIA.md` no es lectura obligatoria.
- **C16 — Consolidar antes de expandir.** No inicies una feature nueva con contratos desalineados,
  stubs, no-ops, fallbacks silenciosos, deuda P0/P1 o gate rojo; consolida primero y declara el E2E
  con honestidad.
- **C17 — Consecuencia natural.** Prefiere que el comportamiento emerja del modelo general; un caso
  borde explícito solo se justifica si es inevitable, queda documentado y probado, y falla de forma
  explícita cuando no se cumple el contrato.
- **C18 — Completitud con evidencia.** Toda estimación de completitud exige rúbrica explícita y
  evidencia verificable; sin evidencia el estado es `desconocido`. Un porcentaje no sustituye el E2E
  real ni demuestra escala o estabilidad.
- **C19 — Sincronización de la descripción operativa.** Al cambiar cualquier regla C en
  `philosophy.md`, actualiza su descripción en esta sección en el mismo cambio. La fuente de verdad
  es `philosophy.md`.

## Autoridad documental

Ante una contradicción, aplica este orden:

1. ADR aceptado: `docs/workdir/ADR.md`.
2. Especificación vigente: `docs/prompts/especificaciones/`, `docs/prompts/diseno/storage.md` y
   los contratos delegados de ADR en `docs/prompts/diseno/` (`pipeline-sync-v1.md`,
   `iflow-32-contract.md`, `iflow-32-dispatch-event.md`).
3. Código real: evidencia de comportamiento, no autoridad normativa.
4. `docs/workdir/PLAN.md`: estado y trabajo activo; no crea contratos.
5. `.opencode/skills/`: procedimientos; no crean contratos.
6. `docs/wiki/` y documentos históricos: contexto, nunca estado vigente.

Si el ADR y el PLAN se contradicen, o el código no permite cumplirlos, detente y pregunta antes de elegir una salida.

## Documentación

- `docs/workdir/AUDITORIA.md` es el diagnóstico de la auditoría vigente. Una auditoría **manual** se edita mientras está en curso: cada fallo o inconsistencia que encuentra la revisión humana —función por función, en lenguaje natural— se anota ahí, y el archivo queda congelado al terminar el diagnóstico. Una auditoría **agéntica** no se edita nunca: su informe se reemplaza por completo. Un ciclo cerrado no se reabre ni recibe notas o addendas; el ciclo nuevo empieza reemplazando el archivo.
- Los documentos de diseño de `docs/prompts/` son de solo lectura, salvo instrucción explícita.
- No se agrega documentación adicional dentro de `docs/workdir/` ni `docs/prompts/` sin una pregunta explícita y su autorización.
- `docs/wiki/` queda excluida de esa prohibición porque es documentación de usuario, pero no es fuente de verdad.
- El estado operativo vigente, los inventarios activos y las notas de cierre vigentes viven en `PLAN.md`; las decisiones estructurales viven en `ADR.md`. El historial de trabajo cerrado no se conserva en documentos vivos: lo guarda Git.
- Al tocar `PLAN.md`/`ADR.md` o cerrar trabajo, poda el historial cerrado con la skill `clear-docs` o el procedimiento equivalente.

## Régimen pre-1.0

- Todo se alinea a la base `1.0`: artefactos `1.0.0`, YAML con `config-version: 1.0` en la raíz.
- No se conservan adaptadores, aliases, shims, dobles lectores, rutas legacy ni migraciones en runtime.
- Los módulos legacy independientes (`iflow-firewall`, `CoreTranslator`) no son shims.
- `1.0.0` es la etiqueta de release de la base integrada. El betatesting/E2E real se ejecuta después; los fallos beta se corrigen en la línea beta.
- Los *breaking changes* son el modo normal hasta la `1.0` estable.

## Calidad y entrega

- Cada cambio deja código, tests, documentación y gate en verde.
- Cada bug necesita un test de regresión que falle sin el arreglo y pase con él.
- No se aceptan stubs, no-ops, fallbacks silenciosos ni estados falsos de éxito. Lo no soportado falla explícitamente o se marca `RESTART_REQUIRED`.
- No se hace `git push` sin autorización explícita.
- Los commits se escriben en español.
- No se acumula historial cerrado en los documentos vivos; Git conserva el historial.

## Checklist de cierre

Antes de declarar terminada una tarea o cerrar una sesión de trabajo:

- Apliqué las reglas C correspondientes de `philosophy.md`; si cambió una regla, sincronicé `AGENTS.md`.
- Si toqué `PLAN.md`/`ADR.md` o cerré trabajo, podé el historial cerrado y verifiqué que solo queda lo vigente.
- Código, tests, documentación y gate aplicables están verdes; todo bug nuevo tiene test de regresión.
- `git diff --check` no reporta errores.

## Gate

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew build checkArchitecture checkLocks --no-daemon
```

Si se modifica el editor web:

```sh
cd src/tools/web-editor
npm run check
```

Comprobación rápida de espacios y conflictos:

```sh
git diff --check
```

Comprobación documental (`PLAN.md` no debe contener secciones ni filas de trabajo cerrado; debe devolver vacío):

```sh
grep -nE '^## .*cerrad|\|[[:space:]]*Cerrado' docs/workdir/PLAN.md
```
