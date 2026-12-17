/**
 * Typed C11 AST.
 *
 * Semantic analysis resolves every syntactic type and expression into this
 * tree. Backends consume this representation; they never re-resolve typedefs,
 * tags, array bounds or expression types.
 */

import type { SourceLocation } from '../contract';
import type { AstNode, StorageClass, TypeQualifier } from './ast';
import type {
  CField,
  CFunctionType,
  CStructType,
  CType,
} from './ctype';

export type SymbolKind =
  | 'variable'
  | 'parameter'
  | 'function'
  | 'typedef'
  | 'enum-constant';

export type Linkage = 'external' | 'internal' | 'none';
export type StorageDuration = 'static' | 'automatic' | 'none';

export interface Symbol {
  readonly name: string;
  readonly kind: SymbolKind;
  type: CType;
  readonly location: SourceLocation;
  readonly scopeDepth: number;
  storage: StorageClass | null;
  linkage: Linkage;
  storageDuration: StorageDuration;
  defined: boolean;
  /** Value of an enum constant. */
  value?: bigint;
}

export type ConstantValue =
  | { readonly kind: 'integer'; readonly value: bigint; readonly type: CType }
  | { readonly kind: 'floating'; readonly value: number; readonly type: CType };

export interface TypedExpressionBase extends AstNode {
  readonly type: CType;
  readonly lvalue: boolean;
  readonly constant: ConstantValue | null;
}

export interface TypedIdentifierExpression extends TypedExpressionBase {
  readonly kind: 'identifier';
  readonly symbol: Symbol;
}

export interface TypedNumberLiteralExpression extends TypedExpressionBase {
  readonly kind: 'number-literal';
  readonly text: string;
  readonly value: bigint | number;
}

export interface TypedStringLiteralExpression extends TypedExpressionBase {
  readonly kind: 'string-literal';
  readonly value: string;
  readonly bytes: readonly number[];
}

export interface TypedCharacterLiteralExpression extends TypedExpressionBase {
  readonly kind: 'character-literal';
  readonly value: number;
}

export interface TypedUnaryExpression extends TypedExpressionBase {
  readonly kind: 'unary';
  readonly operator: string;
  readonly operand: TypedExpression;
}

export interface TypedPostfixExpression extends TypedExpressionBase {
  readonly kind: 'postfix';
  readonly operator: '++' | '--';
  readonly operand: TypedExpression;
}

export interface TypedBinaryExpression extends TypedExpressionBase {
  readonly kind: 'binary';
  readonly operator: string;
  readonly left: TypedExpression;
  readonly right: TypedExpression;
}

export interface TypedAssignmentExpression extends TypedExpressionBase {
  readonly kind: 'assignment';
  readonly operator: string;
  readonly left: TypedExpression;
  readonly right: TypedExpression;
}

export interface TypedConditionalExpression extends TypedExpressionBase {
  readonly kind: 'conditional';
  readonly condition: TypedExpression;
  readonly whenTrue: TypedExpression;
  readonly whenFalse: TypedExpression;
}

export interface TypedCallExpression extends TypedExpressionBase {
  readonly kind: 'call';
  readonly callee: TypedExpression;
  readonly arguments: readonly TypedExpression[];
  readonly functionType: CFunctionType;
}

/** Call to a private compiler builtin, resolved before ordinary lookup. */
export interface TypedBuiltinCallExpression extends TypedExpressionBase {
  readonly kind: 'builtin-call';
  readonly builtin: string;
  readonly arguments: readonly TypedExpression[];
}

export interface TypedMemberExpression extends TypedExpressionBase {
  readonly kind: 'member';
  readonly object: TypedExpression;
  readonly field: CField;
  readonly arrow: boolean;
}

export interface TypedSubscriptExpression extends TypedExpressionBase {
  readonly kind: 'subscript';
  readonly object: TypedExpression;
  readonly index: TypedExpression;
}

