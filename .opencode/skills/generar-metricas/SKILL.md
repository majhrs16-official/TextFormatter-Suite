---
name: Generar métricas
description: Orquesta primero la evaluación de la rúbrica y después genera todas las métricas e imágenes del proyecto desde git, chat, analizadores y rúbrica. Pregunta por la ruta de los chats completos antes de regenerar las métricas. Úsala cuando el usuario pida generar, regenerar o actualizar todas las métricas o imágenes de docs/metrics.
---

# Generar todas las métricas (`@generar-metricas`)

## Cuándo usarla

- El usuario invoca `@generar-metricas` o pide generar/regenerar todas las
  métricas, los CSV de madurez y las imágenes de `docs/metrics/`.
- Esta skill ejecuta **las dos tareas en orden**: primero la evaluación
  cualitativa de la rúbrica (`@juzgar-rubrica`) y después la regeneración
  completa de métricas e imágenes.

## Aviso inicial obligatorio

Antes de ejecutar ningún script, notifica al usuario:

> Primero ejecutaré la evaluación de la rúbrica (`@juzgar-rubrica`) y después
> generaré todas las métricas (`@generar-metricas`).

Continúa directamente con la Fase 1. Detente únicamente para la pregunta
obligatoria de los chats antes de la Fase 2 o si falta un requisito bloqueante.

## Fase 1 — Evaluar la rúbrica (`@juzgar-rubrica`)

Trabaja desde `tools/project-metrics/`:

1. Genera la evidencia determinista:
   ```bash
   python3 judge.py
   ```
   Escribe dos paquetes por cada corte diario:
   `data/evidence/<fecha>.documentacion.md` y
   `<fecha>.implementacion_real.md`.

2. **Lee todos los paquetes de evidencia antes de puntuar.** No puntúes por
   inercia ni reutilices notas sin comprobar la evidencia. Aplica la escala
   completa 0–100 y justifica cada nota con un dato concreto.

3. Escribe `tools/project-metrics/judge_scores.csv` con la cabecera exacta
   `date,family,score,reason,juez`, dos filas por cada corte (una para
   `documentacion` y otra para `implementacion_real`), `juez=opencode-agent`.
   Sin comas dentro de `reason` (usa `;`).

4. Valida antes de importar:
   ```bash
   python3 .opencode/skills/juzgar-rubrica/scripts/validate_scores.py \
       tools/project-metrics/judge_scores.csv
   ```
   Debe informar `problemas=0` y exactamente dos familias por fecha.

5. Importa los veredictos:
   ```bash
   python3 judge.py --import-scores judge_scores.csv
   ```
   Comprueba que `data/maturity_final.csv` use `juez:opencode-agent` en las
   familias `documentacion` e `implementacion_real`.

No puntúes módulo a módulo: el veredicto es de nivel proyecto (`(total)`).
No hagas commit ni push en esta fase.

## Pregunta obligatoria de chats antes de la Fase 2

Al terminar la Fase 1 y **antes de ejecutar cualquier paso de la Fase 2**,
pregunta al usuario y espera su respuesta:

> ¿Ya exportaste los chats completos de TextFormatter? Si es así, indícame la
> ruta de los logs.

- No uses `~/chat.log` por defecto ni des por hecho que el chat está al día:
  necesitas que el usuario confirme e indique la ruta.
- Si responde que no los ha exportado o que faltan sesiones, detente y pide
  exportarlos/consolidarlos antes de continuar; no ejecutes la regeneración con
  un chat viejo o parcial.
- Si indica una o varias rutas:
  - Si es un único log completo y sin sesiones repetidas, úsalo tal cual como
    `PM_CHAT_LOG`.
  - Si hay varios ficheros, exports repetidos o sesiones duplicadas, **deduplica
    explícitamente** antes de continuar: ejecuta
    `python3 consolidate.py -o <log-consolidado> <exports...>` colocando primero
    las exportaciones más completas o recientes (la skill conserva la primera
    aparición de cada `info.id` y descarta las copias repetidas). Comprueba
    después que cada ID de sesión aparece una sola vez y usa
    `<log-consolidado>` como `PM_CHAT_LOG`.
  - No uses un log con sesiones duplicadas ni edites su contenido a mano. No
    leas los chats manualmente; solo pásalos por `consolidate.py` y el pipeline.
