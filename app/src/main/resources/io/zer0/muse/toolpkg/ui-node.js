const uiTextFields = Object.freeze(["className", "text", "contentDesc", "resourceId", "bounds"]);
const uiBounds = /^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$/;

function snapshotNode(node, budget = {remaining:4096}, depth = 0) {
  check(object(node) && depth <= 64 && --budget.remaining >= 0, "Invalid or oversized UI snapshot");
  const fields = {isClickable:node.isClickable === true};
  for (const key of uiTextFields) {
    if (node[key] === undefined) continue;
    check(typeof node[key] === "string" && node[key].length <= 4096, "Invalid UI snapshot field: " + key);
    fields[key] = node[key];
  }
  check(node.children === undefined || Array.isArray(node.children), "Expected UI snapshot children");
  fields.children = Object.freeze((node.children ?? []).map(child => snapshotNode(child, budget, depth + 1)));
  return Object.freeze(fields);
}

function uiMatcher(criteria) {
  if (typeof criteria === "function") return node => {
    try { return Boolean(criteria(node)); }
    catch (error) {
      console.debug?.("UI snapshot predicate skipped: " + (error?.name ?? "Error"));
      return false;
    }
  };
  check(object(criteria), "Expected a UI node selector");
  const {exact = true, caseSensitive = true, ...fields} = criteria;
  const entries = Object.entries(fields);
  check(entries.every(([key]) => uiTextFields.includes(key) || ["clickable","isClickable","path"].includes(key)),
    "Unknown UI selector field");
  const normalize = value => caseSensitive ? value : value.toLowerCase();
  return node => entries.every(([key, expected]) => {
    const value = node[key === "clickable" ? "isClickable" : key];
    if (typeof expected !== "string" || typeof value !== "string") return value === expected;
    return exact ? normalize(value) === normalize(expected) : normalize(value).includes(normalize(expected));
  });
}

const snapshotWrapper = Symbol("UI snapshot child");
const unavailableUI = operation => fail("Tools.UI." + operation + " (requires an approved, observable UI target)");
const observedPages = new WeakMap();
const observedNodes = new WeakMap();
let lastNativeObservation;

function uiNodeText(node) {
  const attributes = uiTextFields.slice(1).filter(key => node[key] !== undefined)
    .map(key => key + "=" + JSON.stringify(node[key]));
  if (node.isClickable) attributes.push("clickable=true");
  return (node.className ?? "Node") + (attributes.length ? " " + attributes.join(" ") : "");
}

function uiTree(node, indent, filtered, keepRoot) {
  const entries = node.children.map(child => uiTree(child, indent + "  ", filtered, false)).filter(Boolean);
  if (filtered && !keepRoot && !entries.length && !node.isClickable && !node.text?.trim() &&
      !node.contentDesc?.trim() && !/(?:Button|EditText|CheckBox|Switch|RadioButton)$/.test(node.className ?? "")) return "";
  return [indent + uiNodeText(node), ...entries].join("\n");
}

async function nativeUiAction(op, node) {
  const observation = node === undefined ? lastNativeObservation : observedNodes.get(node)?.observation;
  check(observation && lastNativeObservation === observation, "Read the current approved UI page before acting");
  lastNativeObservation = undefined;
  const handle = node === undefined ? undefined : observedNodes.get(node).handle;
  return result(await emit("toolpkg_native_ui",{op,version:observation.version,node:handle}));
}

function selectorForClick(first, second, third) {
  if (object(first)) return first;
  check(typeof first === "string" && first.trim(), "Expected a UI element selector");
  if (typeof second === "string") {
    check(["resourceId","className","bounds"].includes(first),"Invalid UI selector type");
    return {[first]:second,index:third};
  }
  return {[uiBounds.test(first) ? "bounds" : "resourceId"]:first,index:second};
}