export interface TypedCastExpression extends TypedExpressionBase {
  readonly kind: 'cast';
  readonly targetType: CType;
  readonly expression: TypedExpression;
}

export interface TypedSizeofExpression extends TypedExpressionBase {
  readonly kind: 'sizeof';
  readonly value: number;
  readonly operandType: CType | null;
  readonly expression: TypedExpression | null;
}

export interface TypedAlignofExpression extends TypedExpressionBase {
  readonly kind: 'alignof';
  readonly value: number;
  readonly operandType: CType;
}

export interface TypedCompoundLiteralExpression extends TypedExpressionBase {
  readonly kind: 'compound-literal';
  readonly literalType: CType;
  readonly initializer: TypedInitializer;
}

export interface TypedCommaExpression extends TypedExpressionBase {
  readonly kind: 'comma';
  readonly left: TypedExpression;
  readonly right: TypedExpression;
}

export interface TypedInvalidExpression extends TypedExpressionBase {
  readonly kind: 'invalid';
}

export type TypedExpression =
  | TypedIdentifierExpression
  | TypedNumberLiteralExpression
  | TypedStringLiteralExpression
  | TypedCharacterLiteralExpression
  | TypedUnaryExpression
  | TypedPostfixExpression
  | TypedBinaryExpression
  | TypedAssignmentExpression
  | TypedConditionalExpression
  | TypedCallExpression
  | TypedBuiltinCallExpression
  | TypedMemberExpression
  | TypedSubscriptExpression
  | TypedCastExpression
  | TypedSizeofExpression
  | TypedAlignofExpression
  | TypedCompoundLiteralExpression
  | TypedCommaExpression
  | TypedInvalidExpression;

export type TypedDesignator =
  | {
      readonly kind: 'field';
      readonly field: CField;
      readonly location: SourceLocation;
    }
  | {
      readonly kind: 'array';
      readonly index: bigint;
      readonly location: SourceLocation;
    };

export interface TypedInitializerBase extends AstNode {
  readonly designators: readonly TypedDesignator[];
  readonly targetType: CType;
}

export interface TypedExpressionInitializer extends TypedInitializerBase {
  readonly kind: 'expression-initializer';
  readonly expression: TypedExpression;
}

export interface TypedListInitializer extends TypedInitializerBase {
  readonly kind: 'list-initializer';
  readonly items: readonly TypedInitializer[];
}

export type TypedInitializer =
  | TypedExpressionInitializer
  | TypedListInitializer;

export interface TypedDeclarationSpecifiers {
  readonly type: CType;
  readonly storage: readonly StorageClass[];
  readonly qualifiers: readonly TypeQualifier[];
  readonly inline: boolean;
  readonly noreturn: boolean;
}

export interface TypedDeclarator {
  readonly name: string | null;
  readonly type: CType;
  readonly symbol: Symbol | null;
  readonly location: SourceLocation;
}

export interface TypedInitDeclarator extends AstNode {
  readonly declarator: TypedDeclarator;
  readonly initializer: TypedInitializer | null;
}

export interface TypedDeclaration extends AstNode {
  readonly kind: 'declaration';
  readonly specifiers: TypedDeclarationSpecifiers;
  readonly declarators: readonly TypedInitDeclarator[];
}

export interface TypedStaticAssertDeclaration extends AstNode {
  readonly kind: 'static-assert';
  readonly expression: TypedExpression;
  readonly message: string;
  readonly value: bigint;
}

export interface TypedAsmOperand extends AstNode {
  readonly kind: 'asm-operand';
  readonly name: string | null;
  readonly constraint: string;
  readonly expression: TypedExpression | null;
}

export interface TypedAsmStatement extends AstNode {
  readonly kind: 'asm-statement';
  readonly volatile: boolean;
  readonly inline: boolean;
  readonly template: string;
  readonly outputs: readonly TypedAsmOperand[];
  readonly inputs: readonly TypedAsmOperand[];
  readonly clobbers: readonly string[];
  readonly gotoLabels: readonly string[];
}