- Si el usuario no responde o solo confirma parcialmente, no avances a la
  Fase 2.

## Fase 2 — Generar todas las métricas

Antes de ejecutar el pipeline, comprueba que están disponibles y funcionan los
analizadores reales: gitleaks, semgrep, PMD con Java 21 y ESLint. Respeta
`PM_TOOLS`/`PM_*` o detecta el toolchain local (por ejemplo
`$HOME/.cache/pm-tools`). Si falta alguno, no dejes que `scan_tools.py` lo omita
en silencio: informa al usuario y pide autorización explícita para continuar con
`PM_SCAN=0` aceptando proxies.

1. Ejecuta el pipeline completo desde cero con el chat confirmado:
   ```bash
   cd tools/project-metrics
   export PM_CHAT_LOG="/ruta/proporcionada/chat.log"
   PM_SCAN=1 ./run_all.sh
   ```
   Pasos: `extract_git.py` → `extract_chat.py` → `join_commits.py` →
   `scan_tools.py` → `judge.py` → `judge.py --import-scores judge_scores.csv`
   → `maturity.py` → `render_pil.py` → `render_extra.py` →
   `render_maturity.py`.

   Si se lanza en segundo plano, espera a que termine y comprueba su código de
   salida; no asumas éxito por el mensaje `OK`.

2. Verifica la salida antes de afirmar que todo está regenerado:
   - `data/git_daily.csv` y `data/maturity_final.csv` alcanzan el último corte
     esperado.
   - `data/chat_daily.csv` cubre la actividad disponible; si el chat termina
     antes que git, repórtalo como limitación del export.
   - Los JSON de `data/tools/` de los cortes con commit contienen las claves
     reales (`gitleaks`, `semgrep`, `pmd`, `eslint`) y no quedaron fechas
     nuevas sin escanear.
   - `data/maturity_final.csv` conserva `source=juez:opencode-agent` en los
     cortes juzgados.
   - Existen las **9 PNG** de `docs/metrics/` y son posteriores al inicio:
     `panel_git`, `panel_chat`, `panel_actividad`, `modules_src_loc`,
     `modules_test_loc`, `heatmap_modulos`, `crecimiento`,
     `rubrica_familias`, `rubrica_matriz`.

3. Actualiza solo las leyendas estáticas que reproduzcan los datos nuevos:
   - En `README.md`: último corte (`YYYY-MM-DD`), número de cortes con commit
     (`git log --date=short --format=%ad | sort -u | wc -l`), días naturales
     (`wc -l tools/project-metrics/data/git_daily.csv` menos la cabecera) y la
     fecha del último corte en la leyenda de `crecimiento`.
   - En `tools/project-metrics/README.md`: si existe `judge_scores.csv`,
     actualiza la línea de resultado con el número real de cortes y el rango
     observado de `documentacion` e `implementacion_real`.

4. Resume al usuario: fecha del último corte, número de cortes/días, notas de
   la rúbrica, ruta del chat usada y su cobertura, estado de los analizadores,
   imágenes regeneradas y archivos modificados.

## Reglas

- No ejecutes la Fase 2 sin haber preguntado por los chats y recibido la ruta.
- No publiques resultados falsos: si faltan chat, analizadores o veredictos,
  dilo y pide decisión antes de continuar.
- No leas ni edites manualmente el contenido de los logs de chat; solo pásalos
  a `consolidate.py` y a los scripts del pipeline.
- No toques código fuente, Gradle ni tests; las salidas de esta skill son
  `judge_scores.csv`, los datos generados, las 9 imágenes y las leyendas de
  fecha/recuento de los READMEs.
- No hagas commit ni push sin autorización explícita del usuario.
