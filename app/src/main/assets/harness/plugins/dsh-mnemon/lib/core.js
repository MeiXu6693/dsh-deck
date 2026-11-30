import { t as provideMemoryRuntime } from "./runtime-BOvnT1CC.js";
//#region src/core/plugin.ts
const name = "dsh-mnemon-core";
const provide = ["mnemonMemory"];
const inject = [];
function apply(context) {
	provideMemoryRuntime(context);
}
//#endregion
export { apply, inject, name, provide };
