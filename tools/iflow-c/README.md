# iflow-c — compilador C11 freestanding para iFlow v3

> **Estado**: C0 cerrado (contrato). C1 cerrado: lexer, preprocesador, parser, AST tipado y análisis semántico. C2 cerrado: IR de tres direcciones y backend `.flowasm` con slices escalar, de agregados, de 64 bits, de ensamblador inline, atómicos de 1/2/4/8 bytes y soft-float binary32/binary64 verificados. C3 cerrado: `crt0`, `libiflow` bajo demanda (`mem*`/`str*`, helpers de 64 bits y soft-float, arena explícita) y superficie `stdatomic.h` con intercambio/CAS/fetch públicos.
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
entrega el frontend completo hasta el AST tipado. C2 añade el IR de tres
direcciones y un backend `.flowasm` v3 con slices escalar, de agregados, de
64 bits, de ensamblador inline, atómicos de 1, 2, 4 y 8 bytes y soft-float
binary32/binary64. C3 añade `crt0`, `libiflow` bajo demanda (`mem*`/`str*`,
helpers de 64 bits y soft-float, arena explícita) y `stdatomic.h` con
intercambio/CAS/fetch públicos.

## C2: slices escalar, de agregados, de 64 bits, asm inline, atómicos y soft-float

El slice implementado baja a IR y emite `.flowasm` v3 para:

- enteros de 32 bits con signo y sin signo, `_Bool`, `char`, `short`, `int`,
  `long`, `enum` y punteros de 32 bits;
- `long long` de 64 bits con signo y sin signo: cargas, almacenes, suma, resta,
  multiplicación, división y módulo con signo y sin signo, negación, bitwise,
  desplazamientos, comparaciones, conversiones 32↔64, constantes, parámetros y
  retorno en `R1:R0`;
- arrays, `struct` y `union` direccionables, con acceso campo a campo,
  inicialización local/global con elisión de llaves y designadores, cadenas,
  copia de agregados, valores condicionales de agregados y literales
  compuestos de bloque y de archivo;
- `struct` y `union` por valor en parámetros y retornos: cada agregado ocupa un
  slot de puntero en el ABI, el llamador copia el argumento a un temporal y el
  retorno se escribe en el puntero oculto que el llamador reserva como primer
  argumento; la copia del llamador preserva la semántica de paso por valor y
  permite modificar el parámetro dentro de la función sin tocar el original;
- `static` de bloque con nombre oculto, inicialización de carga y `.bss`
  cuando no lleva inicializador;
- declaraciones locales, parámetros, funciones, llamadas directas y por puntero;
- `if`, `while`, `do/while`, `for`, `switch` con `case`/`default`, `goto`,
  `break` y `continue`, incluidos destinos anidados en bucles o condicionales;
- globales inicializados y en `.bss`, literales de cadena y punteros a globales,
  arrays, funciones y cadenas;
- conversiones escalares, operaciones aritméticas, comparaciones, lógica de
  cortocircuito y asignaciones compuestas;
- ensamblador inline `asm`/`asm volatile` con `%N`/`%%`, constraints `r`/`m`/`i`
  y outputs `=`/`+`: los registros se asignan en `R5`–`R12`, las entradas se
  cargan antes del template y los outputs `r` se escriben de vuelta al lvalue.
  Los clobbers declarados se conservan en el IR; como todos los valores viven
  en el frame, no hace falta salvar registros. `asm goto`, `asm inline`, el asm
  de ámbito de archivo, los operandos de registro de 8 bytes y los operandos
  atómicos fallan con `IFC0008` localizado.
- objetos `_Atomic` enteros, enum y puntero de 1, 2, 4 y 8 bytes. Los de 1 y
  2 bytes ocupan un objeto de 4 bytes alineado a 4 (C11 6.2.5p27) y preservan
  sus bytes con `LR.W`/`SC.W` sobre la palabra contenedora. Los de 4 bytes usan
  accesos alineados de 32 bits. `++`/`--` y las asignaciones compuestas `+=`,
  `-=`, `*=`, `/=`, `%=`, `&=`, `|=`, `^=`, `<<=` y `>>=` usan AMO* para suma,
  resta, AND y OR, y un bucle `LR.W`/`SC.W` para XOR, multiplicación, división,
  resto y desplazamientos. Los de 8 bytes se alinean a 8 y usan la extensión
  atómica de 64 bits de ADR-037 (`LR.D`, `SC.D`, `AMOADD.D`, `AMOSWAP.D`,
  `AMOAND.D`, `AMOOR.D`), con `LR.D`/`SC.D` para el resto y los helpers de 64
  bits cuando el módulo los necesita. Los `_Atomic` flotantes y agregados fallan
  con `IFC0008`.

