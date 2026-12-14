const androidPackageName = /^[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+$/;
const androidMainAction = "android.intent.action.MAIN";
const androidLauncherCategory = "android.intent.category.LAUNCHER";
const androidComponentName = /^\.?[a-zA-Z_$][a-zA-Z0-9_$]*(?:\.[a-zA-Z_$][a-zA-Z0-9_$]*)*$/;
const refuseAndroid = feature => fail("Android." + feature);

async function approvedLauncher(packageName, component) {
  check(typeof System.intent === "function", "Approved Android activity dispatch is unavailable");
  check(typeof packageName === "string" && packageName.length <= 180 && androidPackageName.test(packageName) &&
    (component === undefined || (typeof component === "string" && component.length <= 180 &&
      androidComponentName.test(component))), "Use an explicit Launcher activity");
  const receipt = await System.startApp(packageName, component);
  check(receipt?.success === true && receipt.packageName === packageName, "App launch was not confirmed");
  return receipt;
}

function intentText(value) {
  check(typeof value === "string" && value.length > 0 && value.length <= 2048 && !/[\u0000-\u001f\u007f]/.test(value),
    "Invalid Android intent field");
  return value;
}

function intentExtra(value) {
  const isScalar = item => item === null || typeof item === "boolean" ||
    (typeof item === "string" && item.length <= 4096) || Number.isFinite(item);
  if (isScalar(value)) return value;
  check(Array.isArray(value) && value.length <= 64 && Array.from(value).every(isScalar),
    "Intent extras must be scalar data or arrays of scalar data");
  return Object.freeze(Array.from(value));
}

class AdbExecutor {
  async executeAdb() { refuseAndroid("executeAdb"); }
  async executeShell() { refuseAndroid("executeShell"); }
  parseKeyValueOutput(output, separator = ": ") {
    check(typeof output === "string" && typeof separator === "string" && separator, "Expected delimited text");
    const values = Object.create(null);
    for (const line of output.split(/\r?\n/)) {
      const offset = line.indexOf(separator);
      if (offset > 0) values[line.slice(0, offset).trim()] = line.slice(offset + separator.length).trim();
    }
    return values;
  }
  escapeShellArg() { refuseAndroid("escapeShellArg"); }
}

class Intent {
  constructor(action) {
    this.action = action === undefined ? undefined : intentText(action);
    this.packageName = undefined;
    this.component = undefined;
    this.extras = Object.create(null);
    this.flags = [];
    this.categories = [];
    this.executor = new AdbExecutor();
    this.uri = undefined;
    this.type = undefined;
  }

  setPackage(packageName) {
    check(typeof packageName === "string" && packageName.length <= 256 && androidPackageName.test(packageName),
      "Invalid Android package name");
    this.packageName = packageName;
    this.component = undefined;
    return this;
  }
  setComponent(packageName, component) {
    const target = intentText(component);
    check(androidComponentName.test(target), "Invalid Android component");
    this.setPackage(packageName);
    this.component = target;
    return this;
  }
  setAction(action) { this.action = intentText(action); return this; }
  setData(uri) { this.uri = intentText(uri); return this; }
  setType(type) { this.type = intentText(type); return this; }
  addCategory(category) {
    category = intentText(category);
    if (!this.hasCategory(category)) this.categories.push(category);
    return this;
  }
  removeCategory(category) { this.categories = this.categories.filter(value => value !== category); return this; }
  hasCategory(category) { return this.categories.includes(category); }
  getCategories() { return this.categories.slice(); }
  clearCategories() { this.categories = []; return this; }
  addFlag(flag) {
    if (typeof flag === "number") {
      check(Number.isInteger(flag) && flag >= -2147483648 && flag <= 4294967295, "Invalid Android intent flag");
      flag = String(flag);
    }
    flag = intentText(flag);
    if (!this.flags.includes(flag)) this.flags.push(flag);
    return this;
  }
  putExtra(key, value) {
    key = intentText(key);
    check(key.length <= 128 && (own(this.extras,key) || Object.keys(this.extras).length < 64), "Too many or oversized intent extras");
    this.extras[key] = intentExtra(value);
    return this;
  }

  async start() {
    check(typeof System.intent === "function", "Approved Android activity dispatch is unavailable");
    const {action, packageName, component, categories, flags, extras, uri, type} = this;
    check(object(extras) && !Object.keys(extras).length && Array.isArray(flags) && !flags.length &&
      Array.isArray(categories) && uri === undefined && type === undefined, "Intent payload is outside the approved activity contract");
    if (action === androidMainAction) {
      check(categories.length === 1 && categories[0] === androidLauncherCategory, "Use an explicit Launcher activity");
      const receipt = await approvedLauncher(packageName, component);
      return result({
        action, package_name:packageName, component:receipt.activity ?? component ?? "", uri:"",
        flags:0, extras_count:0, type:"activity", result:"submitted"
      });
    }
    check(packageName === undefined && component === undefined && !categories.length,
      "Android settings activities accept only an action");
    return System.intent({action,type:"activity"});
  }
  async sendBroadcast() { refuseAndroid("sendBroadcast"); }
  async startService() { refuseAndroid("startService"); }
}

class PackageManager extends AdbExecutor {
  async #hostApp() {
    const app = await emit("toolpkg_public_app");
    check(object(app) && typeof app.packageName === "string" && androidPackageName.test(app.packageName),
      "Public host app descriptor unavailable");
    return app;
  }
  async getList(includeSystem = false) {
    check(includeSystem === false, "System package enumeration is unavailable");
    return [(await this.#hostApp()).packageName];
  }
  async getInfo(packageName) {
    const app = await this.#hostApp();
    check(packageName === app.packageName, "Package information is limited to the host application");
    return result({packageName, versionName:app.versionName, versionCode:app.versionCode,
      permissions:[], activities:[], services:[]});
  }
  async isInstalled(packageName) {
    const packages = await this.getList();
    check(packages.includes(packageName), "Package visibility is limited to the host application");
    return true;
  }
  async install() { refuseAndroid("PackageManager.install"); }
  async uninstall() { refuseAndroid("PackageManager.uninstall"); }
  async clearData() { refuseAndroid("PackageManager.clearData"); }
}

class ContentProvider extends AdbExecutor {
  constructor(uri) { super(); this.setUri(uri); }
  setUri(uri) { this.uri = intentText(uri); return this; }
  async query() { refuseAndroid("ContentProvider.query"); }
  async insert() { refuseAndroid("ContentProvider.insert"); }
  async update() { refuseAndroid("ContentProvider.update"); }
  async delete() { refuseAndroid("ContentProvider.delete"); }
}

class SystemManager extends AdbExecutor {
  async getSetting(namespace, setting) {
    check(typeof System.getSetting === "function", "Public Android settings are unavailable");
    const settingValue = await System.getSetting(setting, namespace);
    check(settingValue?.value != null, "Public Android setting was not returned");
    return String(settingValue.value);
  }
  async getProperty() { refuseAndroid("SystemManager.getProperty"); }
  async setProperty() { refuseAndroid("SystemManager.setProperty"); }
  async getAllProperties() { refuseAndroid("SystemManager.getAllProperties"); }
  async setSetting() { refuseAndroid("SystemManager.setSetting"); }
  async listSettings() { refuseAndroid("SystemManager.listSettings"); }
  async getScreenInfo() { refuseAndroid("SystemManager.getScreenInfo"); }
}

class DeviceController extends AdbExecutor {
  constructor() { super(); this.systemManager = new SystemManager(); }
  async takeScreenshot() { refuseAndroid("DeviceController.takeScreenshot"); }
  async recordScreen() { refuseAndroid("DeviceController.recordScreen"); }
  async setBrightness() { refuseAndroid("DeviceController.setBrightness"); }
  async setVolume() { refuseAndroid("DeviceController.setVolume"); }
  async setAirplaneMode() { refuseAndroid("DeviceController.setAirplaneMode"); }
  async setWiFi() { refuseAndroid("DeviceController.setWiFi"); }
  async setBluetooth() { refuseAndroid("DeviceController.setBluetooth"); }
  async lock() { refuseAndroid("DeviceController.lock"); }
  async unlock() { refuseAndroid("DeviceController.unlock"); }
  async reboot() { refuseAndroid("DeviceController.reboot"); }
}

class Android {
  constructor() {
    this.packageManager = new PackageManager();
    this.systemManager = new SystemManager();
    this.deviceController = new DeviceController();
  }
  createIntent(action) { return new Intent(action); }
  createContentProvider(uri) { return new ContentProvider(uri); }
}
