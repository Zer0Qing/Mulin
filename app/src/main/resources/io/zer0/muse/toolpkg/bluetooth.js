function bluetoothFailure(code, message) {
  const error = new Error(message);
  error.code = code;
  error.data = {ok: false, code, message};
  return error;
}

async function bluetoothRequest(op, options = {}, sessionId) {
  if (!object(options)) throw bluetoothFailure("invalid_argument", "Bluetooth options must be an object.");
  let value;
  try {
    value = await emit("toolpkg_bluetooth", {...options, sessionId, op});
  } catch (_) {
    throw bluetoothFailure("unavailable", "The Bluetooth request could not reach the plugin page.");
  }
  if (value?.ok === false) throw bluetoothFailure(value.code, value.message);
  return object(value) ? result(value) : value;
}

const systemBluetooth = Object.freeze({
  requestPermission: () => bluetoothRequest("requestPermission"),
  getState: () => bluetoothRequest("getState"),
  requestEnable: () => bluetoothRequest("requestEnable"),
  listBondedDevices: () => bluetoothRequest("listBondedDevices"),
  scan: options => bluetoothRequest("scan", options),
  connect: options => bluetoothRequest("connect", options),
  listen: options => bluetoothRequest("listen", options),
  accept: (id, timeoutMs) => bluetoothRequest("accept", {timeoutMs}, id),
  send: (id, options) => bluetoothRequest("send", options, id),
  read: (id, options) => bluetoothRequest("read", options, id),
  sendAndRead: (id, options) => bluetoothRequest("sendAndRead", options, id),
  close: id => bluetoothRequest("close", {}, id),
  ble: Object.freeze({
    connect: options => bluetoothRequest("ble.connect", options),
    discoverServices: (id, timeoutMs) => bluetoothRequest("ble.discoverServices", {timeoutMs}, id),
    readCharacteristic: (id, options) => bluetoothRequest("ble.readCharacteristic", options, id),
    writeCharacteristic: (id, options) => bluetoothRequest("ble.writeCharacteristic", options, id),
    writeAndReadCharacteristic: (id, options) => bluetoothRequest("ble.writeAndReadCharacteristic", options, id),
    subscribe: (id, options) => bluetoothRequest("ble.subscribe", options, id),
    readNotifications: (id, limit) => bluetoothRequest("ble.readNotifications", {limit}, id),
  }),
});

function bluetoothAlias(op, options, id) {
  return bluetoothRequest(op, {
    address: options.address, uuid: options.uuid, text: options.text,
    dataBase64: options.data_base64 ?? options.dataBase64,
    maxBytes: options.max_bytes ?? options.maxBytes, timeoutMs: options.timeout_ms ?? options.timeoutMs,
    autoConnect: options.auto_connect ?? options.autoConnect, limit: options.limit, enable: options.enable,
    durationMs: options.duration_ms ?? options.durationMs, includeBle: options.include_ble ?? options.includeBle,
    serviceUuid: options.service_uuid ?? options.serviceUuid,
    characteristicUuid: options.characteristic_uuid ?? options.characteristicUuid,
    writeServiceUuid: options.write_service_uuid ?? options.writeServiceUuid,
    writeCharacteristicUuid: options.write_characteristic_uuid ?? options.writeCharacteristicUuid,
    readServiceUuid: options.read_service_uuid ?? options.readServiceUuid,
    readCharacteristicUuid: options.read_characteristic_uuid ?? options.readCharacteristicUuid,
  }, id);
}

const bluetoothSessionId = options => options.session_id ?? options.sessionId;
const bluetoothToolAliases = Object.freeze({
  request_bluetooth_permission: systemBluetooth.requestPermission,
  get_bluetooth_state: systemBluetooth.getState,
  request_enable_bluetooth: systemBluetooth.requestEnable,
  list_bluetooth_bonded_devices: systemBluetooth.listBondedDevices,
  scan_bluetooth_devices: options => bluetoothAlias("scan", options),
  bluetooth_connect: options => bluetoothAlias("connect", options),
  bluetooth_listen: options => bluetoothAlias("listen", options),
  bluetooth_accept: options => bluetoothAlias("accept", options, options.listener_session_id ?? options.listenerSessionId),
  bluetooth_send: options => bluetoothAlias("send", options, bluetoothSessionId(options)),
  bluetooth_read: options => bluetoothAlias("read", options, bluetoothSessionId(options)),
  bluetooth_send_and_read: options => bluetoothAlias("sendAndRead", options, bluetoothSessionId(options)),
  bluetooth_close: options => systemBluetooth.close(bluetoothSessionId(options)),
  bluetooth_ble_connect: options => bluetoothAlias("ble.connect", options),
  bluetooth_ble_discover_services: options => bluetoothAlias("ble.discoverServices", options, bluetoothSessionId(options)),
  bluetooth_ble_read_characteristic: options => bluetoothAlias("ble.readCharacteristic", options, bluetoothSessionId(options)),
  bluetooth_ble_write_characteristic: options => bluetoothAlias("ble.writeCharacteristic", options, bluetoothSessionId(options)),
  bluetooth_ble_write_and_read_characteristic: options => bluetoothAlias("ble.writeAndReadCharacteristic", options, bluetoothSessionId(options)),
  bluetooth_ble_subscribe_characteristic: options => bluetoothAlias("ble.subscribe", options, bluetoothSessionId(options)),
  bluetooth_ble_read_notifications: options => bluetoothAlias("ble.readNotifications", options, bluetoothSessionId(options)),
});
