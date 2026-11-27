/**
 * C11 abstract syntax tree.
 *
 * The parser produces this tree without resolving typedefs, tags, layouts or
 * expression types. `TypeNode` is the syntactic type; semantic analysis turns
 * it into the canonical `CType` and marks every expression. Keeping both stages
 * separate lets the parser accept incomplete declarations and lets semantic
 * analysis reject unsupported constructs with a precise location.
 */

import type { LiteralEncoding } from './token';
import type { SourceLocation } from '../contract';

/** Common shape of every AST node. */
export interface AstNode {
  readonly location: SourceLocation;
}

export type StorageClass = 'typedef' | 'extern' | 'static' | 'auto' | 'register';

export type TypeQualifier = 'const' | 'volatile' | 'restrict' | '_Atomic';

export type PrimitiveTypeName =
  | 'void'
  | '_Bool'
  | 'char'
  | 'signed char'
  | 'unsigned char'
  | 'short'
  | 'unsigned short'
  | 'int'
  | 'unsigned int'
  | 'long'
  | 'unsigned long'
  | 'long long'
  | 'unsigned long long'
  | 'float'
  | 'double'
  | 'long double';

export interface PrimitiveTypeNode extends AstNode {
  readonly kind: 'primitive';
  readonly name: PrimitiveTypeName;
  readonly qualifiers: readonly TypeQualifier[];
}

/** A typedef name. Semantic analysis resolves it in the ordinary namespace. */
export interface NamedTypeNode extends AstNode {
  readonly kind: 'named';
  readonly name: string;
  readonly qualifiers: readonly TypeQualifier[];
}

export interface PointerTypeNode extends AstNode {
  readonly kind: 'pointer';
  readonly target: TypeNode;
  readonly qualifiers: readonly TypeQualifier[];
}

export interface ArrayTypeNode extends AstNode {
  readonly kind: 'array';
  readonly element: TypeNode;
  readonly length: Expression | null;
  readonly qualifiers: readonly TypeQualifier[];
  /** C11 parameter-array `static` marker. */
  readonly parameterStatic: boolean;
}

export interface FunctionTypeNode extends AstNode {
  readonly kind: 'function';
  readonly result: TypeNode;
  readonly parameters: readonly ParameterDeclaration[];
  readonly variadic: boolean;
  readonly qualifiers: readonly TypeQualifier[];
}

export interface StructTypeNode extends AstNode {
  readonly kind: 'struct';
  readonly tag: string | null;
  readonly isUnion: boolean;
  readonly members: readonly StructMember[] | null;
  readonly qualifiers: readonly TypeQualifier[];
}

export interface EnumTypeNode extends AstNode {
  readonly kind: 'enum';
  readonly tag: string | null;
  readonly enumerators: readonly Enumerator[] | null;
  readonly qualifiers: readonly TypeQualifier[];
}

export interface AtomicTypeNode extends AstNode {
  readonly kind: 'atomic';
  readonly target: TypeNode;
  readonly qualifiers: readonly TypeQualifier[];
}

/** Recovery node used after an explicit diagnostic. */
export interface InvalidTypeNode extends AstNode {
  readonly kind: 'invalid';
  readonly qualifiers: readonly TypeQualifier[];
}

export type TypeNode =
  | PrimitiveTypeNode
  | NamedTypeNode
  | PointerTypeNode
  | ArrayTypeNode
  | FunctionTypeNode
  | StructTypeNode
  | EnumTypeNode
  | AtomicTypeNode
  | InvalidTypeNode;

export interface Enumerator extends AstNode {
  readonly kind: 'enumerator';
  readonly name: string;
  readonly value: Expression | null;
}

export interface FieldDeclaration extends AstNode {
  readonly kind: 'field-declaration';
  readonly specifiers: DeclarationSpecifiers;
  readonly declarators: readonly Declarator[];
}

export interface ParameterDeclaration extends AstNode {
  readonly kind: 'parameter';
  readonly specifiers: DeclarationSpecifiers;
  readonly declarator: Declarator | null;
}

export type StructMember = FieldDeclaration | StaticAssertDeclaration;

export interface DeclarationSpecifiers extends AstNode {
  readonly kind: 'declaration-specifiers';
  readonly storage: readonly StorageClass[];
  readonly qualifiers: readonly TypeQualifier[];
  readonly inline: boolean;
  readonly noreturn: boolean;
  readonly type: TypeNode;
}

