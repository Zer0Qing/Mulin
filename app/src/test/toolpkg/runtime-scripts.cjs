const fs = require("node:fs");
const path = require("node:path");

const main = path.resolve(__dirname, "../../main");
const converter = fs.readFileSync(path.join(main,
  "java/io/zer0/muse/data/plugin/OperitToolPackage.kt"), "utf8");
const declaration = /private val hostCode: String by lazy\s*\{\s*listOf\(([^)]*)\)/.exec(converter);
if (!declaration) throw Error("ToolPkg runtime assembly declaration is missing");
const entries = declaration[1].trim().replace(/,\s*$/, "");
let names;
try {
  names = JSON.parse("[" + entries + "]");
} catch (error) {
  throw new Error("Invalid ToolPkg runtime assembly declaration", {cause: error});
}
if (!names.length || !names.every(name => typeof name === "string" && /^[a-z]+(?:-[a-z]+)*$/.test(name))) {
  throw new Error("Invalid ToolPkg runtime script name");
}
if (new Set(names).size !== names.length) throw new Error("Duplicate ToolPkg runtime script");

const resource = "app/src/main/resources/io/zer0/muse/toolpkg";
const androidRoot = path.resolve(__dirname, "../../../..");
const directory = path.join(androidRoot, resource);
const packaged = fs.readdirSync(directory).filter(name => name.endsWith(".js")).map(name => name.slice(0, -3));
const missing = names.filter(name => !packaged.includes(name));
const unregistered = packaged.filter(name => !names.includes(name));
if (missing.length || unregistered.length) {
  throw new Error(`ToolPkg runtime scripts differ: missing [${missing}], unregistered [${unregistered}]`);
}

const source = (name, root = androidRoot) => fs.readFileSync(path.join(root, resource, name + ".js"), "utf8");
const scripts = names.map(name => source(name)).join("\n");

module.exports = {names, scripts, source};