La cabecera `include/stdatomic.h` expone `memory_order`, alias atómicos enteros y
de puntero, `atomic_flag`, `atomic_init`, carga, almacén, intercambio,
compare-exchange fuerte/débil, `atomic_fetch_{add,sub,and,or,xor}`,
`atomic_is_lock_free`, fences, `kill_dependency` y los inicializadores
`ATOMIC_VAR_INIT`/`ATOMIC_FLAG_INIT`. Evita `_Generic` (excluido): cada macro
llama a un builtin privado `__iflow_atomic_*` que el semántico tipa con el objeto
y baja a `atomic-exchange`, `atomic-compare-exchange` o `atomic-rmw` con
`returnPrevious`. El backend emite `AMOSWAP.W`/`AMOSWAP.D` o un bucle LR/SC
estrecho para intercambio, y un bucle LR/SC con actualización de `expected` al
fallar para compare-exchange. Los órdenes explícitos se evalúan y se aceptan
sobre operaciones secuencialmente consistentes.

El ABI C v3 se aplica con argumentos de derecha a izquierda, slots de 4 bytes,
8 bytes alineados a 8 para los de 64 bits, área de argumentos múltiplo de 8,
limpieza del llamador y retorno en `R0`/`R1:R0`. Un retorno agregado añade un
puntero oculto al resultado como primer argumento; cada parámetro agregado por
valor ocupa un slot de puntero y apunta a la copia que hizo el llamador. El
baseline usa frame por función, spill de todos los registros virtuales y
`R0`–`R4` como scratch fijo, con `R3` para el bucle de copia byte a byte y
`R3`/`R4` en las secuencias de 64 bits.

La multiplicación, división y módulo de 64 bits se compilan con el mismo
pipeline desde `src/backend/integer64-source.ts` y se consolidan en `libiflow`
como helpers privados `$iflow$*` dentro del programa: multiplicación por suma y
desplazamiento, división restauradora de 64 bits y resto calculado como
`a - (a / b) * b`; el divisor cero ejecuta un `DIVU` nativo para trapar con
`DIVIDE_BY_ZERO`. La fuente evita `*`, `/` y `%` de 64 bits para no depender de
sí misma. Los helpers se emiten solo si el módulo usa el operador y siguen el
ABI C v3; el IR no cambia. La suite los ejecuta con un intérprete ISA v3 mínimo
(`test/backend/emit/interpreter.js`) y los compara con aritmética `BigInt`,
porque el assembler valida la codificación pero no el comportamiento.

El backend emite un `.program` con `.entry $iflow$crt0`; el crt0 llama a
`main`, carga `R0 = 0` y termina con `ECALL` (`USER_EXIT`). `libiflow` compila
con el mismo pipeline sus fuentes C freestanding (`libiflow-source.ts`,
`integer64-source.ts` y `softfloat-source.ts`) una vez por proceso y emite solo
las funciones requeridas por símbolos indefinidos, operadores de 64 bits o
flotantes de runtime del módulo, cerrando sobre llamadas entre rutinas. Las
rutinas `mem*`/`str*` son `memcpy`, `memmove`, `memset`, `memcmp`, `memchr`,
`strlen`, `strcmp`, `strncmp`, `strcpy`, `strncpy`, `strcat`, `strncat`,
`strchr`, `strrchr` y `strstr`; `include/string.h` declara sus prototipos con
`size_t` de 4 bytes. Una función o global definido por el usuario conserva
prioridad y no se duplica.

La arena explícita vive en `include/iflow_arena.h` y en `libiflow`. El llamador
aporta el buffer: `iflow_arena_init` fija base y capacidad,
`iflow_arena_alloc` asigna por bump pointer con alineación potencia de dos,
`iflow_arena_reset` reutiliza el buffer y `iflow_arena_used` /
`iflow_arena_remaining` informan del consumo. Tamaño cero, alineación inválida,
arena vacía o agotada devuelven `NULL`; no hay `malloc`, `free` ni heap oculto.
El assembler v3 sigue siendo el único codificador y productor de ROM.