const nativeUI = Object.freeze({
  async getPageInfo(snapshot) {
    if (snapshot !== undefined) return uiPageSnapshot(snapshot);
    lastNativeObservation = undefined;
    const value = await emit("toolpkg_native_ui",{op:"read"});
    const page = uiPageSnapshot(value);
    check(typeof value.version === "string" && Array.isArray(value.uiElements.children) &&
      value.uiElements.children.every(child=>typeof child.handle === "string"), "Invalid native observation");
    const observation = {version:value.version,handles:value.uiElements.children.map(node=>node.handle),page};
    lastNativeObservation = observation;
    observedPages.set(page,observation);
    return page;
  },
  async captureScreenshot() { unavailableUI("captureScreenshot"); },
  async tap() { unavailableUI("tap"); },
  async longPress() { unavailableUI("longPress"); },
  async clickElement(first, second, third) {
    check(lastNativeObservation, "Read the current approved UI page before acting");
    const {index = 0, partialMatch = false, ...fields} = selectorForClick(first,second,third);
    check(Number.isInteger(index) && index >= 0 && Object.keys(fields).length, "Invalid UI selector");
    const node = UINode.fromPageInfo(lastNativeObservation.page).findAll({exact:!partialMatch,...fields})[index];
    check(node?.isClickable, "No matching clickable visible test control");
    return node.click();
  },
  async setText() { unavailableUI("setText"); },
  async pressKey() { unavailableUI("pressKey"); },
  async swipe() { unavailableUI("swipe"); },
  async scroll(direction) {
    check(direction === "up" || direction === "down", "Scroll direction must be up or down");
    return nativeUiAction(direction);
  },
  async runSubAgent() { unavailableUI("runSubAgent"); }
});

function uiPageSnapshot(page) {
  check(object(page) && typeof page.packageName === "string" && page.packageName.length <= 256 &&
    typeof page.activityName === "string" && page.activityName.length <= 256, "Expected UI page snapshot data");
  return Object.freeze(result({
    packageName:page.packageName, activityName:page.activityName, uiElements:snapshotNode(page.uiElements)
  }));
}

class UINode {
  #children;
  #rawNode;
  #parent;

  constructor(node, parent, internal) {
    check(parent === undefined || parent instanceof UINode, "Expected a UI parent node");
    this.#rawNode = internal === snapshotWrapper ? node : snapshotNode(node);
    this.#parent = parent;
  }