export interface Declarator extends AstNode {
  readonly kind: 'declarator';
  readonly name: string | null;
  readonly type: TypeNode;
}

export interface InitDeclarator extends AstNode {
  readonly kind: 'init-declarator';
  readonly declarator: Declarator;
  readonly initializer: Initializer | null;
}

export type Designator =
  | { readonly kind: 'field-designator'; readonly name: string; readonly location: SourceLocation }
  | { readonly kind: 'array-designator'; readonly index: Expression; readonly location: SourceLocation };

export interface ExpressionInitializer extends AstNode {
  readonly kind: 'expression-initializer';
  readonly designators: readonly Designator[];
  readonly expression: Expression;
}

export interface ListInitializer extends AstNode {
  readonly kind: 'list-initializer';
  readonly designators: readonly Designator[];
  readonly items: readonly Initializer[];
}

export type Initializer = ExpressionInitializer | ListInitializer;

export interface Declaration extends AstNode {
  readonly kind: 'declaration';
  readonly specifiers: DeclarationSpecifiers;
  readonly declarators: readonly InitDeclarator[];
}

export interface StaticAssertDeclaration extends AstNode {
  readonly kind: 'static-assert';
  readonly expression: Expression;
  readonly message: string;
}

export interface FunctionDefinition extends AstNode {
  readonly kind: 'function-definition';
  readonly specifiers: DeclarationSpecifiers;
  readonly declarator: Declarator;
  readonly body: CompoundStatement;
}

export type ExternalDeclaration =
  | Declaration
  | FunctionDefinition
  | StaticAssertDeclaration
  | AsmStatement;

export interface TranslationUnit extends AstNode {
  readonly kind: 'translation-unit';
  readonly declarations: readonly ExternalDeclaration[];
}

export interface CompoundStatement extends AstNode {
  readonly kind: 'compound-statement';
  readonly items: readonly Statement[];
}

export interface ExpressionStatement extends AstNode {
  readonly kind: 'expression-statement';
  readonly expression: Expression;
}

export interface EmptyStatement extends AstNode {
  readonly kind: 'empty-statement';
}

export interface IfStatement extends AstNode {
  readonly kind: 'if-statement';
  readonly condition: Expression;
  readonly thenBranch: Statement;
  readonly elseBranch: Statement | null;
}

export interface SwitchStatement extends AstNode {
  readonly kind: 'switch-statement';
  readonly expression: Expression;
  readonly body: Statement;
}

export interface WhileStatement extends AstNode {
  readonly kind: 'while-statement';
  readonly condition: Expression;
  readonly body: Statement;
}

export interface DoWhileStatement extends AstNode {
  readonly kind: 'do-while-statement';
  readonly body: Statement;
  readonly condition: Expression;
}

export interface ForStatement extends AstNode {
  readonly kind: 'for-statement';
  readonly init: Declaration | Expression | null;
  readonly condition: Expression | null;
  readonly post: Expression | null;
  readonly body: Statement;
}

export interface GotoStatement extends AstNode {
  readonly kind: 'goto-statement';
  readonly label: string;
}

export interface ContinueStatement extends AstNode {
  readonly kind: 'continue-statement';
}

export interface BreakStatement extends AstNode {
  readonly kind: 'break-statement';
}

export interface ReturnStatement extends AstNode {
  readonly kind: 'return-statement';
  readonly expression: Expression | null;
}

export interface LabeledStatement extends AstNode {
  readonly kind: 'labeled-statement';
  readonly label: string;
  readonly statement: Statement;
}

export interface CaseStatement extends AstNode {
  readonly kind: 'case-statement';
  readonly expression: Expression;
  readonly statement: Statement;
}

export interface DefaultStatement extends AstNode {
  readonly kind: 'default-statement';
  readonly statement: Statement;
}

export interface AsmOperand extends AstNode {
  readonly kind: 'asm-operand';
  readonly name: string | null;
  /** Raw constraint text, including quotes. Semantic analysis validates r/m/i. */
  readonly constraint: string;
  readonly expression: Expression | null;
}

export interface AsmStatement extends AstNode {
  readonly kind: 'asm-statement';
  readonly volatile: boolean;
  readonly inline: boolean;
  readonly template: string;
  readonly outputs: readonly AsmOperand[];
  readonly inputs: readonly AsmOperand[];
  readonly clobbers: readonly string[];
  readonly gotoLabels: readonly string[];
}