El slice flotante cubre `float` binary32 y `double`/`long double` binary64 en
constantes, inicializadores locales y globales, carga, almacenamiento, paso y
retorno por el ABI (pila para argumentos y `R0`/`R1:R0` para retorno), negación
unaria, comparaciones `==`, `!=`, `<`, `>`, `<=`, `>=` con detección de NaN y
normalización de `-0.0`, y aritmética `+`, `-`, `*`, `/`, `++`/`--` y
asignaciones compuestas. La comparación mapea cada patrón IEEE-754 a una clave
entera ordenable y no altera los bits almacenados.

Los helpers soft-float se compilan en tiempo de compilación con el propio
pipeline de iflow-c a partir de una fuente C freestanding solo de enteros
(`src/backend/softfloat-source.ts`). La fuente no usa tipos flotantes, libc ni
los helpers de 64 bits: implementa un significando normalizado de 64 bits, el
producto de 128 bits con limbos de 16 bits, división restauradora y redondeo a
par, incluidos subnormales, infinitos y NaN. `libiflow` selecciona y emite los
helpers `$iflow$sf_*` en el mismo `.program` solo cuando el módulo usa
aritmética o conversiones flotantes de runtime.

Las conversiones de runtime cubren entero↔flotante para 32 y 64 bits con signo
y sin signo, y `float`↔`double`. Los inicializadores constantes se siguen
plegando en lowering. C3 cubre `stdatomic.h`. Los inicializadores globales de
agregados se aplanan a piezas de datos; una expresión agregada no constante, un
inicializador agregado de archivo desde una expresión o un solapamiento parcial
de designadores falla con `IFC0008`. C2 queda cerrado; el siguiente hito es C4.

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
cd tools/iflow-compiler
npm install
npm run build

cd ../iflow-c
npm install
npm run build
npm test
```

`npm test` ejecuta los tests de contrato, lexer, preprocesador, parser,
semántico y backend sobre `dist/`. El runner de backend necesita el assembler v3
compilado en `tools/iflow-compiler/dist/v3`; si falta, falla explícitamente. El
runner de contrato verifica tamaños, alineación, registros, pila, retornos,
features, exclusiones, diagnósticos, CLI y determinismo. El runner del lexer
cubre tokens, ubicaciones, comentarios, empalmes de línea, trígrafos, dígrafos,
prefijos de literal, nombres universales y errores explícitos. El runner del
preprocesador cubre macros de objeto/función, `#`/`##`, includes,
`#pragma once`, guardas, condicionales, expresiones y errores explícitos. El
runner del parser cubre declaradores, typedefs y su sombreado, agregados,
inicializadores, expresiones, control de flujo, `_Static_assert`, asm inline y
los diagnósticos de exclusión y sintaxis. El runner semántico cubre tipos,
layouts, ámbitos, linkage, expresiones, conversiones, inicializadores, elisión
de llaves, designadores, control de flujo, asm inline, `_Static_assert` y los
diagnósticos con fase y ubicación. Los runners de backend cubren el IR, las
exclusiones explícitas, el frame, el ABI de llamadas, los enteros de 64 bits,
datos/`.bss`, cadenas, inicialización y copia de agregados, ensamblador inline
con ejecución real, atómicos de 1, 2, 4 y 8 bytes en IR y ejecución (incluida
la extensión `.D` del ensamblador y del intérprete ISA), la ejecución de los
helpers de 64 bits contra aritmética `BigInt`, la aritmética y conversiones
soft-float ejecutadas con el intérprete ISA, la arena explícita, el enlace
selectivo de `libiflow`, determinismo y la aceptación real del `.flowasm` por el
assembler v3.

## Fases

| Fase | Alcance | Estado |
|---|---|---|
| C0 | Contrato, subconjunto y ABI | Cerrado |
| C1 | Preprocesador, lexer, parser, AST tipado y semántico | Cerrado |
| C2 | IR de tres direcciones y backend `.flowasm` | Cerrado: slices escalar, de agregados, de 64 bits, de asm inline, atómicos de 1/2/4/8 bytes y soft-float |
| C3 | ABI, `libiflow`, `crt0`, `stdatomic.h` y consolidación de helpers | Cerrado: `crt0`, `libiflow` bajo demanda (mem/str, helpers de 64 bits y soft-float, arena explícita) y `stdatomic.h` |
| C4 | `-O1`, robustez y diagnósticos | Pendiente |
| C5 | CLI `iflow-cc` y toolchain | Pendiente |

## Referencias

- `docs/workdir/ADR.md` — ADR-023.
- `docs/prompts/diseno/iflow-32-contract.md` — ISA/ABI v3.
- `tools/iflow-compiler/README.md` — sintaxis `.flowasm` v3 y contenedor ROM.