  get rawNode() { return this.#rawNode; }
  get parent() { return this.#parent; }
  get className() { return this.#rawNode.className; }
  get text() { return this.#rawNode.text; }
  get contentDesc() { return this.#rawNode.contentDesc; }
  get resourceId() { return this.#rawNode.resourceId; }
  get bounds() { return this.#rawNode.bounds; }
  get isClickable() { return this.#rawNode.isClickable; }
  get children() {
    return this.#children ??= Object.freeze(this.#rawNode.children.map(node => new UINode(node, this, snapshotWrapper)));
  }
  get childCount() { return this.#rawNode.children.length; }

  get path() {
    const siblings = this.parent?.children.filter(child => child.className === this.className);
    const index = Math.max(0, siblings?.indexOf(this) ?? 0);
    const segment = this.resourceId || this.text || this.contentDesc || (this.className ?? "Node") + "[" + index + "]";
    return this.parent ? this.parent.path + "/" + segment : segment;
  }

  get centerPoint() {
    const match = uiBounds.exec(this.bounds ?? "");
    if (!match) return undefined;
    const [left, top, right, bottom] = match.slice(1).map(Number);
    if (![left, top, right, bottom].every(Number.isSafeInteger) || right < left || bottom < top) return undefined;
    return {x:left + Math.floor((right - left) / 2), y:top + Math.floor((bottom - top) / 2)};
  }

  *#descendants(deep) {
    for (const child of this.children) {
      yield child;
      if (deep) yield* child.#descendants(true);
    }
  }

  allTexts(trim = true, skipEmpty = true) {
    const texts = [];
    for (const node of [this, ...this.#descendants(true)]) {
      if (node.text === undefined) continue;
      const text = trim ? node.text.trim() : node.text;
      if (text || !skipEmpty) texts.push(text);
    }
    return texts;
  }

  textContent(separator = " ") { return this.allTexts().join(separator); }
  hasText(text, caseSensitive = true) {
    if (typeof text !== "string" || text === "") return false;
    const matches = uiMatcher({text, caseSensitive, exact:false});
    return matches(this) || this.find(matches) !== undefined;
  }

  find(criteria, deep = true) {
    const matches = uiMatcher(criteria);
    for (const node of this.#descendants(deep)) if (matches(node)) return node;
    return undefined;
  }

  findAll(criteria, deep = true) {
    return Array.from(this.#descendants(deep)).filter(uiMatcher(criteria));
  }

  findByText(text, options) { return this.find({text,...options}); }
  findAllByText(text, options) { return this.findAll({text,...options}); }
  findById(resourceId, options) { return this.find({resourceId,exact:false,...options}); }
  findAllById(resourceId, options) { return this.findAll({resourceId,exact:false,...options}); }
  findByClass(className, options) { return this.find({className,...options}); }
  findAllByClass(className, options) { return this.findAll({className,...options}); }
  findByContentDesc(contentDesc, options) { return this.find({contentDesc,...options}); }
  findAllByContentDesc(contentDesc, options) { return this.findAll({contentDesc,...options}); }
  findClickable() { return this.findAll({isClickable:true}); }

  closest(criteria) {
    const matches = uiMatcher(criteria);
    for (let node = this.parent; node; node = node.parent) if (matches(node)) return node;
    return undefined;
  }

  toString() { return uiNodeText(this.#rawNode); }
  toTree(indent = "") { return uiTree(this.#rawNode, String(indent), false, true); }
  toTreeString(indent = "") { return uiTree(this.#rawNode, String(indent), true, this.#parent === undefined); }

  equals(other) {
    if (!(other instanceof UINode)) return false;
    if (this === other) return true;
    if (this.resourceId && other.resourceId) return this.resourceId === other.resourceId;
    if (this.bounds && other.bounds) return this.bounds === other.bounds;
    return Boolean(this.text && this.className && this.text === other.text && this.className === other.className);
  }

  async click() {
    check(observedNodes.has(this), "Only a node from the approved UI page can be activated");
    return nativeUiAction("click",this);
  }
  async longPress() { unavailableUI("longPress"); }
  async setText() { unavailableUI("setText"); }
  async wait(ms = 1000) {
    check(observedNodes.has(this) || observedPages.has(this.#rawNode), "Only an approved UI observation can be refreshed");
    return UINode.refresh(ms);
  }
  async clickAndWait(ms) { await this.click(); return UINode.refresh(ms); }
  async longPressAndWait() { await this.longPress(); return this.wait(); }

  static fromPageInfo(value) {
    const page = uiPageSnapshot(value);
    const root = new UINode(page.uiElements, undefined, snapshotWrapper);
    const observation = observedPages.get(value);
    if (observation) {
      observedPages.set(root.#rawNode,observation);
      root.children.forEach((node,index)=>observedNodes.set(node,{observation,handle:observation.handles[index]}));
    }
    Object.defineProperty(root, "toFormattedString", {
      value:() => page.packageName + " / " + page.activityName + "\n" + uiTree(page.uiElements, "", true, true)
    });
    return root;
  }

  static async getCurrentPage() { return UINode.fromPageInfo(await nativeUI.getPageInfo()); }
  static async refresh(ms = 1000) {
    check(Number.isInteger(ms) && ms >= 0 && ms <= 5000,"Invalid UI refresh delay");
    await new Promise(resolve=>setTimeout(resolve,ms));
    return UINode.getCurrentPage();
  }
  static async findAndWait(query, ms) {
    const page = lastNativeObservation?.page;
    check(page && UINode.fromPageInfo(page).find(query), "No matching visible test control in the approved page");
    return UINode.refresh(ms);
  }
  static async clickAndWait(query, ms) { await nativeUI.clickElement(query); return UINode.refresh(ms); }
  static async longPressAndWait() { unavailableUI("longPress"); }
}
