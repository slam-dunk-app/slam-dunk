/**
 * Writes out/tokens.canonical.json: every token, fully resolved, in canonical form.
 *
 * Each platform's tests turn their generated tokens back into this form and compare it with this
 * file, which catches a generator that converts something wrongly. See README.md, "Conformance".
 */

import { mkdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { canonicalJson, resolveTokens } from "../src/tokens/dtcg.ts";

const root = new URL("..", import.meta.url).pathname;
const tokens = resolveTokens(JSON.parse(await readFile(join(root, "tokens.json"), "utf8")));
await mkdir(join(root, "out"), { recursive: true });
const file = join(root, "out", "tokens.canonical.json");
await writeFile(file, `${JSON.stringify(canonicalJson(tokens), null, 2)}\n`);
console.log(`${tokens.size} tokens → ${file}`);
