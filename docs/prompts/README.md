# Prompts de TextFormatter Suite

Material de referencia para trabajar en el repositorio: **fuentes de verdad que
se consultan**.

## Prompt frente a skill

Los dos conceptos se confunden porque ambos son texto que guía al agente. La
diferencia es qué se hace con ellos:

| | `docs/prompts/` (prompt) | `.opencode/skills/` (skill) |
|---|---|---|
| Qué es | material de **referencia**: se consulta | **procedimiento**: se ejecuta (inspeccionar → producir → validar) |
| Quién lo activa | tú, al aportarlo a la conversación | el agente, cuando la tarea encaja (`@id` para forzarlo) |
| Estructura | Markdown suelto | `SKILL.md` + `references/` |
| Efecto | informa | produce o modifica artefactos y verifica el resultado |

**Test:** ¿se puede ejecutar de principio a fin y verificar el resultado? Sí →
skill. No, es una fuente de verdad que se lee → prompt.

**Corolario:** si una skill *consume* un documento como especificación de
referencia, ese documento es un prompt. Por ejemplo, `@auditar-modulo` evalúa el
Manager contra `diseno/manager-v2.md`: la skill es el procedimiento, la
especificación es el prompt.

## Estructura

| Directorio | Contenido |
|---|---|
| `contexto/` | Contexto del proyecto y principios de ingeniería para arrancar una sesión. |
| `diseno/` | Especificaciones de diseño y reingeniería de componentes. |
| `especificaciones/` | Contratos de formato (`yml`, JSON) que valida el código. |

```text
contexto/proyecto.md                     objetivos, reglas y módulos del proyecto
contexto/philosophy.md                   filosofía y principios de ingeniería
diseno/storage.md                        layout canónico de configuración en disco
diseno/storage-module.md                 contrato de storage-core y storage (YAML/JSON)
diseno/sync-ingress.md                   ingreso sync, origen, anti-eco y ACK
diseno/consolidacion.md                  orden de consolidación previa a features
diseno/iflow-vm-blocks.md                bloques hardware de VM y BIOS/XIP
diseno/velocity.md                       federación de chat Velocity (ADR-039)
diseno/iflow-cpu-design.md               documento histórico de diseño del CPU virtual de iFlow
diseno/iflow-cpu-implement.md            especificación técnica de referencia v3 de iflow-vm (32 bits)
diseno/iflow-32-contract.md              contrato de máquina, ISA y ABI HOST v3 de iflow-32 (ADR-037)
diseno/iflow-32-dispatch-event.md        bus de eventos formales en userspace de iflow-32 (ADR-037 §6.2)
diseno/pipeline-sync-v1.md               contrato del pipeline y sincronización (ADR-036)
diseno/logger.md                         diseño del sistema de logging
diseno/manager-v2.md                     reingeniería del Module Manager (APT/dpkg)
diseno/chattranslator.md                 fachada de traducción y contrato de proveedores
diseno/metrics.md                        métricas y rúbrica de madurez
diseno/web-editor.md                     diseño del Web Editor (F6)
especificaciones/commands-v2.md          contrato de commands.yml (base 1.0; v2 = revisión del esquema)
especificaciones/extension-v1.md         contrato de extension.yml (base 1.0)
especificaciones/config-schema-v2.2.md   contrato de import/export del Web Editor (base 1.0)
especificaciones/testing.md              prompt maestro de caos, seguridad y casos límite
```

### Criterio de carpetas

El directorio indica el **propósito**, nunca el nombre del fichero:

- un directorio nuevo se justifica cuando hay (o se esperan) varios ficheros de
  esa naturaleza;
- un fichero va al directorio de su propósito, no a uno propio.

## Procedimientos (skills)

Los documentos que son procedimiento no viven aquí: son skills de proyecto en
`.opencode/skills/`, con `SKILL.md` (el procedimiento) y `references/` (el texto
detallado, que el agente lee solo si lo necesita).

| Skill | Procedimiento |
|---|---|
| `@auditar-proyecto` | Auditoría integral del proyecto contra el código real. |
| `@consolidar` | Auditoría agéntica de consolidación, completitud y preparación con rúbrica. |
| `@auditar-iflow` | Auditoría forense de iFlow (VM, ISA, memoria, compilador). |
| `@auditar-modulo` | Auditoría de un módulo contra su especificación de referencia. |
| `@generar-codeguide` | Genera o regenera la CodeGuide (`src/README.md` y módulos). |
| `@generar-readme` | Reestructura y mantiene el `/README.md` raíz. |
| `@juzgar-rubrica` | Evalúa documentación e implementación real y escribe `judge_scores.csv`. |

## Cuándo se elimina un prompt

Un prompt ya implementado que no se vaya a reutilizar **se elimina**; no se
mantiene como histórico. Lo histórico va a `docs/workdir/`.
