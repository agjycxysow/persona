/// <reference types="node" />
// Keep browser confirmations out of the web app (#18014). Locally scoped functions and callbacks are allowed.
import { readFileSync } from "node:fs";
import { relative } from "node:path";
import { fileURLToPath } from "node:url";
import ts from "typescript";
import { describe, expect, it } from "vitest";

const root = fileURLToPath(new URL(".", import.meta.url));
const globals = new Set(["window", "globalThis", "self"]);

function unwrap(expression: ts.Expression): ts.Expression {
  return ts.isParenthesizedExpression(expression) ? unwrap(expression.expression) : expression;
}

function nativeConfirms(files: string[], host?: ts.CompilerHost): string[] {
  // With the DOM library omitted, an unbound identifier is precisely the bare browser call we want to catch.
  const program = ts.createProgram(files, { noLib: true, noResolve: true, allowJs: true, jsx: ts.JsxEmit.Preserve }, host);
  const checker = program.getTypeChecker();
  const offenders: string[] = [];
  for (const file of program.getSourceFiles()) {
    function visit(node: ts.Node) {
      const name = ts.isPropertyAccessExpression(node) ? node.name.text
        : ts.isElementAccessExpression(node) && ts.isStringLiteralLike(node.argumentExpression) ? node.argumentExpression.text : undefined;
      const receiver = ts.isPropertyAccessExpression(node) || ts.isElementAccessExpression(node)
        ? unwrap(node.expression) : undefined;
      const called = ts.isCallExpression(node) ? unwrap(node.expression) : undefined;
      const member = name === "confirm" && receiver && ts.isIdentifier(receiver) && globals.has(receiver.text);
      const bare = called && ts.isIdentifier(called) && called.text === "confirm" && !checker.getSymbolAtLocation(called);
      if (member || bare) {
        const { line } = file.getLineAndCharacterOfPosition(node.getStart(file));
        offenders.push(`${relative(root, file.fileName)}:${line + 1}`);
      }
      ts.forEachChild(node, visit);
    }
    visit(file);
  }
  return offenders;
}

describe("no browser-native confirm under web/src", () => {
  it("finds no browser-native confirmation", () => {
    const files = ts.sys.readDirectory(root, [".ts", ".tsx", ".js", ".jsx", ".mjs"], ["**/*.test.*", "**/*.spec.*", "**/*.d.ts"]);
    expect(nativeConfirms(files.filter((file) => /\bconfirm\b/.test(readFileSync(file, "utf8"))))).toEqual([]);
  });

  it("finds a bare call even when another scope binds the same name", () => {
    const file = `${root}example.ts`;
    const host = ts.createCompilerHost({});
    host.getSourceFile = (name, version) => name === file ? ts.createSourceFile(name, [
      "{ const confirm = () => true; confirm(); }",
      "confirm('bare');",
      "window?.['confirm']('qualified');",
      "const show = () => `message ${confirm('interpolated')}`;",
    ].join("\n"), version) : undefined;
    expect(nativeConfirms([file], host)).toEqual(["example.ts:2", "example.ts:3", "example.ts:4"]);
  });
});
