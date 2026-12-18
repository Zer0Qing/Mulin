const binaryData = (op, data, fields = {}) => request("toolpkg_data", {op, data, ...fields}).value;
const limitedBase64 = value => {
  check(typeof value === "string" && value.length <= maxGuestBase64, "Expected bounded Base64 data");
  return value;
};
const limitedText = value => {
  check(typeof value === "string" && value.length <= maxGuestBytes, "Expected bounded text");
  return value;
};
const pako = Object.freeze({
  inflate(data, options) {
    check(options?.to === "string", 'Inflate requires to: "string"');
    const input = data instanceof Uint8Array ? encodeBytes(data) : limitedBase64(data);
    return binaryData("inflate", input);
  },
  deflate(data) {
    const input = typeof data === "string" ? utf8(data) : data;
    check(input instanceof Uint8Array, "Expected UTF-8 text or Uint8Array");
    return decodeBytes(binaryData("deflate", encodeBytes(input)));
  }
});

const CryptoJS = (() => {
  const marker = () => Object.freeze(Object.create(null));
  const Utf8 = marker(), ECB = marker(), Pkcs7 = marker();
  const word = data => Object.freeze({data, toString: () => data});
  return Object.freeze({
    MD5: message => word(binaryData("md5", limitedText(message))),
    AES:Object.freeze({
      decrypt(ciphertext, key, options = {}) {
        check(object(options) && Object.keys(options).every(key => key === "mode" || key === "padding") &&
          (options.mode === undefined || options.mode === ECB) &&
          (options.padding === undefined || options.padding === Pkcs7), "Only legacy AES-ECB with PKCS7 is available");
        const raw = typeof key === "string" ? key : key?.data;
        return word(binaryData("legacyDecrypt", limitedBase64(ciphertext), {key:limitedText(raw)}));
      }
    }),
    enc:Object.freeze({Hex:Object.freeze({parse:value=>word(limitedText(value))}), Utf8}),
    mode:Object.freeze({ECB}), pad:Object.freeze({Pkcs7})
  });
})();

function registeredImageOperation(op, fields) {
  check(!registering && execution && !execution.closed, "No active image invocation");
  return request("toolpkg_image", {op, ...fields});
}

const Jimp = (() => {
  const imageCall = (op, fields) => emit("toolpkg_image", {op, ...fields});
  const mimeJpeg = "image/jpeg", mimePng = "image/png";
  class Image {
    #id;
    constructor(id) { this.#id = id; }
    get id() { return this.#id; }
    #activeId() {
      check(this.#id, "Image was released");
      return this.#id;
    }
    async crop(x, y, width, height) {
      const next = await imageCall("crop", {id:this.#activeId(), x, y, width, height});
      return new Image(next.id);
    }
    async composite(source, x, y) {
      check(source instanceof Image, "Expected a Jimp image");
      await imageCall("composite", {id:this.#activeId(), source:source.#activeId(), x, y});
      return this;
    }
    async getWidth() { return (await imageCall("size", {id:this.#activeId()})).width; }
    async getHeight() { return (await imageCall("size", {id:this.#activeId()})).height; }
    async getBase64(mime = mimeJpeg) { return (await imageCall("export", {id:this.#activeId(), mime})).data; }
    async release() {
      if (this.#id === undefined) return;
      await imageCall("release", {id:this.#id});
      this.#id = undefined;
    }
  }
  return Object.freeze({
    MIME_PNG:mimePng, MIME_JPEG:mimeJpeg,
    async read(input) {
      if (typeof input === "string" && input.startsWith("<link")) {
        check(input.length <= 128, "Invalid registered image link");
        return new Image(registeredImageOperation("openRegistered", {link:input}).id);
      }
      return new Image((await imageCall("read", {data:limitedBase64(input)})).id);
    },
    async create(width, height) { return new Image((await imageCall("create", {width,height})).id); }
  });
})();

const sessionStorage = (() => {
  const values = new Map();
  return Object.freeze({
    get length() { return values.size; },
    key(index) { return Number.isInteger(index) && index >= 0 ? [...values.keys()][index] ?? null : null; },
    getItem(key) { return values.get(String(key)) ?? null; },
    setItem(key, value) {
      key = String(key);
      value = String(value);
      check(key.length <= 512 && value.length <= 8192 && (values.has(key) || values.size < 64), "Session storage quota exceeded");
      values.set(key, value);
    },
    removeItem(key) { values.delete(String(key)); },
    clear() { values.clear(); }
  });
})();

for (const [name, value] of Object.entries({CryptoJS, Jimp, pako, sessionStorage, TextEncoder, TextDecoder, atob, btoa})) {
  Object.defineProperty(globalThis, name, {value, configurable:true, writable:true});
}
