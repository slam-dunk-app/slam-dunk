/** Shared by the demo and capture mode. */

import document from "../../scenarios.json" with { type: "json" };
import { validateScenarios, type Scenarios } from "../scenarios/index.ts";

export const scenarios: Scenarios = validateScenarios(document as Scenarios);

/** Wall-clock time at monotonic time 0: the scenarios' fixed "now". */
export const scenarioEpoch = Date.parse(scenarios.now);
