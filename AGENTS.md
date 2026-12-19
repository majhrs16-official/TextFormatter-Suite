# AGENTS.md — TextFormatter Suite

> Instrucciones persistentes para agentes. Se cargan al iniciar la sesión y se reaplican después de cada compactación.

## Lectura obligatoria y compactación

Antes de trabajar, lee completos:

- `docs/prompts/contexto/philosophy.md`
- `docs/workdir/PLAN.md`

De `docs/workdir/ADR.md` lee el índice/encabezados y todas las ADR, enmiendas y contratos delegados aplicables a la tarea. Si la tarea modifica una decisión estructural, lee completas las ADR afectadas antes de editar.

Siempre que se limpie el contexto de trabajo por compactación, la primera acción obligatoria es releer el contexto normativo aplicable. Como mínimo se leen completos `philosophy.md` y `PLAN.md`, y del ADR las secciones aplicables a la tarea. No se edita, ejecuta ni reanuda ninguna tarea hasta terminar esa lectura. Solo después se continúa con el trabajo. El resumen de compactación es una ayuda, no la autoridad: no sustituye la relectura de los documentos.

`docs/workdir/AUDITORIA.md` no es lectura obligatoria: es el diagnóstico de la auditoría vigente y se consulta cuando el trabajo afecta a uno de sus hallazgos. Se edita solo mientras una auditoría **manual** está en curso; en una auditoría **agéntica**, o con el diagnóstico terminado, no se modifica: se reemplaza (véase «Documentación»).

La primera respuesta tras una compactación debe incluir literalmente esta frase:

> Siempre que se limpie el contexto de trabajo por compactación, la primera acción obligatoria es releer el contexto normativo completo. (véase docs/prompts/contexto/philosophy.md - C15)

Un resumen, un checkpoint o un reinicio de sesión que conserven el contexto no exigen esta relectura.

- En cada inicio o reinicio/compactación de contexto, carga y aplica siempre la skill `caveman` (modo `full`), adaptando sus reglas de compresión telegráfica al idioma español (sin artículos, saludos ni muletillas, manteniendo código y términos técnicos intactos).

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
- El estado operativo, los inventarios y las notas de cierre viven en `PLAN.md`; las decisiones estructurales viven en `ADR.md`.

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

## Gate

```sh
export JAVA_HOME=/opt/javac/x64/21
./gradlew build checkArchitecture checkLocks --no-daemon
```

Si se modifica el editor web:

```sh
cd src/web-editor
npm run check
```

Comprobación rápida de espacios y conflictos:

```sh
git diff --check
```
