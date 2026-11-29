import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import ts from "typescript";
import { expect, it } from "vitest";

const blockedRequests = new Set(["api", "apiGet", "apiPut", "apiPost", "apiPatch", "apiDelete", "apiBlob"]);
const isTransport = (path: string) => /(?:^|\/)lib\/api(?:\.[cm]?ts)?$/.test(path);
const bareAdmin = (value: string) => value === "/admin" || value.startsWith("/admin/");

function violations(path: string, source: string) {
  const file = ts.createSourceFile(path, source, ts.ScriptTarget.Latest, true);
  const findings: string[] = [];
  function report(node: ts.Node, reason: string) {
    findings.push(`${path}:${file.getLineAndCharacterOfPosition(node.getStart(file)).line + 1} ${reason}`);
  }
  function visit(node: ts.Node) {
    if (ts.isImportDeclaration(node) && ts.isStringLiteral(node.moduleSpecifier) && isTransport(node.moduleSpecifier.text)) {
      const clause = node.importClause;
      const bindings = clause?.namedBindings;
      if (clause && !clause.isTypeOnly && (clause.name || (bindings && (ts.isNamespaceImport(bindings) ||
        bindings.elements.some((element) => !element.isTypeOnly && blockedRequests.has((element.propertyName ?? element.name).text)))))) {
        report(node, "use an assistant-bound client for requests");
      }
    }
    if (ts.isCallExpression(node) && node.expression.kind === ts.SyntaxKind.ImportKeyword) {
      const specifier = node.arguments[0];
      if (specifier && ts.isStringLiteral(specifier) && isTransport(specifier.text)) report(node, "use an assistant-bound client for requests");
    }
    if ((ts.isStringLiteralLike(node) || ts.isTemplateHead(node)) && bareAdmin(node.text)) {
      report(node, "build admin links through the owning assistant");
    }
    ts.forEachChild(node, visit);
  }
  visit(file);
  return findings;
}

it("requires scoped transport and admin navigation in integration and external source resources", () => {
  const directories = [new URL("./", import.meta.url), new URL("../../../features/external-sources/", import.meta.url)];
  const paths = directories.flatMap((dir) => readdirSync(dir, { withFileTypes: true, recursive: true })
    .filter((entry) => entry.isFile() && /(?<!\.test)\.tsx?$/.test(entry.name))
    .map((entry) => join(entry.parentPath, entry.name)));
  paths.push(...["Integrations", "IntegrationDetail", "ExtensionView"].map((name) => fileURLToPath(new URL(`../${name}.tsx`, import.meta.url))));
  expect(paths.flatMap((path) => violations(path, readFileSync(path, "utf8")))).toEqual([]);
});

it("catches aliased or indirect transport imports and admin template links", () => {
  expect(violations("example.tsx", [
    'import { apiGet as load } from "../../../lib/api";',
    'import * as transport from "../../../lib/api";',
    'const loadTransport = () => import("../../../lib/api");',
    'const link = <a href="/admin/extensions" />;',
    'const path = `/admin/${page}`;',
    'import { ApiError } from "../../../lib/api";',
    'import type { ExternalRef } from "./api";',
    'const href = client.adminUrl("extensions");',
  ].join("\n"))).toHaveLength(5);
});
