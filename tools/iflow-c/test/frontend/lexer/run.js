#!/usr/bin/env node
/**
 * C11 preprocessing lexer tests.
 *
 * Scope: tokens, locations, comments, line splices, trigraphs, digraphs,
 * literal prefixes, universal character names and explicit error paths.
 */
'use strict';

const assert = require('assert');
const { lex } = require('../../../dist');

let passed = 0;
let failed = 0;

function test(name, fn) {
  try {
    fn();
    passed += 1;
    console.log(`PASS ${name}`);
  } catch (error) {
    failed += 1;
    console.error(`FAIL ${name}`);
    console.error(`  ${error.message}`);
    if (error.stack) {
      console.error(error.stack.split('\n').slice(1, 4).join('\n'));
    }
  }
}

function lexOk(source) {
  const result = lex(source, 'test.c');
  assert.deepStrictEqual(result.diagnostics, []);
  return result.tokens;
}

function significant(source) {
  return lexOk(source).filter(token => token.kind !== 'newline' && token.kind !== 'eof');
}

function texts(source) {
  return significant(source).map(token => token.text);
}

test('lexes keywords, identifiers, numbers and punctuators', () => {
  const tokens = significant('int main(void) { return 0; }');
  assert.deepStrictEqual(tokens.map(token => token.kind), [
    'identifier', 'identifier', 'punctuator', 'identifier', 'punctuator',
    'punctuator', 'identifier', 'pp-number', 'punctuator', 'punctuator',
  ]);
  assert.deepStrictEqual(tokens.map(token => token.text), [
    'int', 'main', '(', 'void', ')', '{', 'return', '0', ';', '}',
  ]);
});

test('tracks physical line and column', () => {
  const tokens = significant('int x;\n  return x;');
  assert.deepStrictEqual(
    tokens.map(token => [token.text, token.line, token.column]),
    [
      ['int', 1, 1],
      ['x', 1, 5],
      [';', 1, 6],
      ['return', 2, 3],
      ['x', 2, 10],
      [';', 2, 11],
    ],
  );
});

test('comments are whitespace and block-comment newlines are preserved', () => {
  const result = lex('a /* c\n d */ b // e\nc', 'test.c');
  assert.deepStrictEqual(result.diagnostics, []);
  const tokens = result.tokens.filter(token => token.kind !== 'eof');
  assert.deepStrictEqual(
    tokens.filter(token => token.kind === 'identifier').map(token => token.text),
    ['a', 'b', 'c'],
  );
  assert.strictEqual(tokens.filter(token => token.kind === 'newline').length, 2);
});

test('removes backslash-newline splices', () => {
  assert.deepStrictEqual(texts('in\\\nt'), ['int']);
  const tokens = significant('a\\\r\nb');
  assert.deepStrictEqual(tokens.map(token => [token.text, token.line, token.column]), [
    ['ab', 1, 1],
  ]);
});

test('replaces trigraphs before tokenization', () => {
  const tokens = significant('??=define X 1 ??< ??>');
  assert.deepStrictEqual(tokens.map(token => token.text), [
    '#', 'define', 'X', '1', '{', '}',
  ]);
  assert.strictEqual(tokens[0].normalized, undefined);
  const spliced = significant('a??/\nb');
  assert.deepStrictEqual(spliced.map(token => token.text), ['ab']);
});

test('lexes string and character literals with escapes', () => {
  const tokens = significant(String.raw`char *s = "a\"b"; char c = '\n';`);
  const string = tokens.find(token => token.kind === 'string-literal');
  const character = tokens.find(token => token.kind === 'character-constant');
  assert.strictEqual(string.text, String.raw`"a\"b"`);
  assert.strictEqual(string.encoding, 'none');
  assert.strictEqual(character.text, String.raw`'\n'`);
});

