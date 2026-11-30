# iflow-c — compilador C11 freestanding para iFlow v3

> **Estado**: C0 cerrado (contrato). C1 cerrado: lexer, preprocesador, parser, AST tipado y análisis semántico.
> **Ubicación**: `tools/iflow-c/`
> **Lenguaje**: TypeScript (Node.js 18+)
> **Autoridad**: ADR-023 y `docs/prompts/diseno/iflow-32-contract.md`

---

## Qué es

Herramienta offline/CI que compilará un programa C11 freestanding a un único
`.flowasm` v3. El assembler v3 (`tools/iflow-compiler/`, `iflow-as -f iflow-32`)
sigue siendo el único codificador de instrucciones y el único productor de ROM.
El host nunca compila C.

C0 no compila todavía: congela el contrato que C1–C5 deben obedecer. El contrato
vive en `src/contract.ts` como datos inmutables y se verifica con tests. C1
entrega el frontend completo hasta el AST tipado; todavía no emite `.flowasm`.

## Contrato C0

- **Target**: `iflow-32`, ISA v3, little-endian, punteros de 32 bits, salida
  `.flowasm`.
- **Pipeline**: preprocesador, lexer, parser, semántico, AST tipado, IR de tres
  direcciones, optimización local, lowering, asignación de registros y emisión.
- **Tipos**: `void`, `_Bool`, `char` sin signo, `signed char`, `short`,
  `unsigned short`, `int`/`long` de 32 bits, `long long` de 64 bits y sus
  variantes sin signo, `float` binary32, `double`/`long double` binary64,
  punteros de 32 bits, arrays, `struct`, `union`, `enum`, `typedef`, `const`,
  `volatile` y `_Atomic` escalar/puntero.
- **ABI C v3**: pila full-descending de slots de 4 bytes (8 para 64 bits),
  argumentos en pila de derecha a izquierda, limpieza del llamador, retorno en
  `R0`/`R1:R0`, `R13`/`R14` preservados, `R15` caller-saved, agregados por valor
  con puntero oculto y soft-float.
- **Runtime**: `crt0`, `mem*`, `str*`, rutinas de 64 bits, helpers soft-float,
  helpers atómicos y arena explícita. Sin `stdio`, `printf`, `malloc` ni `free`.
- **Modelo**: una o varias unidades `.c` en la misma invocación producen un solo
  `.flowasm`; no hay formato de objeto ni linker separado; `crt0` llama a
  `main`; el loader inicializa `.data` y zeroa `.bss`.
- **Optimización**: `-O0` por defecto, `-O1` con plegado, propagación local,
  código muerto y peephole; determinista, sin `-ffast-math`, sin reordenar
  `volatile` ni atómicas.
- **Diagnóstico**: todo lo no soportado falla con código estable, fase y
  ubicación `archivo:línea:columna`; nunca se acepta en silencio.

Las exclusiones explícitas están en `EXCLUDED_FEATURES`: `_Complex`, hilos,
`setjmp`/`longjmp`, VLA, bitfields, caracteres anchos, `_Generic`, `typeof`,
`asm goto`, variádicas, `_Atomic` agregado, `stdio`/`printf`, `malloc`/`free`,
objeto/linker separados, constructores globales y `-ffast-math`.

## Uso

```bash
cd tools/iflow-c
npm install
npm run build
npm test
```

`npm test` ejecuta los tests de contrato, lexer, preprocesador, parser y
semántico sobre `dist/`. El runner de contrato verifica tamaños, alineación,
registros, pila, retornos, features, exclusiones, diagnósticos, CLI y
determinismo. El runner del lexer cubre tokens, ubicaciones, comentarios,
empalmes de línea, trígrafos, dígrafos, prefijos de literal, nombres universales
y errores explícitos. El runner del preprocesador cubre macros de objeto/función,
`#`/`##`, includes, `#pragma once`, guardas, condicionales, expresiones y errores
explícitos. El runner del parser cubre declaradores, typedefs y su sombreado,
agregados, inicializadores, expresiones, control de flujo, `_Static_assert`, asm
inline y los diagnósticos de exclusión y sintaxis. El runner semántico cubre
tipos, layouts, ámbitos, linkage, expresiones, conversiones, inicializadores,
elisión de llaves, designadores, control de flujo, asm inline, `_Static_assert`
y los diagnósticos con fase y ubicación.

## Fases

| Fase | Alcance | Estado |
|---|---|---|
| C0 | Contrato, subconjunto y ABI | Cerrado |
| C1 | Preprocesador, lexer, parser, AST tipado y semántico | Cerrado |
| C2 | IR de tres direcciones y backend `.flowasm` | Pendiente |
| C3 | ABI, `libiflow`, `crt0` y soft-float | Pendiente |
| C4 | `-O1`, robustez y diagnósticos | Pendiente |
| C5 | CLI `iflow-cc` y toolchain | Pendiente |

## Referencias

- `docs/workdir/ADR.md` — ADR-023.
- `docs/prompts/diseno/iflow-32-contract.md` — ISA/ABI v3.
- `tools/iflow-compiler/README.md` — sintaxis `.flowasm` v3 y contenedor ROM.