export interface TypedCompoundStatement extends AstNode {
  readonly kind: 'compound-statement';
  readonly items: readonly TypedStatement[];
}

export interface TypedExpressionStatement extends AstNode {
  readonly kind: 'expression-statement';
  readonly expression: TypedExpression;
}

export interface TypedEmptyStatement extends AstNode {
  readonly kind: 'empty-statement';
}

export interface TypedIfStatement extends AstNode {
  readonly kind: 'if-statement';
  readonly condition: TypedExpression;
  readonly thenBranch: TypedStatement;
  readonly elseBranch: TypedStatement | null;
}

export interface TypedSwitchStatement extends AstNode {
  readonly kind: 'switch-statement';
  readonly expression: TypedExpression;
  readonly body: TypedStatement;
}

export interface TypedWhileStatement extends AstNode {
  readonly kind: 'while-statement';
  readonly condition: TypedExpression;
  readonly body: TypedStatement;
}

export interface TypedDoWhileStatement extends AstNode {
  readonly kind: 'do-while-statement';
  readonly body: TypedStatement;
  readonly condition: TypedExpression;
}

export interface TypedForStatement extends AstNode {
  readonly kind: 'for-statement';
  readonly init: TypedDeclaration | TypedExpression | null;
  readonly condition: TypedExpression | null;
  readonly post: TypedExpression | null;
  readonly body: TypedStatement;
}

export interface TypedGotoStatement extends AstNode {
  readonly kind: 'goto-statement';
  readonly label: string;
}

export interface TypedContinueStatement extends AstNode {
  readonly kind: 'continue-statement';
}

export interface TypedBreakStatement extends AstNode {
  readonly kind: 'break-statement';
}

export interface TypedReturnStatement extends AstNode {
  readonly kind: 'return-statement';
  readonly expression: TypedExpression | null;
}

export interface TypedLabeledStatement extends AstNode {
  readonly kind: 'labeled-statement';
  readonly label: string;
  readonly statement: TypedStatement;
}

export interface TypedCaseStatement extends AstNode {
  readonly kind: 'case-statement';
  readonly expression: TypedExpression;
  readonly value: bigint;
  readonly statement: TypedStatement;
}

export interface TypedDefaultStatement extends AstNode {
  readonly kind: 'default-statement';
  readonly statement: TypedStatement;
}

export type TypedStatement =
  | TypedCompoundStatement
  | TypedExpressionStatement
  | TypedEmptyStatement
  | TypedIfStatement
  | TypedSwitchStatement
  | TypedWhileStatement
  | TypedDoWhileStatement
  | TypedForStatement
  | TypedGotoStatement
  | TypedContinueStatement
  | TypedBreakStatement
  | TypedReturnStatement
  | TypedLabeledStatement
  | TypedCaseStatement
  | TypedDefaultStatement
  | TypedAsmStatement
  | TypedStaticAssertDeclaration
  | TypedDeclaration;

export interface TypedFunctionDefinition extends AstNode {
  readonly kind: 'function-definition';
  readonly symbol: Symbol;
  readonly type: CFunctionType;
  readonly parameters: readonly Symbol[];
  readonly body: TypedCompoundStatement;
}

export type TypedExternalDeclaration =
  | TypedDeclaration
  | TypedFunctionDefinition
  | TypedStaticAssertDeclaration
  | TypedAsmStatement;

export interface TypedTranslationUnit extends AstNode {
  readonly kind: 'translation-unit';
  readonly declarations: readonly TypedExternalDeclaration[];
  readonly symbols: readonly Symbol[];
}

/** A resolved struct/union/enum layout kept for downstream inspection. */
export interface TypeLayout {
  readonly type: CStructType;
  readonly size: number;
  readonly alignment: number;
}
