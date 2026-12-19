---
name: Consolidar suite
description: Auditoría agéntica de consolidación, completitud e integración de TextFormatter Suite. Usa plan/rúbrica verificable, reemplaza AUDITORIA.md en un ciclo nuevo y no modifica código. Úsala cuando el usuario pida @consolidar, consolidar el proyecto, estimar completitud por módulo o preparación para producción.
---

# Consolidar suite (`@consolidar`)

## Cuándo usarla

- El usuario invoca `@consolidar` o pide consolidación, completitud, deuda, integración y preparación para producción de todo el repositorio o de un conjunto de módulos.
- No sustituye AUD-1/AUD-2: la revisión manual humana se registra aparte y no la ejecuta un agente.
- No es una auditoría de seguridad aislada ni una revisión de una sola función.

## Reglas duras

1. Solo lectura sobre código, configuración, tests, Gradle y documentos de diseño. No editar código ni `docs/prompts/` ni `docs/workdir/` salvo el informe de auditoría vigente al cerrar el ciclo.
2. No implementar correcciones, stubs ni parches durante la auditoría. Separar hallazgo de arreglo.
3. Antes de emitir conclusiones, leer completos `docs/prompts/contexto/philosophy.md` y `docs/workdir/PLAN.md`, y los ADR/especificaciones aplicables al alcance. Consultar `docs/workdir/AUDITORIA.md` solo como inventario inicial, nunca como prueba de estado.
4. El informe de auditoría **agéntica** se escribe al final reemplazando por completo `docs/workdir/AUDITORIA.md`; no se edita incrementalmente, no se añaden notas a un ciclo cerrado. Si no hay autorización para reemplazar el archivo, entregar el informe en la respuesta y no escribir.
5. Toda afirmación debe tener evidencia: ruta y línea, comando ejecutado con resultado o test. Lo no comprobado se marca `desconocido`; nunca se convierte en verde por compilación, nombre de clase, README o ausencia de error.

## Procedimiento

1. Fijar alcance y commit base; listar módulos de `settings.gradle` y código real (`find`, `git status`, `git log -1`).
2. Leer especificaciones, ADR, READMEs y `PLAN.md` del alcance. Extraer afirmaciones comprobables.
3. Inspeccionar implementación y flujo real: APIs/SPIs, pipeline, ciclo de vida, configuración, persistencia, concurrencia, errores, seguridad, plataforma y límites. Buscar stubs, no-ops, retornos vacíos, fallbacks silenciosos, aliases/legacy y desalineación contrato-código.
4. Revisar tests: qué comportamiento prueban, qué omiten, cobertura reportada si existe, regresiones P0/P1. Ejecutar solo comprobaciones read-only o gate cuando el alcance lo permita; guardar código de salida y resumen.
5. Revisar documentación y UX/UI: rutas, promesas, comandos, mensajes de error, compatibilidad real declarada y ausencia de documentación crítica.
6. Calificar con la rúbrica de abajo. Cada ítem es evidencia binaria (`cumple`, `incumple`, `desconocido`); `desconocido` no suma y se reporta aparte.
7. Producir hallazgos P0–P3 con impacto, evidencia y acción propuesta. Separar bug, incumplimiento, deuda estructural y límite legítimo.

## Rúbrica de completitud

Puntaje por módulo/dimensión 0–100 = `cumple / (cumple + incumple + desconocido) * 100`; informar también cuántos ítems son `desconocido`. Global = media ponderada:

| Dimensión | Peso | Comprobaciones mínimas |
|---|---:|---|
| Contrato y funcionalidad | 25 % | Cada capacidad prometida existe y falla explícitamente fuera de alcance |
| Integración con la suite | 20 % | API/SPI, pipeline, ciclo de vida, configuración y dependencias reales |
| Arquitectura y calidad | 15 % | Guard de arquitectura, límites de módulo, concurrencia, recursos y deuda |
| Tests y regresiones | 20 % | Tests de contrato, límites, fallos, cobertura y regresiones P0/P1 |
| Seguridad y operación | 10 % | Secretos, permisos, cuotas, fallo cerrado, logs, persistencia y recuperación |
| Documentación y UX | 10 % | Especificación, README, comandos/errores y estado honesto |

Si una dimensión no aplica, justificar y renormalizar pesos. Un módulo sin E2E real no se declara «listo para producción a gran escala»: como máximo queda `preparado con E2E desconocido` (ADR-034). El porcentaje mide cobertura de rúbrica, no rendimiento, escala ni estabilidad no probados.

## Formato del informe

Reemplazar `docs/workdir/AUDITORIA.md` con: encabezado (`Auditoría agéntica`, fecha, commit, alcance), resumen ejecutivo, tabla por módulo con puntaje y desconocidos, hallazgos P0–P3 con evidencia, matriz de cumplimiento, lista de `desconocido`, conflictos documentales y orden de consolidación propuesto. Sin addendas ni historial de ciclos anteriores (Git conserva el historial).
