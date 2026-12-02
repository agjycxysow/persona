import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import test from "node:test";

function stylesheet(html) {
  const styles = [...html.matchAll(/<style\b[^>]*>([\s\S]*?)<\/style>/g)].map((match) => match[1]).join("\n");
  return styles.replace(/\/\*[\s\S]*?\*\//g, "");
}

function selectors(html) {
  return [...stylesheet(html).matchAll(/([^{}]+)\{/g)].flatMap((match) => match[1].split(",").map((selector) => selector.trim()));
}

function atRule(css, prelude) {
  const start = css.indexOf(prelude);
  let depth = 0;
  for (let i = start < 0 ? -1 : css.indexOf("{", start); i >= 0 && i < css.length; i++) {
    if (css[i] === "{") depth++;
    else if (css[i] === "}" && --depth === 0) return css.slice(start, i + 1);
  }
  return "";
}

function declarations(css, selector) {
  return css.split("}").map((rule) => rule.split("{")).filter((parts) => parts.length > 1 && parts.at(-2).trim() === selector)
    .map((parts) => parts.at(-1)).join(";");
}

for (const page of ["index.html", "en/index.html"]) {
  test(`${page}: demo message styles cannot match a platform download tile`, async () => {
    const html = await readFile(new URL(`./public/${page}`, import.meta.url), "utf8");
    assert.ok(html.includes('add(TASK, \'mine\')'), "the demo still uses the shared class name checked here");
    assert.ok(html.includes('tile.classList.add("mine")'), "the detected platform tile still uses the shared class name checked here");
    assert.ok(!selectors(html).includes(".mine"),
      "a bare .mine rule meant for the demo bubble also applies max-width and align-self to .dl-tile.mine");
  });

  test(`${page}: two buttons at the end of a getting-started card do not touch`, async () => {
    const html = await readFile(new URL(`./public/${page}`, import.meta.url), "utf8");
    const start = html.match(/<section\b[^>]*\bid="start"[\s\S]*?<\/section>/)?.[0] ?? "";
    assert.ok((start.match(/<a class="btn\b/g) ?? []).length >= 2, "the getting-started cards still end in the .btn links checked here");
    const outsideRows = start.replace(/<div class="path-actions">[\s\S]*?<\/div>/g, "");
    assert.doesNotMatch(outsideRows, /<\/a>\s*<a class="btn\b/,
      ".path is a column without a gap, so two buttons placed straight under it touch; put them in a .path-actions row");
    const row = stylesheet(html).match(/\.path-actions\{([^}]*)\}/)?.[1] ?? "";
    assert.match(row, /(?:^|;)gap:[1-9]/, "the .path-actions row keeps its buttons apart");
  });

  test(`${page}: the FAQ heading follows its list only while they sit side by side`, async () => {
    const html = await readFile(new URL(`./public/${page}`, import.meta.url), "utf8");
    const faq = html.match(/<section\b[^>]*\bid="faq"[\s\S]*?<\/section>/)?.[0] ?? "";
    assert.match(faq, /<div class="faq-head">\s*<h2\b/, "the FAQ's heading column still has the class checked here");
    const css = stylesheet(html);
    const oneColumn = atRule(css, "@media (max-width:860px)");
    assert.match(declarations(oneColumn, ".two"), /grid-template-columns:minmax\(0,1fr\)/, "860px is still where .two becomes one column");
    assert.match(declarations(css.replace(oneColumn, ""), ".faq-head"), /(?:^|;)position:sticky(?:;|$)/,
      "beside a list that grows as answers open, the heading stays in view");
    assert.match(declarations(oneColumn, ".faq-head"), /(?:^|;)position:static(?:;|$)/,
      "in one column a sticky heading sits on top of the questions scrolling under it");
  });

  test(`${page}: an FAQ answer slides open, and snaps for readers who asked for less motion`, async () => {
    const html = await readFile(new URL(`./public/${page}`, import.meta.url), "utf8");
    const css = stylesheet(html);
    const lessMotion = atRule(css, "@media (prefers-reduced-motion:reduce)");
    assert.match(declarations(lessMotion, "*,*::before,*::after"), /transition:none/, "the reduced-motion rule is still the universal one checked here");
    const always = css.replace(lessMotion, "");
    assert.match(declarations(always, ".faq details::details-content"), /(?:^|;)transition:[^;]*\bblock-size\b/,
      "an answer's height is animated, so the cards under it slide instead of jumping its whole height in one frame");
    assert.match(declarations(always, ".faq details"), /(?:^|;)interpolate-size:allow-keywords(?:;|$)/,
      "a height can only be animated to auto with interpolate-size");
    assert.match(declarations(lessMotion, ".faq details::details-content"), /(?:^|;)transition:none(?:;|$)/,
      "* does not match ::details-content, so the answers keep sliding under reduced motion without a rule of their own");
  });
}
