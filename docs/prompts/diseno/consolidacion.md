# Consolidación previa a nuevas features

> **Estado:** propuesta aceptada como orden de trabajo (2026-12-19). No implementa código ni
> autoriza features nuevas. Decisiones estructurales: ADR-040 a ADR-045. Skill:
> `.opencode/skills/consolidar/SKILL.md`.

## Objetivo

Consolidar la suite existente antes de incorporar features nuevas. Un terreno verificable primero;
después expansión. La consolidación incluye contratos, nombres, taxonomía, configuración,
empaquetado, auditoría y pruebas, sin convertir el proyecto en una plataforma fuera de su nicho de
texto.

## Definición de consolidado

Un módulo está consolidado cuando: su contrato vigente, código, tests, documentación y configuración
coinciden; el gate aplicable está verde; no tiene stubs, no-ops, fallbacks silenciosos ni rutas
legacy; sus dependencias y límites están verificados; sus riesgos P0/P1 abiertos son cero; y su
estado E2E se declara (`probado` o `desconocido`), sin fingir producción.

## Orden de trabajo

1. Ejecutar `@consolidar` y obtener inventario verificable; no editar código durante la auditoría.
2. Cerrar decisiones y contratos: ADR-040 (bloques VM), ADR-041 (BIOS/XIP), ADR-042 (bootstrap y
   empaquetado), ADR-043 (nombres y taxonomía), ADR-044 (`storage`), ADR-045 (ingreso sync).
3. Aplicar cambios mecánicos de nombres/taxonomía con gate verde y sin mezclar semántica.
4. Implementar por fases los contratos anteriores, cada una con tests, documentación y eliminación
   de caminos viejos.
5. Solo con la base consolidada abrir features nuevas: sync social/Minecraft ampliado, backends de
   traducción, UI embebida en Minecraft y demás ideas del PLAN.

## Reglas

- Una idea nueva no justifica saltarse un contrato, un test o una fase; se registra como plan futuro.
- Los cambios mecánicos (mover directorios, renombrar artefactos) se separan de cambios semánticos.
- `storage-core`/`storage` no sustituyen la propiedad de configuración de cada módulo.
- El jar final puede incluir bootstrap/manager embebido, nunca features descargables.
- El sync ya es bidireccional: se amplía su contrato de ingreso, no se crea una dirección nueva.
- Lo no comprobado es `desconocido`; los porcentajes solo se publican con la rúbrica de `@consolidar`.

## Criterios de aceptación

Existen evidencias verdes de: auditoría de consolidación completada, taxonomía/nombres aplicados sin
aliases, ADRs enlazados en PLAN, y una lista ordenada de fases con gate y tests por fase. Ninguna
feature nueva se marca iniciada antes de cumplir el orden anterior.