test('recognizes literal encoding prefixes', () => {
  const tokens = significant(String.raw`u8"x" L"y" u'c' U"z"`);
  assert.deepStrictEqual(
    tokens.map(token => [token.kind, token.text, token.encoding]),
    [
      ['string-literal', 'u8"x"', 'u8'],
      ['string-literal', 'L"y"', 'L'],
      ['character-constant', "u'c'", 'u'],
      ['string-literal', 'U"z"', 'U'],
    ],
  );
});

test('lexes preprocessing numbers', () => {
  assert.deepStrictEqual(texts('0x1p+3 1e-2 1..2 .5'), [
    '0x1p+3', '1e-2', '1..2', '.5',
  ]);
});

test('normalizes digraph punctuators without losing spelling', () => {
  const tokens = significant('<: :> <% %> %: %:%:');
  assert.deepStrictEqual(tokens.map(token => token.text), [
    '<:', ':>', '<%', '%>', '%:', '%:%:',
  ]);
  assert.deepStrictEqual(tokens.map(token => token.normalized), [
    '[', ']', '{', '}', '#', '##',
  ]);
});

test('decodes universal character names in identifiers', () => {
  const tokens = significant(String.raw`\u00E9`);
  assert.strictEqual(tokens[0].kind, 'identifier');
  assert.strictEqual(tokens[0].text, String.raw`\u00E9`);
  assert.strictEqual(tokens[0].normalized, 'é');
});

test('tracks directive and macro-call flags', () => {
  const tokens = lexOk('#define F(x) x\nF (1)\nF(2)');
  const by = (text, line) => tokens.find(
    token => token.text === text && token.line === line && token.kind !== 'newline',
  );
  assert.strictEqual(by('#', 1).startOfLine, true);
  assert.strictEqual(by('(', 1).spaceBefore, false);
  assert.strictEqual(by('F', 2).startOfLine, true);
  assert.strictEqual(by('F', 2).spaceBefore, true);
  assert.strictEqual(by('(', 2).spaceBefore, true);
  assert.strictEqual(by('F', 3).startOfLine, true);
  assert.strictEqual(by('(', 3).spaceBefore, false);
});

test('accepts CRLF and skips a UTF-8 BOM', () => {
  const tokens = significant('\uFEFFint x;\r\n');
  assert.deepStrictEqual(
    tokens.map(token => [token.text, token.line, token.column]),
    [['int', 1, 1], ['x', 1, 5], [';', 1, 6]],
  );
});

test('empty source produces only EOF', () => {
  const tokens = lexOk('');
  assert.strictEqual(tokens.length, 1);
  assert.strictEqual(tokens[0].kind, 'eof');
  assert.strictEqual(tokens[0].line, 1);
  assert.strictEqual(tokens[0].column, 1);
});

test('reports unterminated string literals', () => {
  const result = lex('"abc', 'test.c');
  assert.strictEqual(result.diagnostics.length, 1);
  assert.strictEqual(result.diagnostics[0].code, 'IFC0003');
  assert.strictEqual(result.diagnostics[0].message, 'unterminated string literal');
  assert.strictEqual(result.diagnostics[0].line, 1);
  assert.strictEqual(result.diagnostics[0].column, 1);
});

test('reports unterminated block comments', () => {
  const result = lex('/* abc', 'test.c');
  assert.strictEqual(result.diagnostics.length, 1);
  assert.strictEqual(result.diagnostics[0].message, 'unterminated block comment');
});

test('reports invalid characters and malformed UCNs', () => {
  const unexpected = lex('@', 'test.c');
  assert.strictEqual(unexpected.diagnostics[0].message, "unexpected character '@'");

  const incomplete = lex(String.raw`a\u00G0`, 'test.c');
  assert.ok(incomplete.diagnostics.some(
    item => item.message === 'incomplete universal character name',
  ));

  const low = lex(String.raw`\u0041`, 'test.c');
  assert.ok(low.diagnostics.some(
    item => item.message.includes('below 00A0'),
  ));

  const nonAscii = lex('é', 'test.c');
  assert.strictEqual(nonAscii.diagnostics[0].message, "unexpected character 'é'");
});

console.log(`\n${passed} passed, ${failed} failed`);
if (failed > 0) {
  process.exit(1);
}
