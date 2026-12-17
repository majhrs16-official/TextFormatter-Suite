# iflow-c — compilador C11 freestanding para iFlow v3

> **Estado**: C0 cerrado (contrato). C1 cerrado: lexer, preprocesador, parser, AST tipado y análisis semántico. C2 cerrado: IR de tres direcciones y backend `.flowasm` con slices escalar, de agregados, de 64 bits, de ensamblador inline, atómicos de 1/2/4/8 bytes y soft-float binary32/binary64 verificados. C3 cerrado: `crt0`, `libiflow` bajo demanda (`mem*`/`str*`, helpers de 64 bits y soft-float, arena explícita) y superficie `stdatomic.h` con intercambio/CAS/fetch públicos. C4 cerrado: `-O1` determinista, propagación local, plegado entero, DCE, peephole, robustez y diagnósticos internos. C5 cerrado: CLI `iflow-cc`, múltiples unidades de traducción y toolchain `.flowasm` v3.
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
intercambio/CAS/fetch públicos. C4 añade la optimización local determinista y
C5 el CLI `iflow-cc` con compilación de varias unidades de traducción.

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
plegando en lowering. Los inicializadores globales de agregados se aplanan a
piezas de datos; una expresión agregada no constante, un inicializador agregado
de archivo desde una expresión o un solapamiento parcial de designadores falla
con `IFC0008`.

## C4: optimización `-O1` determinista

`-O0` es la identidad. `-O1` ejecuta un punto fijo acotado sobre el IR de tres
direcciones con propagación local de constantes y copias, plegado de operadores
enteros, peepholes de identidad, eliminación de código muerto puro y poda de
ramas y bloques inalcanzables. Los locales escalares cuya dirección no escapa
se reenvían dentro del bloque y sus almacenes muertos se eliminan; un local
cuyo puntero se pasa, se guarda o se usa en aritmética de punteros se trata
como escapado.

La optimización es conservadora por contrato:

- las cargas y almacenes `volatile`, el ensamblador inline y todas las
  operaciones atómicas se conservan y mantienen su orden;
- la aritmética y las comparaciones flotantes no se pliegan, preservando
  IEEE-754, `NaN`, infinitos y cero con signo;
- la división y el resto enteros con divisor cero o desconocido no se pliegan
  ni se eliminan, preservando el trap `DIVIDE_BY_ZERO`;
- el plegado reproduce el ancho y el signo del IR (incluidos `_Bool`, las
  conversiones estrechas y los enteros de 64 bits) sin explotar *undefined
  behavior*;
- dos ejecuciones producen el mismo `.flowasm`, `optimizeModule` no muta la
  entrada y aplicarlo de nuevo es idempotente.

La API pública expone `optimizeModule(module, 'O0' | 'O1')`; `emitModule` acepta
además `optimization` para aplicar el mismo pase antes del lowering final.
`test/optimizer/run.js` cubre plegado, propagación, DCE, peepholes, poda de
ramas, bucles y `switch` reales, volatile, atómicos, asm, soft-float,
determinismo, idempotencia y no mutación.

## C5: CLI `iflow-cc`

`src/cli.ts` implementa el contrato C0 con código de salida `0` para éxito, `1`
para error de compilación o E/S y `2` para uso incorrecto. Acepta `-o`, `-I`,
`-D`, `-U`, `-O0`, `-O1`, `--version` y `--help`, en forma separada o adjunta
para las opciones con argumento. Sin `-o`, escribe el `.flowasm` en stdout;
`-o -` hace lo mismo de forma explícita. `-D`/`-U` se aplican en orden de línea
de comandos y `-` lee una unidad desde stdin.

Cada archivo se preprocesa, parsea, analiza y baja como una unidad de
traducción separada. Después se fusionan los módulos IR: los símbolos internos
(`static` de archivo y nombres ocultos de cadenas, literales y `static` de
bloque) se renombran por unidad, y una definición externa duplicada falla con
`IFC0008`. El resultado es un único `.flowasm` v3 que el assembler v3 sigue
siendo el único en codificar y convertir en ROM.

`src/compile.ts` publica `compileSources`/`compileFiles` con las mismas
opciones. Los errores inesperados del pipeline se convierten en un diagnóstico
`IFC0009` localizado en lugar de terminar el proceso. `test/cli/run.js` ejecuta
el CLI real y comprueba versión, ayuda, códigos de salida, diagnósticos,
`-I`/`-D`/`-U`, `-O0`/`-O1`, stdout, `-o`, errores de sintaxis y la fusión de
varias unidades con símbolos internos homónimos.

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

# Compila una o varias unidades a un único .flowasm v3.
node dist/cli.js -O1 -I include -D FEATURE=1 -o program.flowasm \
  src/main.c src/helpers.c
```

`npm test` ejecuta los tests de contrato, lexer, preprocesador, parser,
semántico, backend, optimizador y CLI sobre `dist/`. El runner de backend
necesita el assembler v3 compilado en `tools/iflow-compiler/dist/v3`; si falta,
falla explícitamente. El runner de contrato verifica tamaños, alineación,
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
y los diagnósticos con fase y ubicación. Los runners de backend cubren el IR,
las exclusiones explícitas, el frame, el ABI de llamadas, los enteros de 64 bits,
datos/`.bss`, cadenas, inicialización y copia de agregados, ensamblador inline
con ejecución real, atómicos de 1, 2, 4 y 8 bytes en IR y ejecución (incluida
la extensión `.D` del ensamblador y del intérprete ISA), la ejecución de los
helpers de 64 bits contra aritmética `BigInt`, la aritmética y conversiones
soft-float ejecutadas con el intérprete ISA, la arena explícita, el enlace
selectivo de `libiflow`, determinismo y la aceptación real del `.flowasm` por el
assembler v3. El runner del optimizador compara `-O0`/`-O1`, ejecuta los
programas en el intérprete y verifica los límites de volatile, atómicos,
soft-float, división y determinismo. El runner del CLI comprueba códigos de
salida, diagnósticos, opciones, stdout, `-o` y la fusión de varias unidades.

## Fases

| Fase | Alcance | Estado |
|---|---|---|
| C0 | Contrato, subconjunto y ABI | Cerrado |
| C1 | Preprocesador, lexer, parser, AST tipado y semántico | Cerrado |
| C2 | IR de tres direcciones y backend `.flowasm` | Cerrado: slices escalar, de agregados, de 64 bits, de asm inline, atómicos de 1/2/4/8 bytes y soft-float |
| C3 | ABI, `libiflow`, `crt0`, `stdatomic.h` y consolidación de helpers | Cerrado: `crt0`, `libiflow` bajo demanda (mem/str, helpers de 64 bits y soft-float, arena explícita) y `stdatomic.h` |
| C4 | `-O1`, robustez y diagnósticos | Cerrado: plegado entero, propagación local, DCE, peephole, poda de control de flujo, `IFC0009` interno y tests de regresión |
| C5 | CLI `iflow-cc` y toolchain | Cerrado: `-o`, `-I`, `-D`, `-U`, `-O0`, `-O1`, `--version`, `--help`, códigos de salida, stdout y fusión de unidades |

## Referencias

- `docs/workdir/ADR.md` — ADR-023.
- `docs/prompts/diseno/iflow-32-contract.md` — ISA/ABI v3.
- `tools/iflow-compiler/README.md` — sintaxis `.flowasm` v3 y contenedor ROM.