export type Statement =
  | CompoundStatement
  | ExpressionStatement
  | EmptyStatement
  | IfStatement
  | SwitchStatement
  | WhileStatement
  | DoWhileStatement
  | ForStatement
  | GotoStatement
  | ContinueStatement
  | BreakStatement
  | ReturnStatement
  | LabeledStatement
  | CaseStatement
  | DefaultStatement
  | AsmStatement
  | StaticAssertDeclaration
  | Declaration;

export interface IdentifierExpression extends AstNode {
  readonly kind: 'identifier';
  readonly name: string;
}

/** Raw preprocessing number. Semantic analysis classifies integer or float. */
export interface NumberLiteralExpression extends AstNode {
  readonly kind: 'number-literal';
  readonly text: string;
}

export interface StringLiteralPart {
  readonly text: string;
  readonly encoding: LiteralEncoding;
}

export interface StringLiteralExpression extends AstNode {
  readonly kind: 'string-literal';
  readonly parts: readonly StringLiteralPart[];
}

export interface CharacterLiteralExpression extends AstNode {
  readonly kind: 'character-literal';
  readonly text: string;
  readonly encoding: LiteralEncoding;
}

export type UnaryOperator =
  | '&'
  | '*'
  | '+'
  | '-'
  | '~'
  | '!'
  | '++'
  | '--';

export interface UnaryExpression extends AstNode {
  readonly kind: 'unary';
  readonly operator: UnaryOperator;
  readonly operand: Expression;
}

export type PostfixOperator = '++' | '--';

export interface PostfixExpression extends AstNode {
  readonly kind: 'postfix';
  readonly operator: PostfixOperator;
  readonly operand: Expression;
}

export type BinaryOperator =
  | '+'
  | '-'
  | '*'
  | '/'
  | '%'
  | '<<'
  | '>>'
  | '<'
  | '>'
  | '<='
  | '>='
  | '=='
  | '!='
  | '&'
  | '^'
  | '|'
  | '&&'
  | '||';

export interface BinaryExpression extends AstNode {
  readonly kind: 'binary';
  readonly operator: BinaryOperator;
  readonly left: Expression;
  readonly right: Expression;
}

export type AssignmentOperator =
  | '='
  | '*='
  | '/='
  | '%='
  | '+='
  | '-='
  | '<<='
  | '>>='
  | '&='
  | '^='
  | '|=';

export interface AssignmentExpression extends AstNode {
  readonly kind: 'assignment';
  readonly operator: AssignmentOperator;
  readonly left: Expression;
  readonly right: Expression;
}

export interface ConditionalExpression extends AstNode {
  readonly kind: 'conditional';
  readonly condition: Expression;
  readonly whenTrue: Expression;
  readonly whenFalse: Expression;
}

export interface CallExpression extends AstNode {
  readonly kind: 'call';
  readonly callee: Expression;
  readonly arguments: readonly Expression[];
}

export interface MemberExpression extends AstNode {
  readonly kind: 'member';
  readonly object: Expression;
  readonly name: string;
  readonly arrow: boolean;
}

export interface SubscriptExpression extends AstNode {
  readonly kind: 'subscript';
  readonly object: Expression;
  readonly index: Expression;
}

export interface CastExpression extends AstNode {
  readonly kind: 'cast';
  readonly type: TypeNode;
  readonly expression: Expression;
}

export interface SizeofExpression extends AstNode {
  readonly kind: 'sizeof';
  readonly operandType: TypeNode | null;
  readonly expression: Expression | null;
}

export interface AlignofExpression extends AstNode {
  readonly kind: 'alignof';
  readonly type: TypeNode;
}

export interface CompoundLiteralExpression extends AstNode {
  readonly kind: 'compound-literal';
  readonly type: TypeNode;
  readonly initializer: Initializer;
}

export interface CommaExpression extends AstNode {
  readonly kind: 'comma';
  readonly left: Expression;
  readonly right: Expression;
}

/** Recovery node for an excluded construct that already produced a diagnostic. */
export interface InvalidExpression extends AstNode {
  readonly kind: 'invalid';
}

export type Expression =
  | IdentifierExpression
  | NumberLiteralExpression
  | StringLiteralExpression
  | CharacterLiteralExpression
  | UnaryExpression
  | PostfixExpression
  | BinaryExpression
  | AssignmentExpression
  | ConditionalExpression
  | CallExpression
  | MemberExpression
  | SubscriptExpression
  | CastExpression
  | SizeofExpression
  | AlignofExpression
  | CompoundLiteralExpression
  | CommaExpression
  | InvalidExpression;
