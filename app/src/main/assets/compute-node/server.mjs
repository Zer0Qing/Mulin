#!/usr/bin/env node
/**
 * Muse compute node control plane.
 *
 * Runs on a Linux host under the current SSH user's HOME. The process owns the
 * HTTP/WebSocket control surface described by the Wave 1 protocol contract,
 * keeps all state under ~/.muse-node and confines file operations to
 * ~/muse-workspace.
 *
 * Node >= 20 is required. The implementation intentionally depends only on
 * Node built-ins so that bootstrap can push a single self-contained file.
 */

import http from 'node:http';
import https from 'node:https';
import crypto from 'node:crypto';
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import fs from 'node:fs';
import fsp from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { pipeline } from 'node:stream/promises';
import { StringDecoder } from 'node:string_decoder';
import { fileURLToPath, pathToFileURL } from 'node:url';

const SERVER_VERSION = '1.0.0';
const DEFAULT_PORT = 18765;
const DEFAULT_TIMEOUT_SEC = 120;
const MAX_TIMEOUT_SEC = 3600;
const EXEC_CANCEL_FENCE_MS = MAX_TIMEOUT_SEC * 1000;
const MAX_EXEC_CANCEL_FENCES = 1024;
const MAX_FILE_BYTES = 10 * 1024 * 1024;
const WORKSPACE_DIRECTORY_FLAGS = fs.constants.O_RDONLY | fs.constants.O_DIRECTORY | fs.constants.O_NOFOLLOW;
const MAX_BODY_BYTES = 12 * 1024 * 1024;
const MAX_HANDOFF_BYTES = 128 * 1024 * 1024;
const MAX_HANDOFF_WRITES = 2;
const MATERIAL_SYNC_ROUTE = /^\/material-sync\/([a-f0-9]{64})(?:\/([a-f0-9]{64})(\/ack)?)?$/;
const MATERIAL_SYNC_PAGE_SIZE = 48;
const MATERIAL_SYNC_MIME = 'application/x-muse-material';
const MAX_MATERIAL_SYNC_BYTES = 16 * 1024 * 1024 + 512 * 1024;
const MAX_DOCUMENT_JOBS = 2;
const MAX_DOCUMENT_STATES = 64;
const DOCUMENT_TIMEOUT_MS = 120_000;
const DOCUMENT_ROUTE = /^\/handoffs\/([a-f0-9]{64})\/documents\/(index|compress)(\/file)?$/;
const DOCUMENT_INDEX = fileURLToPath(new URL('./document-index.py', import.meta.url));
const DOCUMENT_RESULTS = {
  index: { name: 'source-index.md', contentType: 'text/markdown; charset=utf-8', maxBytes: 3 * 1024 * 1024 },
  compress: { name: 'compressed.pdf', contentType: 'application/pdf', maxBytes: MAX_HANDOFF_BYTES },
};

async function sha256File(file, bytes) {
  const digest = crypto.createHash('sha256');
  for await (const chunk of fs.createReadStream(file, { end: bytes - 1 })) digest.update(chunk);
  return digest.digest('hex');
}

function materialSyncIdentity(keyHeader, signatureHeader, message) {
  if (typeof keyHeader !== 'string' || typeof signatureHeader !== 'string' ||
      keyHeader.length > 160 || signatureHeader.length > 128 ||
      !/^[A-Za-z0-9+/]+={0,2}$/.test(keyHeader) || !/^[A-Za-z0-9+/]+={0,2}$/.test(signatureHeader)) {
    throw httpError(400, 'MATERIAL_SYNC_SIGNATURE', '成果包设备签名不合法');
  }
  try {
    const der = Buffer.from(keyHeader, 'base64');
    const signature = Buffer.from(signatureHeader, 'base64');
    if (der.toString('base64') !== keyHeader || signature.toString('base64') !== signatureHeader) {
      throw new Error('non-canonical signature encoding');
    }
    const key = crypto.createPublicKey({ key: der, format: 'der', type: 'spki' });
    if (key.asymmetricKeyType !== 'ec' || key.asymmetricKeyDetails?.namedCurve !== 'prime256v1' ||
        !key.export({ format: 'der', type: 'spki' }).equals(der) ||
        !crypto.verify('sha256', Buffer.from(message, 'utf8'), key, signature)) {
      throw new Error('invalid material signature');
    }
    return crypto.createHash('sha256').update(der).digest('hex');
  } catch {
    // Cryptographic parsing can include transport details. Keep the protocol error stable.
    throw httpError(400, 'MATERIAL_SYNC_SIGNATURE', '成果包设备签名不合法');
  }
}
const ACP_MAX_LINE_BYTES = 256 * 1024;
const ACP_MAX_ANSWER_CHARS = 64 * 1024;
const ACP_MAX_PROMPT_CHARS = 16 * 1024;
const ACP_MAX_SESSIONS = 6;
const ACP_MAX_TURNS = 30;
const ACP_START_TIMEOUT_MS = 15_000;
const ACP_PROMPT_TIMEOUT_MS = 120_000;
const ACP_IDLE_TIMEOUT_MS = 15 * 60_000;
const ACP_UUID = '[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}';
const ACP_ROUTE = new RegExp('^/acp/sessions/(' + ACP_UUID + ')(?:/turns/(' + ACP_UUID + ')(/cancel)?)?$');
const MAX_JOB_BUFFER_BYTES = 2 * 1024 * 1024;
const MAX_JOB_BUFFER_FRAMES = 4096;
const MAX_EXEC_SOCKET_QUEUE = 256 * 1024;
const EXEC_RUN_ID = /^[A-Za-z0-9._:-]{1,128}$/;
const MAX_OUTBOX_TAIL_CHARS = 16 * 1024;
const DEFAULT_BROWSER_IDLE_MS = 5 * 60 * 1000;
const MAX_BROWSER_FRAME_BYTES = 80 * 1024;
const MAX_BROWSER_PROFILE_BYTES = 1024 * 1024;
const BOT_LIVE_PROTOCOL = 1;
const COLLABORATION_ROOM_PROTOCOL = 1;
const BOT_LIVE_MAX_LEASE_MS = 5 * 60_000;
const BOT_LIVE_REQUEST_MS = 20_000;
const BOT_LIVE_DESKTOP_MS = 25_000;
const BOT_LIVE_MAX_LEASES = 256;
const BOT_LIVE_UUID = new RegExp('^' + ACP_UUID + '$');
const BOT_LIVE_ID = /^[a-zA-Z0-9_.:-]{1,128}$/;
const WS_GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';

const CONTENT_TYPES = new Map([
  ['.json', 'application/json; charset=utf-8'],
  ['.txt', 'text/plain; charset=utf-8'],
  ['.md', 'text/markdown; charset=utf-8'],
  ['.js', 'text/javascript; charset=utf-8'],
  ['.mjs', 'text/javascript; charset=utf-8'],
  ['.html', 'text/html; charset=utf-8'],
  ['.css', 'text/css; charset=utf-8'],
  ['.png', 'image/png'],
  ['.jpg', 'image/jpeg'],
  ['.jpeg', 'image/jpeg'],
  ['.pdf', 'application/pdf'],
]);

function sha256Hex(value) {
  return crypto.createHash('sha256').update(value, 'utf8').digest('hex');
}

function fingerprintOf(value) {
  return 'sha256:' + sha256Hex(value);
}

const PAIRING_HEX = /^[0-9a-fA-F]{64}$/;

function pairingError(code) {
  const error = new Error(code);
  error.code = code;
  return error;
}

/**
 * 本机人工核对短码，与手机端 NodePairingPayload.shortVerificationCode 使用同一派生规则。
 * 指纹与 Token 只在内存中参与哈希，返回值只有短码本身。
 */
function pairingShortCode(fingerprintHex, token) {
  if (typeof fingerprintHex !== 'string' || !PAIRING_HEX.test(fingerprintHex)) {
    throw pairingError('PAIRING_FINGERPRINT_INVALID');
  }
  if (typeof token !== 'string' || !PAIRING_HEX.test(token)) {
    throw pairingError('PAIRING_TOKEN_INVALID');
  }
  const digest = crypto.createHash('sha256')
    .update(fingerprintHex.toLowerCase() + '\u0000' + token.toLowerCase(), 'utf8')
    .digest();
  const code = digest.subarray(0, 3).toString('hex').toUpperCase();
  return code.slice(0, 3) + '-' + code.slice(3, 6);
}

/**
 * 仅由显式的 --pairing-code 本机命令调用：读取现有 DIRECT_TLS 配置、证书与 Token，不启动服务、不写文件。
 * 抛出的错误只带稳定错误码，不携带路径、地址或凭据。
 */
async function readLocalPairingShortCode(options = {}) {
  const homeDir = path.resolve(options.homeDir || process.env.MUSE_NODE_HOME || os.homedir());
  const dataDir = path.join(homeDir, '.muse-node');
  const configPath = options.configPath ? path.resolve(options.configPath) : path.join(dataDir, 'node.json');
  let config;
  try {
    config = JSON.parse(await fsp.readFile(configPath, 'utf8'));
  } catch {
    throw pairingError('PAIRING_LOCAL_CONFIG_UNAVAILABLE');
  }
  if (!config || config.tls !== true) throw pairingError('PAIRING_DIRECT_TLS_REQUIRED');
  let fingerprintHex;
  try {
    const certificate = new crypto.X509Certificate(await fsp.readFile(path.join(dataDir, 'certs', 'cert.pem')));
    fingerprintHex = crypto.createHash('sha256').update(certificate.raw).digest('hex');
  } catch {
    throw pairingError('PAIRING_LOCAL_CERTIFICATE_UNAVAILABLE');
  }
  let token;
  try {
    token = (await fsp.readFile(path.join(dataDir, 'auth.token'), 'utf8')).trim();
  } catch {
    throw pairingError('PAIRING_LOCAL_TOKEN_UNAVAILABLE');
  }
  return pairingShortCode(fingerprintHex, token);
}

function pairingFailureMessage(error) {
  switch (error?.code) {
    case 'PAIRING_DIRECT_TLS_REQUIRED': return 'DIRECT_TLS is not enabled';
    case 'PAIRING_LOCAL_CONFIG_UNAVAILABLE': return 'local node configuration is unavailable';
    case 'PAIRING_LOCAL_CERTIFICATE_UNAVAILABLE': return 'local TLS certificate is unavailable';
    case 'PAIRING_LOCAL_TOKEN_UNAVAILABLE': return 'local node token is unavailable';
    default: return 'local pairing state is invalid';
  }
}

function round1(value) {
  return Math.round(value * 10) / 10;
}

function toInt(value, fallback, min, max) {
  const parsed = Number.parseInt(value, 10);
  if (!Number.isFinite(parsed)) return fallback;
  return Math.min(max, Math.max(min, parsed));
}

function httpError(status, code, message) {
  const error = new Error(message);
  error.status = status;
  error.code = code;
  return error;
}

function browserProfileKey(value) {
  if (typeof value !== 'string' || !/^[0-9a-f]{64}$/.test(value)) {
    throw httpError(400, 'INVALID_BROWSER_PROFILE', '私密浏览器凭据无效');
  }
  return Buffer.from(value, 'hex');
}

function browserProfileOrigin(value) {
  try {
    if (typeof value !== 'string') throw new TypeError('Expected a URL string');
    const url = new URL(value);
    if (url.protocol === 'https:' && !url.port && !url.username && !url.password) return url.origin;
  } catch { /* Invalid URL. */ }
  throw httpError(400, 'INVALID_BROWSER_PROFILE', '请输入使用标准端口的 HTTPS 网站地址');
}

function botLiveOrigin(value) {
  if (typeof value !== 'string' || value.length > 253) return null;
  try {
    const url = new URL(value);
    if (value === url.origin && url.protocol === 'https:' &&
        /^[a-z0-9-]+(?:\.[a-z0-9-]+)+$/.test(url.hostname) && /[a-z]/.test(url.hostname.split('.').at(-1))) {
      return value;
    }
  } catch {
    // Invalid input has no grantable origin.
  }
  return null;
}

function validBotLiveGrant(grant) {
  const binding = grant?.binding;
  return grant && binding && BOT_LIVE_UUID.test(grant.leaseId) && BOT_LIVE_UUID.test(grant.approvalId) &&
    ['taskId', 'botId', 'originSessionId', 'requestMessageId', 'runId', 'spaceId'].every((key) =>
      typeof binding[key] === 'string' && BOT_LIVE_ID.test(binding[key])) &&
    typeof grant.nodeId === 'string' && BOT_LIVE_ID.test(grant.nodeId) &&
    [grant.planVersion, grant.planControlSequence, binding.generation, binding.revision, grant.expiresAt]
      .every((value) => Number.isSafeInteger(value) && value >= 0) &&
    botLiveOrigin(grant.origin) === grant.origin && typeof grant.origin === 'string';
}

function botLiveGrantIdentity(grant) {
  const b = grant.binding;
  return JSON.stringify([grant.leaseId, grant.approvalId, grant.nodeId, grant.origin, grant.expiresAt,
    grant.planVersion, grant.planControlSequence, b.taskId, b.botId, b.originSessionId, b.requestMessageId,
    b.runId, b.spaceId, b.revision, b.generation]);
}

function filterBrowserProfileState(state, origin) {
  const host = new URL(origin).hostname;
  return {
    cookies: state.cookies.filter((cookie) =>
      cookie.secure && cookie.domain === host && !cookie.partitionKey &&
      (cookie.expires === -1 || cookie.expires > Date.now() / 1000)),
    origins: state.origins.filter((entry) => entry.origin === origin),
  };
}

function encodeBrowserProfile(state, key, origin) {
  const body = Buffer.from(JSON.stringify(state), 'utf8');
  try {
    if (body.length > MAX_BROWSER_PROFILE_BYTES) {
      throw httpError(413, 'BROWSER_PROFILE_TOO_LARGE', '登录状态超过保存大小限制');
    }
    const iv = crypto.randomBytes(12);
    const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
    cipher.setAAD(Buffer.from('muse-browser-profile-v1\0' + origin));
    const encrypted = Buffer.concat([cipher.update(body), cipher.final()]);
    return Buffer.concat([iv, cipher.getAuthTag(), encrypted]);
  } finally {
    body.fill(0);
  }
}

function decodeBrowserProfile(bytes, key, origin) {
  if (bytes.length <= 28 || bytes.length > MAX_BROWSER_PROFILE_BYTES + 28) {
    throw httpError(409, 'BROWSER_PROFILE_INVALID', '登录状态损坏，请清除后重新登录');
  }
  try {
    const decipher = crypto.createDecipheriv('aes-256-gcm', key, bytes.subarray(0, 12));
    decipher.setAAD(Buffer.from('muse-browser-profile-v1\0' + origin));
    decipher.setAuthTag(bytes.subarray(12, 28));
    const plain = Buffer.concat([decipher.update(bytes.subarray(28)), decipher.final()]);
    try {
      return filterBrowserProfileState(JSON.parse(plain.toString('utf8')), origin);
    } finally {
      plain.fill(0);
    }
  } catch {
    throw httpError(409, 'BROWSER_PROFILE_INVALID', '登录状态损坏，请清除后重新登录');
  }
}

function isInside(root, target) {
  const relative = path.relative(root, target);
  return relative === '' || (!relative.startsWith('..') && !path.isAbsolute(relative));
}

function expandHome(value, homeDir) {
  if (value === '~') return homeDir;
  if (value.startsWith('~/')) return path.join(homeDir, value.slice(2));
  return value;
}

function silentLogger() {
  return { info() {}, warn() {}, error() {} };
}

function createRotatingLogger(logFile, maxBytes = 10 * 1024 * 1024) {
  const write = (level, message) => {
    const line = '[' + new Date().toISOString() + '] [' + level + '] ' + message + '\n';
    try {
      fs.mkdirSync(path.dirname(logFile), { recursive: true });
      let size = 0;
      try {
        size = fs.statSync(logFile).size;
      } catch {
        size = 0;
      }
      if (size > maxBytes) {
        try {
          fs.renameSync(logFile, logFile + '.1');
        } catch {
          // A concurrent rotate already moved the file; keep writing to a fresh one.
        }
      }
      fs.appendFileSync(logFile, line, { encoding: 'utf8', mode: 0o600 });
    } catch {
      // Logging failure must never take the daemon down.
    }
  };
  return {
    info(message) { write('info', message); },
    warn(message) { write('warn', message); },
    error(message) { write('error', message); },
  };
}

function sendJson(res, status, payload) {
  if (res.writableEnded) return;
  const body = Buffer.from(JSON.stringify(payload), 'utf8');
  res.writeHead(status, {
    'content-type': 'application/json; charset=utf-8',
    'content-length': String(body.length),
    'cache-control': 'no-store',
  });
  res.end(body);
}

function sendError(res, status, code, message) {
  sendJson(res, status, { ok: false, code, message });
}

function readRawBody(req, limit = MAX_BODY_BYTES) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    let settled = false;
    req.on('data', (chunk) => {
      if (settled) return;
      total += chunk.length;
      if (total > limit) {
        settled = true;
        req.resume();
        reject(httpError(413, 'BODY_TOO_LARGE', '请求体超过大小限制'));
        return;
      }
      chunks.push(chunk);
    });
    req.on('end', () => {
      if (settled) return;
      settled = true;
      resolve(Buffer.concat(chunks));
    });
    req.on('error', (error) => {
      if (settled) return;
      settled = true;
      reject(error);
    });
  });
}

async function readJsonBody(req, limit = MAX_BODY_BYTES) {
  const raw = await readRawBody(req, limit);
  if (raw.length === 0) return {};
  try {
    const parsed = JSON.parse(raw.toString('utf8'));
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      throw httpError(400, 'INVALID_JSON', '请求体必须是 JSON 对象');
    }
    return parsed;
  } catch (error) {
    if (error && error.status) throw error;
    throw httpError(400, 'INVALID_JSON', '请求体不是合法 JSON');
  }
}

function wsAccept(key) {
  return crypto.createHash('sha1').update(key + WS_GUID).digest('base64');
}

function encodeWsFrame(payload, opcode = 0x1) {
  const data = Buffer.isBuffer(payload) ? payload : Buffer.from(String(payload), 'utf8');
  const length = data.length;
  let header;
  if (length < 126) {
    header = Buffer.alloc(2);
    header[0] = 0x80 | opcode;
    header[1] = length;
  } else if (length < 65536) {
    header = Buffer.alloc(4);
    header[0] = 0x80 | opcode;
    header[1] = 126;
    header.writeUInt16BE(length, 2);
  } else {
    header = Buffer.alloc(10);
    header[0] = 0x80 | opcode;
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(length), 2);
  }
  return Buffer.concat([header, data]);
}

function createWsFrameParser(onFrame) {
  let buffer = Buffer.alloc(0);
  return (chunk) => {
    buffer = buffer.length === 0 ? Buffer.from(chunk) : Buffer.concat([buffer, chunk]);
    for (;;) {
      if (buffer.length < 2) return;
      const first = buffer[0];
      const second = buffer[1];
      const fin = (first & 0x80) !== 0;
      const opcode = first & 0x0f;
      const masked = (second & 0x80) !== 0;
      let length = second & 0x7f;
      let offset = 2;
      if (length === 126) {
        if (buffer.length < 4) return;
        length = buffer.readUInt16BE(2);
        offset = 4;
      } else if (length === 127) {
        if (buffer.length < 10) return;
        const high = buffer.readUInt32BE(2);
        const low = buffer.readUInt32BE(6);
        length = high * 2 ** 32 + low;
        offset = 10;
      }
      if (length > MAX_BODY_BYTES) {
        onFrame({ fin: true, opcode: 0x8, data: Buffer.alloc(0), oversized: true });
        buffer = Buffer.alloc(0);
        return;
      }
      let mask = null;
      if (masked) {
        if (buffer.length < offset + 4) return;
        mask = buffer.subarray(offset, offset + 4);
        offset += 4;
      }
      if (buffer.length < offset + length) return;
      const data = Buffer.from(buffer.subarray(offset, offset + length));
      if (mask) {
        for (let index = 0; index < data.length; index += 1) {
          data[index] ^= mask[index % 4];
        }
      }
      buffer = buffer.subarray(offset + length);
      onFrame({ fin, opcode, data, oversized: false });
    }
  };
}

function sendWsText(socket, payload) {
  if (!socket || socket.destroyed || !socket.writable) return false;
  try {
    socket.write(encodeWsFrame(JSON.stringify(payload), 0x1));
    return true;
  } catch {
    return false;
  }
}

function sendWsClose(socket, code = 1000) {
  if (!socket || socket.destroyed || !socket.writable) return;
  try {
    const body = Buffer.alloc(2);
    body.writeUInt16BE(code, 0);
    socket.write(encodeWsFrame(body, 0x8));
  } catch {
    // Socket already gone.
  }
}

function parseBearerToken(header) {
  if (typeof header !== 'string') return null;
  const match = /^Bearer\s+(.+)$/i.exec(header.trim());
  return match ? match[1].trim() : null;
}

async function pathExists(target) {
  try {
    await fsp.access(target);
    return true;
  } catch {
    return false;
  }
}

function normalizeOutput(text) {
  return String(text).replace(/\r\n/g, '\n').replace(/\r/g, '\n').trim();
}

function truncateTail(text, maxChars) {
  if (text.length <= maxChars) return text;
  return text.slice(text.length - maxChars);
}

class AcpStdioSession {
  constructor(command, args, cwd, env, onUpdate, onExit) {
    this.onUpdate = onUpdate;
    this.onExit = onExit;
    this.nextId = 1;
    this.pending = new Map();
    this.partial = Buffer.alloc(0);
    this.closed = false;
    this.child = spawn(command, args, {
      cwd, env, shell: false, windowsHide: true, detached: process.platform !== 'win32',
      stdio: ['pipe', 'pipe', 'pipe'],
    });
    this.child.stderr.resume();
    this.child.stdout.on('data', (chunk) => this.read(chunk));
    this.child.once('error', () => this.stop('ACP_AGENT_EXITED'));
    this.child.once('exit', () => this.stop('ACP_AGENT_EXITED'));
    this.child.stdin.on('error', () => this.stop('ACP_AGENT_EXITED'));
  }

  read(chunk) {
    if (this.closed) return;
    const input = Buffer.concat([this.partial, chunk]);
    let offset = 0;
    for (;;) {
      const end = input.indexOf(10, offset);
      if (end === -1) break;
      if (end - offset > ACP_MAX_LINE_BYTES) return this.stop('ACP_INVALID_REPLY');
      try {
        this.receive(JSON.parse(input.subarray(offset, end).toString('utf8')));
      } catch {
        return this.stop('ACP_INVALID_REPLY');
      }
      offset = end + 1;
    }
    if (input.length - offset > ACP_MAX_LINE_BYTES) return this.stop('ACP_INVALID_REPLY');
    this.partial = input.subarray(offset);
  }

  receive(message) {
    if (!message || message.jsonrpc !== '2.0') throw new Error('Invalid ACP message');
    if (typeof message.method === 'string' && message.id !== undefined) {
      const outcome = { outcome: { outcome: 'cancelled' } };
      const error = { code: -32601, message: 'Client capability unavailable' };
      this.send({
        id: message.id,
        ...(message.method === 'session/request_permission' ? { result: outcome } : { error }),
      });
    } else if (message.method === 'session/update') {
      this.onUpdate(message.params);
    } else if (message.id !== undefined) {
      const pending = this.pending.get(message.id);
      if (!pending) return;
      this.pending.delete(message.id);
      clearTimeout(pending.timer);
      if (message.error || !message.result || typeof message.result !== 'object' || Array.isArray(message.result)) {
        pending.reject(new Error(message.error?.code === -32000 ? 'ACP_AUTH_REQUIRED' : 'ACP_AGENT_ERROR'));
      } else {
        pending.resolve(message.result);
      }
    }
  }

  send(message) {
    if (this.closed) throw new Error('ACP_AGENT_EXITED');
    this.child.stdin.write(JSON.stringify({ jsonrpc: '2.0', ...message }) + '\n');
  }

  async request(method, params, timeoutMs) {
    if (this.closed) throw new Error('ACP_AGENT_EXITED');
    const id = this.nextId++;
    return await new Promise((resolve, reject) => {
      const timer = setTimeout(() => this.stop('ACP_TIMED_OUT'), timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      this.send({ id, method, params });
    });
  }

  stop(code = 'ACP_SESSION_CLOSED') {
    if (this.closed) return;
    this.closed = true;
    for (const pending of this.pending.values()) {
      clearTimeout(pending.timer);
      pending.reject(new Error(code));
    }
    this.pending.clear();
    this.child.stdin.destroy();
    if (this.child.pid) {
      try {
        if (process.platform === 'win32') this.child.kill();
        else process.kill(-this.child.pid, 'SIGKILL');
      } catch (error) {
        if (error.code !== 'ESRCH') this.child.kill();
      }
    }
    this.onExit(code);
  }
}

class MuseNodeServer {
  constructor(options = {}) {
    this.homeDir = path.resolve(options.homeDir || process.env.MUSE_NODE_HOME || os.homedir());
    this.dataDir = path.resolve(options.dataDir || path.join(this.homeDir, '.muse-node'));
    this.workspaceDir = path.resolve(options.workspaceDir || path.join(this.homeDir, 'muse-workspace'));
    this.outboxDir = path.join(this.dataDir, 'outbox');
    this.execRunsDir = path.join(this.dataDir, 'exec-runs');
    this.watchersDir = path.join(this.dataDir, 'watchers');
    this.browserProfilesDir = path.join(this.dataDir, 'browser-profiles');
    // A node that accepts same-UID agent code is not an isolation boundary for browser credentials.
    this.browserProfilesEnabled = options.browserProfilesEnabled ?? process.env.MUSE_NODE_BROWSER_PROFILES === '1';
    // Approved device fingerprints are shared by task browser and collaboration rooms; there is no second list.
    this.botLiveDeviceKeys = new Set((options.botLiveDeviceKeys ??
      (process.env.MUSE_NODE_BOT_LIVE_DEVICE_KEYS || '').split(','))
      .map((value) => value.trim()).filter((value) => /^[a-f0-9]{64}$/.test(value)));
    this.botLiveOrigins = new Set((options.botLiveOrigins ??
      (process.env.MUSE_NODE_BOT_LIVE_ORIGINS || '').split(','))
      .map((value) => botLiveOrigin(value.trim())).filter(Boolean));
    this.botLiveEpoch = crypto.randomUUID();
    this.botLiveLeases = new Map();
    this.toolsDir = path.join(this.dataDir, 'tools');
    this.venvDir = path.join(this.dataDir, 'venv');
    this.port = options.port ?? DEFAULT_PORT;
    this.bind = options.bind || '127.0.0.1';
    this.tlsEnabled = options.tls === true;
    this.certFile = options.certFile || path.join(this.dataDir, 'certs', 'cert.pem');
    this.keyFile = options.keyFile || path.join(this.dataDir, 'certs', 'key.pem');
    this.token = typeof options.token === 'string' && options.token.length > 0 ? options.token : null;
    this.packs = Array.isArray(options.packs) ? [...options.packs] : [];
    this.logger = options.logger || silentLogger();
    this.collaborationRoomsDir = path.join(this.dataDir, 'collaboration-rooms');
    this.collaborationRooms = null;
    this.browserIdleMs = options.browserIdleMs ?? DEFAULT_BROWSER_IDLE_MS;
    this.jobRetentionMs = options.jobRetentionMs ?? 5 * 60 * 1000;
    this.maxBodyBytes = options.maxBodyBytes ?? MAX_BODY_BYTES;

    this.httpServer = null;
    this.workspaceReal = this.workspaceDir;
    this.jobs = new Map();
    this.execAdmissions = new Map();
    this.execCancelFences = new Map();
    this.watcherTimers = new Map();
    this.watcherRunning = new Set();
    this.watcherConfigs = new Map();
    this.browserSessions = new Map();
    this.browserProfileQueue = Promise.resolve();
    this.browser = null;
    this.acpSessions = new Map();
    this.handoffWrites = 0;
    this.documentJobs = new Map();
    this.documentStates = new Map();
    this.playwrightModule = undefined;
    this.browserSweepTimer = null;
    this.stopped = false;
    this.cpuSample = null;
    this.pythonVersionCache = { value: '', at: 0 };
  }

  async init() {
    for (const dir of [this.dataDir, this.outboxDir, this.execRunsDir, this.watchersDir, this.toolsDir, this.collaborationRoomsDir, path.join(this.dataDir, 'bin'), path.join(this.dataDir, 'logs'), path.join(this.dataDir, 'certs'), this.workspaceDir]) {
      await fsp.mkdir(dir, { recursive: true, mode: 0o700 });
    }
    this.workspaceReal = await fsp.realpath(this.workspaceDir);
    await this.loadCollaborationRooms();
    if (!this.token) {
      const tokenFile = path.join(this.dataDir, 'auth.token');
      try {
        const saved = (await fsp.readFile(tokenFile, 'utf8')).trim();
        if (saved.length > 0) this.token = saved;
      } catch {
        // Generated below.
      }
      if (!this.token) {
        this.token = crypto.randomBytes(32).toString('hex');
        await fsp.writeFile(tokenFile, this.token, { mode: 0o600 });
      }
    }
    if (this.packs.length === 0) {
      try {
        const config = JSON.parse(await fsp.readFile(path.join(this.dataDir, 'node.json'), 'utf8'));
        if (Array.isArray(config.packs)) this.packs = config.packs.filter((item) => typeof item === 'string');
      } catch {
        // No node.json yet; core is the documented default.
      }
      if (this.packs.length === 0) this.packs = ['core'];
    }
    if (this.browserProfilesEnabled) {
      await fsp.mkdir(this.browserProfilesDir, { recursive: true, mode: 0o700 });
    } else {
      if (await pathExists(this.browserProfilesDir)) {
        throw new Error('A dedicated browser profile vault exists; use a separate node data directory for Agent execution');
      }
      await this.loadWatchers();
    }
    this.browserSweepTimer = setInterval(() => {
      this.sweepIdleBrowserSessions().catch((error) => this.logger.warn('browser sweep failed: ' + error.message));
      this.sweepBotLiveLeases().catch(() => this.logger.warn('Task browser cleanup requires reconciliation'));
    }, Math.min(30000, Math.max(1000, Math.floor(this.browserIdleMs / 2))));
    if (typeof this.browserSweepTimer.unref === 'function') this.browserSweepTimer.unref();
  }

  async loadCollaborationRooms() {
    try {
      const { CollaborationRoomStore } = await import('./collaboration-room.mjs');
      const store = new CollaborationRoomStore({ directory: this.collaborationRoomsDir, logger: this.logger });
      await store.init();
      this.collaborationRooms = store;
    } catch (error) {
      // Older bootstrap payloads ship only server.mjs; keep the rest of the node usable until the module is deployed.
      this.logger.warn('collaboration room module unavailable: ' + (error?.code || error?.message || 'unknown'));
      this.collaborationRooms = null;
    }
  }

  requireCollaborationRooms() {
    if (!this.collaborationRooms) throw httpError(501, 'COLLAB_UNAVAILABLE', '协作任务板模块尚未部署到这台电脑');
    return this.collaborationRooms;
  }

  isAuthorized(req) {
    const supplied = parseBearerToken(req.headers.authorization);
    if (!supplied || !this.token) return false;
    const left = Buffer.from(supplied);
    const right = Buffer.from(this.token);
    return left.length === right.length && crypto.timingSafeEqual(left, right);
  }

  async start(portOverride) {
    await this.init();
    if (portOverride && typeof portOverride === 'object') portOverride = portOverride.port ?? 0;
    if (this.bind !== '127.0.0.1' && !this.tlsEnabled) {
      throw new Error('non-loopback bind requires TLS (DIRECT_TLS mode)');
    }
    const handler = (req, res) => {
      this.handleRequest(req, res).catch((error) => {
        this.logger.error('request failed: ' + error.message);
        if (!res.headersSent) sendError(res, 500, 'INTERNAL_ERROR', '服务内部错误');
        else if (!res.writableEnded) res.end();
      });
    };

    if (this.tlsEnabled) {
      const options = {
        cert: await fsp.readFile(this.certFile),
        key: await fsp.readFile(this.keyFile),
        minVersion: 'TLSv1.2',
      };
      this.httpServer = https.createServer(options, handler);
    } else {
      this.httpServer = http.createServer(handler);
    }

    this.httpServer.on('upgrade', (req, socket, head) => {
      this.handleUpgrade(req, socket, head).catch((error) => {
        this.logger.warn('websocket upgrade failed: ' + error.message);
        try {
          socket.write('HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n');
        } catch {
          // Socket is already gone.
        }
        try {
          socket.destroy();
        } catch {
          // Socket is already gone.
        }
      });
    });

    const listenPort = portOverride ?? this.port;
    await new Promise((resolve, reject) => {
      const onError = (error) => {
        this.httpServer.off('listening', onListening);
        reject(error);
      };
      const onListening = () => {
        this.httpServer.off('error', onError);
        resolve();
      };
      this.httpServer.once('error', onError);
      this.httpServer.once('listening', onListening);
      this.httpServer.listen(listenPort, this.bind);
    });
    return this.address();
  }

  address() {
    const address = this.httpServer?.address();
    if (!address || typeof address === 'string') return { port: this.port, bind: this.bind };
    return { port: address.port, bind: address.address };
  }

  async stop() {
    this.stopped = true;
    if (this.browserSweepTimer) clearInterval(this.browserSweepTimer);
    for (const timer of this.watcherTimers.values()) clearInterval(timer);
    this.watcherTimers.clear();
    const execJobs = [...this.jobs.values()];
    for (const job of execJobs) {
      if (job.timer) clearTimeout(job.timer);
      if (job.retentionTimer) clearTimeout(job.retentionTimer);
      if (job.child && job.status === 'running') {
        this.signalExecJob(job, 'SIGKILL');
      }
      for (const socket of job.subscribers.keys()) {
        sendWsClose(socket);
        socket.destroy();
      }
    }
    await Promise.allSettled(execJobs.map((job) => job.done));
    this.jobs.clear();
    this.execCancelFences.clear();
    for (const job of this.documentJobs.values()) job.controller.abort();
    await Promise.allSettled([...this.documentJobs.values()].map((job) => job.done));
    for (const session of this.acpSessions.values()) this.closeAcpSession(session);
    this.acpSessions.clear();
    await Promise.allSettled([...this.botLiveLeases.values()].map((lease) => {
      clearTimeout(lease.expiry);
      return this.withBotLiveLease(lease, () => this.closeBotLiveBrowser(lease));
    }));
    await this.closeBrowser();
    for (const session of [...this.browserSessions.values()]) {
      await this.closeBrowserSession(session, 'server_stop').catch(() => {});
    }
    if (this.httpServer) {
      await new Promise((resolve) => {
        try {
          this.httpServer.close(() => resolve());
        } catch {
          resolve();
        }
        this.httpServer = null;
      });
    }
  }

  async handleRequest(req, res) {
    const method = req.method || 'GET';
    let url;
    try {
      url = new URL(req.url || '/', 'http://localhost');
    } catch {
      sendError(res, 400, 'BAD_REQUEST', '请求地址不合法');
      return;
    }

    if (method === 'GET' && url.pathname === '/ping') {
      sendJson(res, 200, { ok: true, service: 'muse-node', version: SERVER_VERSION, time: Date.now() });
      return;
    }
    if (!this.isAuthorized(req)) {
      sendError(res, 401, 'AUTH_REQUIRED', '缺少或错误的 Bearer Token');
      return;
    }

    try {
      if (method === 'GET' && url.pathname === '/health') {
        await this.handleHealth(req, res);
        return;
      }
      if (this.browserProfilesEnabled && !url.pathname.startsWith('/browser/')) {
        throw httpError(403, 'BROWSER_ONLY_NODE', '私密浏览器节点不运行 Agent 命令、文件工具或跟进脚本');
      }
      if (method === 'POST' && url.pathname === '/browser/task/v1') {
        await this.handleBotLiveBrowser(req, res);
        return;
      }
      const acp = ACP_ROUTE.exec(url.pathname);
      if (acp) {
        await this.handleAcp(req, res, method, acp);
        return;
      }
      if (method === 'POST' && url.pathname === '/exec') {
        await this.handleExecStart(req, res);
        return;
      }
      const execStatus = /^\/exec\/([^/]+)$/.exec(url.pathname);
      if (method === 'GET' && execStatus) {
        await this.handleExecStatus(res, decodeURIComponent(execStatus[1]));
        return;
      }
      const execCancel = /^\/exec\/([^/]+)\/cancel$/.exec(url.pathname);
      if (method === 'POST' && execCancel) {
        this.handleExecCancel(res, decodeURIComponent(execCancel[1]));
        return;
      }
      if (method === 'POST' && url.pathname === '/env/ensure') {
        await this.handleEnvEnsure(req, res);
        return;
      }
      if (url.pathname === '/files' && (method === 'GET' || method === 'PUT')) {
        await this.handleFiles(req, res, method);
        return;
      }
      const handoff = /^\/handoffs\/([a-f0-9]{64})$/.exec(url.pathname);
      if (handoff && (method === 'GET' || method === 'POST' || method === 'PUT')) {
        await this.handleHandoff(req, res, method, url, handoff[1]);
        return;
      }
      const materialSync = MATERIAL_SYNC_ROUTE.exec(url.pathname);
      if (materialSync) {
        await this.handleMaterialSync(req, res, method, url, materialSync);
        return;
      }
      if (url.pathname === '/collaboration/rooms' && method === 'GET') {
        const rooms = this.requireCollaborationRooms();
        sendJson(res, 200, { ok: true, ...(await rooms.listRooms()) });
        return;
      }
      if (url.pathname === '/collaboration/rooms' && method === 'POST') {
        const rooms = this.requireCollaborationRooms();
        const { actor, request } = await this.readCollaborationEnvelope(req);
        const result = await rooms.createRoom(actor, request);
        sendJson(res, 200, { ok: true, ...result });
        return;
      }
      const collaborationRoom = /^\/collaboration\/rooms\/([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})$/.exec(url.pathname);
      if (collaborationRoom && method === 'GET') {
        const rooms = this.requireCollaborationRooms();
        const after = url.searchParams.get('after');
        if (after !== null && !/^[0-9]{1,15}$/.test(after)) throw httpError(400, 'COLLAB_INVALID', '协作房间游标不合法');
        const result = await rooms.getRoom(collaborationRoom[1], after === null ? 0 : Number(after));
        sendJson(res, 200, { ok: true, ...result });
        return;
      }
      const collaborationOps = /^\/collaboration\/rooms\/([a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})\/ops$/.exec(url.pathname);
      if (collaborationOps && method === 'POST') {
        const rooms = this.requireCollaborationRooms();
        const { actor, request } = await this.readCollaborationEnvelope(req);
        const result = await rooms.applyOp(actor, collaborationOps[1], request);
        sendJson(res, 200, { ok: true, ...result });
        return;
      }
      const document = DOCUMENT_ROUTE.exec(url.pathname);
      if (document && (method === 'GET' || (!document[3] && ['POST', 'DELETE'].includes(method)))) {
        await this.handleHandoffDocument(res, method, document[1], document[2], Boolean(document[3]));
        return;
      }
      if (method === 'POST' && url.pathname === '/watchers/upsert') {
        await this.handleWatcherUpsert(req, res);
        return;
      }
      const watcherDelete = /^\/watchers\/([^/]+)$/.exec(url.pathname);
      if (method === 'DELETE' && watcherDelete) {
        await this.handleWatcherDelete(res, decodeURIComponent(watcherDelete[1]));
        return;
      }
      if (method === 'GET' && url.pathname === '/outbox') {
        await this.handleOutboxList(req, res, url);
        return;
      }
      if (method === 'POST' && url.pathname === '/outbox/ack') {
        await this.handleOutboxAck(req, res);
        return;
      }
      if (method === 'POST' && url.pathname === '/browser/start') {
        await this.handleBrowserStart(req, res);
        return;
      }
      if (method === 'POST' && url.pathname === '/browser/profiles/save') {
        await this.handleBrowserProfileSave(req, res);
        return;
      }
      if (method === 'POST' && url.pathname === '/browser/profiles/forget') {
        await this.handleBrowserProfileForget(req, res);
        return;
      }
      sendError(res, 404, 'NOT_FOUND', '接口不存在');
    } catch (error) {
      if (error && error.status) {
        sendError(res, error.status, error.code || 'BAD_REQUEST', error.message);
        return;
      }
      this.logger.error('handler failed: ' + (error?.stack || error?.message || String(error)));
      sendError(res, 500, 'INTERNAL_ERROR', '服务内部错误');
    }
  }

  async readCollaborationEnvelope(req) {
    const envelope = await readJsonBody(req, 64 * 1024);
    if (typeof envelope?.payload !== 'string' || envelope.payload.length > 48 * 1024) {
      throw httpError(400, 'COLLAB_PROTOCOL', '协作请求格式不合法');
    }
    let actor;
    let request;
    try {
      actor = materialSyncIdentity(envelope.key, envelope.signature, 'muse-collaboration-room-v1\n' + envelope.payload);
      request = JSON.parse(envelope.payload);
    } catch {
      throw httpError(403, 'COLLAB_ROOM_IDENTITY', '协作任务板需要已配对设备签名');
    }
    if (!this.botLiveDeviceKeys.has(actor)) {
      throw httpError(403, 'COLLAB_ROOM_IDENTITY', '该设备未获准使用协作任务板');
    }
    if (!request || typeof request !== 'object' || Array.isArray(request) || request.protocol !== COLLABORATION_ROOM_PROTOCOL) {
      throw httpError(400, 'COLLAB_PROTOCOL', '协作协议版本不受支持');
    }
    return { actor, request };
  }

  async handleHealth(req, res) {
    const [pythonVersion, diskFreeMb, outboxCount, packs, acpAvailable] = await Promise.all([
      this.resolvePythonVersion(),
      this.diskFreeMb(),
      this.countOutbox(),
      this.currentPacks(),
      this.browserProfilesEnabled ? false : pathExists(path.join(this.dataDir, 'acp-agent.json')),
    ]);
    let runningJobs = 0;
    for (const job of this.jobs.values()) {
      if (job.status === 'running') runningJobs += 1;
    }
    sendJson(res, 200, {
      ok: true,
      nodeVersion: process.version,
      pythonVersion,
      cpuPercent: this.cpuPercent(),
      memUsedMb: round1((os.totalmem() - os.freemem()) / 1048576),
      memTotalMb: Math.round(os.totalmem() / 1048576),
      diskFreeMb,
      packs,
      runningJobs,
      outboxCount,
      browserProfilesEnabled: this.browserProfilesEnabled,
      botLiveBrowserProtocol: this.botLiveSupported ? BOT_LIVE_PROTOCOL : 0,
      ...this.botLiveSupported && { botLiveBrowserEpoch: this.botLiveEpoch },
      acpAvailable,
    });
  }

  async currentPacks() {
    try {
      const config = JSON.parse(await fsp.readFile(path.join(this.dataDir, 'node.json'), 'utf8'));
      if (Array.isArray(config.packs)) {
        return config.packs.filter((item) => typeof item === 'string');
      }
    } catch {
      // Fall back to the in-memory pack list when node.json is absent or unreadable.
    }
    return this.packs;
  }

  cpuPercent() {
    const cpus = os.cpus();
    let idle = 0;
    let total = 0;
    for (const cpu of cpus) {
      const times = cpu.times;
      for (const value of Object.values(times)) total += value;
      idle += times.idle;
    }
    const previous = this.cpuSample;
    this.cpuSample = { idle, total };
    if (!previous) return 0;
    const totalDelta = total - previous.total;
    const idleDelta = idle - previous.idle;
    if (totalDelta <= 0) return 0;
    return round1(Math.max(0, Math.min(100, (1 - idleDelta / totalDelta) * 100)));
  }

  async diskFreeMb() {
    try {
      const stats = await fsp.statfs(this.workspaceReal);
      return Math.floor((Number(stats.bavail) * Number(stats.bsize)) / 1048576);
    } catch {
      return 0;
    }
  }

  async countOutbox() {
    try {
      const entries = await fsp.readdir(this.outboxDir);
      return entries.filter((name) => name.endsWith('.json')).length;
    } catch {
      return 0;
    }
  }

  pythonCandidates() {
    const candidates = [];
    if (process.platform === 'win32') {
      candidates.push(path.join(this.venvDir, 'Scripts', 'python.exe'));
      candidates.push('python');
      candidates.push('python3');
    } else {
      candidates.push(path.join(this.venvDir, 'bin', 'python'));
      candidates.push('python3');
      candidates.push('python');
    }
    return candidates;
  }

  async resolvePythonVersion() {
    const now = Date.now();
    if (now - this.pythonVersionCache.at < 60000) return this.pythonVersionCache.value;
    let value = '';
    for (const candidate of this.pythonCandidates()) {
      if (candidate.includes(path.sep) && !(await pathExists(candidate))) continue;
      const result = await new Promise((resolve) => {
        let child;
        try {
          child = spawn(candidate, ['--version'], { windowsHide: true });
        } catch {
          resolve(null);
          return;
        }
        let output = '';
        child.stdout?.on('data', (chunk) => { output += chunk.toString('utf8'); });
        child.stderr?.on('data', (chunk) => { output += chunk.toString('utf8'); });
        child.on('error', () => resolve(null));
        child.on('close', (code) => resolve(code === 0 ? output.trim() : null));
      });
      if (result) {
        const match = /(\d+\.\d+(?:\.\d+)?)/.exec(result);
        value = match ? match[1] : result;
        break;
      }
    }
    this.pythonVersionCache = { value, at: now };
    return value;
  }

  buildChildEnvironment() {
    const env = { ...process.env, HOME: this.homeDir, MUSE_NODE: '1', MUSE_WORKSPACE: this.workspaceReal };
    const pathKey = Object.keys(env).find((key) => key.toUpperCase() === 'PATH');
    const inheritedPath = pathKey ? env[pathKey] : '';
    if (pathKey && pathKey !== 'PATH') delete env[pathKey];
    env.PATH = [
      path.join(this.dataDir, 'runtime', 'current', 'bin'),
      path.join(this.venvDir, 'bin'),
      path.join(this.toolsDir, 'node_modules', '.bin'),
      inheritedPath,
    ].filter(Boolean).join(path.delimiter);
    return env;
  }

  workspaceCandidate(requested) {
    if (typeof requested !== 'string' || requested.length === 0) {
      throw httpError(400, 'INVALID_PATH', 'path 参数不能为空');
    }
    if (requested.includes('\0')) {
      throw httpError(400, 'INVALID_PATH', 'path 参数包含非法字符');
    }
    const expanded = expandHome(requested, this.homeDir);
    let candidate;
    if (path.isAbsolute(expanded)) candidate = path.resolve(expanded);
    else candidate = path.resolve(this.workspaceReal, expanded);
    if (!isInside(this.workspaceReal, candidate)) {
      throw httpError(403, 'PATH_OUT_OF_WORKSPACE', '路径超出工作区范围');
    }
    return candidate;
  }

  async resolveWorkspacePath(requested, options = {}) {
    const candidate = this.workspaceCandidate(requested);
    let probe = candidate;
    const missingParts = [];
    while (!(await pathExists(probe))) {
      const parent = path.dirname(probe);
      if (parent === probe) break;
      missingParts.unshift(path.basename(probe));
      probe = parent;
    }
    let realProbe;
    try {
      realProbe = await fsp.realpath(probe);
    } catch {
      throw httpError(400, 'INVALID_PATH', '路径无法解析');
    }
    if (!isInside(this.workspaceReal, realProbe)) {
      throw httpError(403, 'PATH_OUT_OF_WORKSPACE', '路径超出工作区范围');
    }
    const resolved = path.join(realProbe, ...missingParts);
    if (!isInside(this.workspaceReal, resolved)) {
      throw httpError(403, 'PATH_OUT_OF_WORKSPACE', '路径超出工作区范围');
    }
    if (options.mustExist) {
      let stats;
      try {
        stats = await fsp.stat(resolved);
      } catch {
        throw httpError(404, 'FILE_NOT_FOUND', '文件不存在');
      }
      if (options.expectFile && !stats.isFile()) throw httpError(400, 'NOT_A_FILE', '目标不是文件');
      if (options.expectDirectory && !stats.isDirectory()) throw httpError(400, 'NOT_A_DIRECTORY', '目标不是目录');
    }
    return resolved;
  }

  async handleFiles(req, res, method) {
    const url = new URL(req.url || '/', 'http://localhost');
    const requested = url.searchParams.get('path');
    if (method === 'GET') {
      const data = await this.withWorkspaceParent(requested, false, (target, parent, directory) =>
        this.readWorkspaceFile(target, parent, directory));
      const extension = path.extname(requested).toLowerCase();
      res.writeHead(200, {
        'content-type': CONTENT_TYPES.get(extension) || 'application/octet-stream',
        'content-length': String(data.length),
        'cache-control': 'no-store',
        'x-muse-path': encodeURIComponent(requested),
      });
      res.end(data);
      return;
    }

    const body = await readRawBody(req, MAX_FILE_BYTES);
    await this.withWorkspaceParent(requested, true, (target, parent, directory) =>
      this.writeWorkspaceFile(target, parent, directory, body));
    sendJson(res, 200, { ok: true, path: requested, bytes: body.length });
  }

  async withWorkspaceParent(requested, create, operate) {
    const candidate = this.workspaceCandidate(requested);
    if (candidate === this.workspaceReal) throw httpError(400, 'NOT_A_FILE', '目标不是文件');
    if (process.platform !== 'linux') throw httpError(501, 'FILE_ACCESS_UNAVAILABLE', '当前系统不支持安全的工作区文件操作');
    const segments = path.relative(this.workspaceReal, candidate).split(path.sep);
    const name = segments.pop();
    const handles = [];
    try {
      let parent = await fsp.open(this.workspaceReal, WORKSPACE_DIRECTORY_FLAGS);
      handles.push(parent);
      if (await fsp.realpath(this.fdPath(parent)) !== this.workspaceReal) {
        throw httpError(403, 'PATH_OUT_OF_WORKSPACE', '工作区位置已变化');
      }
      for (const segment of segments) {
        const entry = this.fdPath(parent) + '/' + segment;
        try {
          parent = await fsp.open(entry, WORKSPACE_DIRECTORY_FLAGS);
        } catch (error) {
          if (error.code !== 'ENOENT' || !create) throw error;
          await fsp.mkdir(entry, { mode: 0o700 }).catch((failure) => {
            if (failure.code !== 'EEXIST') throw failure;
          });
          parent = await fsp.open(entry, WORKSPACE_DIRECTORY_FLAGS);
        }
        handles.push(parent);
        await this.assertWorkspaceHandle(parent);
      }
      const directory = path.dirname(candidate);
      await this.assertWorkspaceDirectory(parent, directory);
      return await operate(this.fdPath(parent) + '/' + name, parent, directory);
    } catch (error) {
      if (error.code === 'ENOENT') throw httpError(404, 'FILE_NOT_FOUND', '文件不存在或已移动');
      if (error.code === 'ELOOP' || error.code === 'ENOTDIR') {
        throw httpError(403, 'PATH_OUT_OF_WORKSPACE', '工作区路径包含链接或目录已变化');
      }
      throw error;
    } finally {
      await Promise.all(handles.map((handle) => handle.close()));
    }
  }

  fdPath(handle) {
    return '/proc/self/fd/' + handle.fd;
  }

  async assertWorkspaceHandle(handle) {
    const real = await fsp.realpath(this.fdPath(handle));
    if (!isInside(this.workspaceReal, real)) throw httpError(403, 'PATH_OUT_OF_WORKSPACE', '路径超出工作区范围');
    return real;
  }

  async assertWorkspaceFileParent(file, parent) {
    const real = await this.assertWorkspaceHandle(file);
    const [namedParent, openedParent] = await Promise.all([
      fsp.stat(path.dirname(real), { bigint: true }),
      parent.stat({ bigint: true }),
    ]);
    if (namedParent.dev !== openedParent.dev || namedParent.ino !== openedParent.ino) {
      throw httpError(409, 'FILE_CHANGED', '文件所在的目录已变化，请重试');
    }
  }

  async assertWorkspaceDirectory(parent, directory) {
    if (await this.assertWorkspaceHandle(parent) !== directory) {
      throw httpError(409, 'FILE_CHANGED', '工作区目录已移动，请重试');
    }
    const [named, opened] = await Promise.all([fsp.stat(directory, { bigint: true }), parent.stat({ bigint: true })]);
    if (named.dev !== opened.dev || named.ino !== opened.ino) {
      throw httpError(409, 'FILE_CHANGED', '工作区目录已变化，请重试');
    }
  }

  async readWorkspaceFile(target, parent, directory) {
    await this.assertWorkspaceDirectory(parent, directory);
    const file = await fsp.open(target, fs.constants.O_RDONLY | fs.constants.O_NOFOLLOW | fs.constants.O_NONBLOCK);
    try {
      const stats = await file.stat();
      if (!stats.isFile()) throw httpError(400, 'NOT_A_FILE', '目标不是文件');
      if (stats.nlink !== 1) throw httpError(403, 'PATH_OUT_OF_WORKSPACE', '无法读取硬链接文件');
      await this.assertWorkspaceFileParent(file, parent);
      if (stats.size > MAX_FILE_BYTES) throw httpError(413, 'FILE_TOO_LARGE', '文件超过 10MB 限制');
      const parts = [];
      let length = 0;
      while (true) {
        const chunk = Buffer.allocUnsafe(Math.min(64 * 1024, MAX_FILE_BYTES + 1 - length));
        const { bytesRead } = await file.read(chunk, 0, chunk.length, null);
        if (bytesRead === 0) {
          await this.assertWorkspaceDirectory(parent, directory);
          return Buffer.concat(parts, length);
        }
        length += bytesRead;
        if (length > MAX_FILE_BYTES) throw httpError(413, 'FILE_TOO_LARGE', '文件超过 10MB 限制');
        parts.push(chunk.subarray(0, bytesRead));
      }
    } finally {
      await file.close();
    }
  }

  async writeWorkspaceFile(target, parent, directory, body) {
    await this.assertWorkspaceDirectory(parent, directory);
    const existing = await fsp.lstat(target).catch((error) => {
      if (error.code === 'ENOENT') return null;
      throw error;
    });
    if (existing?.isSymbolicLink()) throw httpError(403, 'PATH_OUT_OF_WORKSPACE', '目标是符号链接');
    if (existing && !existing.isFile()) throw httpError(400, 'NOT_A_FILE', '目标不是文件');
    const temporary = this.fdPath(parent) + '/.muse-tmp-' + crypto.randomUUID();
    const file = await fsp.open(temporary, 'wx', 0o600);
    try {
      await this.assertWorkspaceFileParent(file, parent);
      await file.writeFile(body);
      const [opened, named] = await Promise.all([file.stat({ bigint: true }), fsp.lstat(temporary, { bigint: true })]);
      if (opened.dev !== named.dev || opened.ino !== named.ino) {
        throw httpError(409, 'FILE_CHANGED', '暂存文件已变化，请重试');
      }
      await this.assertWorkspaceFileParent(file, parent);
      await this.assertWorkspaceDirectory(parent, directory);
      await fsp.rename(temporary, target);
    } finally {
      await file.close();
      await fsp.rm(temporary, { force: true });
    }
  }

  async handleHandoff(req, res, method, url, deliveryId) {
    const inbox = await this.resolveWorkspacePath('muse-inbox');
    const target = path.join(inbox, deliveryId);
    if (method === 'GET') {
      const receipt = await this.readHandoff(target, deliveryId);
      if (!receipt) throw httpError(404, 'HANDOFF_NOT_FOUND', '未找到这次交付');
      sendJson(res, 200, receipt);
      return;
    }

    const permissionFile = path.join(this.dataDir, 'accept-handoffs');
    if (!await pathExists(permissionFile)) {
      throw httpError(403, 'HANDOFF_REFUSED', '电脑未启用材料接收');
    }
    if (method === 'POST') {
      sendJson(res, 200, { deliveryId, ready: true, maxBytes: MAX_HANDOFF_BYTES });
      return;
    }
    const title = url.searchParams.get('title');
    const sha256 = url.searchParams.get('sha256');
    if (!title || !/^[^\u0000-\u001f\u007f<>:"/\\|?*]{1,120}$/u.test(title) || Buffer.byteLength(title) > 220 ||
        /[. ]$/.test(title) || !/^[a-f0-9]{64}$/.test(sha256 || '')) {
      throw httpError(400, 'INVALID_HANDOFF', '材料名称或校验值不合法');
    }
    const declared = req.headers['content-length'] === undefined ? null : Number(req.headers['content-length']);
    if (declared !== null && (!Number.isSafeInteger(declared) || declared > MAX_HANDOFF_BYTES)) {
      throw httpError(413, 'HANDOFF_TOO_LARGE', '材料超过电脑接收限额');
    }
    if (declared === 0) throw httpError(400, 'HANDOFF_INTEGRITY', '材料校验失败');
    const large = declared === null || declared > MAX_FILE_BYTES;
    if (large && this.handoffWrites >= MAX_HANDOFF_WRITES) {
      throw httpError(429, 'HANDOFF_BUSY', '电脑正在接收其他材料');
    }
    if (large) this.handoffWrites++;
    let receipt;
    try {
      await fsp.mkdir(inbox, { recursive: true, mode: 0o700 });
      const staging = await fsp.mkdtemp(path.join(inbox, '.incoming-'));
      try {
        const fileName = 'original-' + title;
        const bytes = await this.receiveHandoffFile(req, path.join(staging, fileName), declared, sha256);
        receipt = {
          deliveryId, fileName, sha256, bytes,
          path: 'muse-inbox/' + deliveryId + '/' + fileName,
        };
        const verifyExisting = async () => {
          const existing = await this.readHandoff(target, deliveryId);
          if (!existing) return false;
          if (existing.sha256 !== sha256 || existing.fileName !== fileName || existing.bytes !== bytes) {
            throw httpError(409, 'HANDOFF_CONFLICT', '交付编号已用于其他材料');
          }
          return true;
        };
        await fsp.writeFile(path.join(staging, 'receipt.json'), JSON.stringify(receipt), { mode: 0o600 });
        if (!await pathExists(permissionFile)) {
          throw httpError(403, 'HANDOFF_REFUSED', '电脑已关闭材料接收');
        }
        if (res.destroyed) return;
        if (!await verifyExisting()) {
          if (!await pathExists(permissionFile)) {
            throw httpError(403, 'HANDOFF_REFUSED', '电脑已关闭材料接收');
          }
          if (res.destroyed) return;
          try {
            await fsp.rename(staging, target);
          } catch (error) {
            if (!await verifyExisting()) throw error;
          }
        }
      } finally {
        await fsp.rm(staging, { recursive: true, force: true });
      }
    } finally {
      if (large) this.handoffWrites--;
    }
    if (!res.destroyed) sendJson(res, 200, receipt);
  }

  async receiveHandoffFile(req, destination, declared, sha256) {
    const file = await fsp.open(destination, 'wx', 0o600);
    const digest = crypto.createHash('sha256');
    let bytes = 0;
    try {
      for await (const chunk of req.iterator({ destroyOnReturn: false })) {
        bytes += chunk.length;
        if (bytes > MAX_HANDOFF_BYTES) throw httpError(413, 'HANDOFF_TOO_LARGE', '材料超过电脑接收限额');
        await file.writeFile(chunk);
        digest.update(chunk);
      }
      if (bytes === 0 || (declared !== null && bytes !== declared) || digest.digest('hex') !== sha256) {
        throw httpError(400, 'HANDOFF_INTEGRITY', '材料校验失败');
      }
      return bytes;
    } finally {
      await file.close();
    }
  }

  async handleMaterialSync(req, res, method, url, route) {
    const [, recipient, digest, ack] = route;
    const permission = path.join(this.dataDir, 'accept-material-sync');
    if (!await pathExists(permission)) throw httpError(403, 'MATERIAL_SYNC_DISABLED', '电脑未启用成果包同步');
    const root = path.join(this.dataDir, 'material-sync');
    const mailbox = path.join(root, recipient);
    for (const dir of [root, mailbox]) {
      const state = await fsp.lstat(dir).catch((error) => {
        if (error.code === 'ENOENT') return null;
        throw error;
      });
      if (state && !state.isDirectory()) throw httpError(409, 'MATERIAL_SYNC_CONFLICT', '成果包位置已被占用');
    }
    if (!digest && method === 'GET') {
      await this.listMaterialSync(res, mailbox, recipient, url.searchParams.get('after'));
      return;
    }
    if (!digest) throw httpError(405, 'MATERIAL_SYNC_METHOD', '成果包操作不支持该请求方式');
    const target = path.join(mailbox, digest);
    if (ack && method === 'POST') {
      const signer = materialSyncIdentity(req.headers['x-muse-material-key'], req.headers['x-muse-material-signature'],
        `muse-material-sync-ack-v1\n${recipient}\n${digest}`);
      if (signer !== recipient) throw httpError(403, 'MATERIAL_SYNC_RECIPIENT', '签收设备与收件设备不一致');
      if (!await this.readMaterialSync(target, recipient, digest)) throw httpError(404, 'MATERIAL_SYNC_NOT_FOUND', '未找到成果包');
      try {
        await fsp.writeFile(path.join(target, 'received'), '', { flag: 'wx', mode: 0o600 });
      } catch (error) {
        if (error.code !== 'EEXIST') throw error;
      }
      sendJson(res, 200, { recipient, sha256: digest, received: true });
      return;
    }
    if (!ack && method === 'GET') {
      const receipt = await this.readMaterialSync(target, recipient, digest);
      if (!receipt) throw httpError(404, 'MATERIAL_SYNC_NOT_FOUND', '未找到成果包');
      const file = path.join(target, 'package.muse-material');
      if (await sha256File(file, receipt.bytes) !== digest) throw httpError(409, 'MATERIAL_SYNC_CONFLICT', '已保存的成果包校验失败');
      res.writeHead(200, { 'content-type': MATERIAL_SYNC_MIME, 'content-length': receipt.bytes, 'cache-control': 'no-store' });
      try {
        await pipeline(fs.createReadStream(file, { end: receipt.bytes - 1 }), res);
      } catch (error) {
        if (!res.destroyed) this.logger.warn('material sync download interrupted: ' + error.code);
      }
      return;
    }
    if (!ack && method === 'PUT') {
      await this.saveMaterialSync(req, res, mailbox, target, permission, recipient, digest);
      return;
    }
    throw httpError(405, 'MATERIAL_SYNC_METHOD', '成果包操作不支持该请求方式');
  }

  async listMaterialSync(res, mailbox, recipient, cursor) {
    if (cursor !== null && !/^[a-f0-9]{64}$/.test(cursor)) throw httpError(400, 'MATERIAL_SYNC_CURSOR', '成果包游标不合法');
    const names = (await fsp.readdir(mailbox).catch((error) => {
      if (error.code === 'ENOENT') return [];
      throw error;
    })).filter(name => /^[a-f0-9]{64}$/.test(name) && (cursor === null || name > cursor)).sort();
    const deliveries = [];
    const candidates = names.slice(0, MATERIAL_SYNC_PAGE_SIZE);
    for (const digest of candidates) {
      const target = path.join(mailbox, digest);
      try {
        const receipt = await this.readMaterialSync(target, recipient, digest);
        if (receipt && !await pathExists(path.join(target, 'received'))) deliveries.push(receipt);
      } catch (error) {
        if (error?.code !== 'MATERIAL_SYNC_CONFLICT') throw error;
        this.logger.warn('A corrupt material sync entry was skipped');
      }
    }
    sendJson(res, 200, { recipient, deliveries, next: names.length > candidates.length ? candidates.at(-1) : null });
  }

  async saveMaterialSync(req, res, mailbox, target, permission, recipient, digest) {
    const declared = req.headers['x-muse-material-bytes'];
    const bytes = Number(declared);
    if (typeof declared !== 'string' || !/^[1-9][0-9]*$/.test(declared) || !Number.isSafeInteger(bytes) || bytes > MAX_MATERIAL_SYNC_BYTES) {
      throw httpError(413, 'MATERIAL_SYNC_SIZE', '成果包超过电脑接收限额或缺少大小');
    }
    if (req.headers['content-type'] !== MATERIAL_SYNC_MIME ||
        (req.headers['content-length'] !== undefined && req.headers['content-length'] !== declared)) {
      throw httpError(400, 'MATERIAL_SYNC_INTEGRITY', '成果包请求类型或大小不一致');
    }
    const publicKey = req.headers['x-muse-material-key'];
    const signature = req.headers['x-muse-material-signature'];
    const sender = materialSyncIdentity(publicKey, signature, `muse-material-sync-v1\n${recipient}\n${digest}\n${bytes}`);
    if (sender === recipient) throw httpError(400, 'MATERIAL_SYNC_RECIPIENT', '发送设备和收件设备必须不同');
    const receipt = { recipient, sender, sha256: digest, bytes };
    const verifyExisting = async () => {
      const existing = await this.readMaterialSync(target, recipient, digest);
      if (!existing) return false;
      if (existing.sender !== sender || existing.bytes !== bytes ||
          await sha256File(path.join(target, 'package.muse-material'), bytes) !== digest) {
        throw httpError(409, 'MATERIAL_SYNC_CONFLICT', '已保存的成果包来源或内容不一致');
      }
      return true;
    };
    if (this.handoffWrites >= MAX_HANDOFF_WRITES) throw httpError(429, 'HANDOFF_BUSY', '电脑正在接收其他材料');
    this.handoffWrites++;
    try {
      await fsp.mkdir(mailbox, { recursive: true, mode: 0o700 });
      const staging = await fsp.mkdtemp(path.join(mailbox, '.incoming-'));
      try {
        await this.receiveHandoffFile(req, path.join(staging, 'package.muse-material'), bytes, digest);
        await fsp.writeFile(path.join(staging, 'receipt.json'), JSON.stringify({ ...receipt, publicKey, signature }), { mode: 0o600 });
        const alreadySaved = await verifyExisting();
        if (!await pathExists(permission)) throw httpError(403, 'MATERIAL_SYNC_DISABLED', '电脑已关闭成果包同步');
        if (res.destroyed) return;
        if (!alreadySaved) {
          try {
            await fsp.rename(staging, target);
          } catch (error) {
            if (!await verifyExisting()) throw error;
          }
        }
      } finally {
        await fsp.rm(staging, { recursive: true, force: true });
      }
    } finally {
      this.handoffWrites--;
    }
    if (!res.destroyed) sendJson(res, 200, receipt);
  }

  async readMaterialSync(target, recipient, digest) {
    let entry;
    try {
      entry = await fsp.lstat(target);
    } catch (error) {
      if (error.code === 'ENOENT') return null;
      throw error;
    }
    try {
      if (!entry.isDirectory()) throw new Error('invalid material directory');
      const metadata = path.join(target, 'receipt.json');
      const archive = path.join(target, 'package.muse-material');
      const [receiptStat, archiveStat] = await Promise.all([fsp.lstat(metadata), fsp.lstat(archive)]);
      if (!receiptStat.isFile() || receiptStat.size > 1024 || !archiveStat.isFile()) throw new Error('invalid material files');
      const { recipient: storedRecipient, sender, sha256, bytes, publicKey, signature } = JSON.parse(await fsp.readFile(metadata, 'utf8'));
      if (storedRecipient !== recipient || sha256 !== digest || !Number.isSafeInteger(bytes) || bytes < 1 ||
          bytes > MAX_MATERIAL_SYNC_BYTES || bytes !== archiveStat.size ||
          sender !== materialSyncIdentity(publicKey, signature, `muse-material-sync-v1\n${recipient}\n${digest}\n${bytes}`)) {
        throw new Error('invalid material receipt');
      }
      return { recipient, sender, sha256, bytes };
    } catch {
      // A damaged receipt must never be returned as a verified delivery.
      throw httpError(409, 'MATERIAL_SYNC_CONFLICT', '已保存的成果包已更改或不完整');
    }
  }

  async readHandoff(target, deliveryId) {
    let stat;
    try {
      stat = await fsp.lstat(target);
    } catch (error) {
      if (error.code === 'ENOENT') return null;
      throw error;
    }
    if (!stat.isDirectory()) throw httpError(409, 'HANDOFF_CONFLICT', '交付位置已被占用');
    try {
      const metadata = path.join(target, 'receipt.json');
      const receiptStat = await fsp.lstat(metadata);
      if (!receiptStat.isFile() || receiptStat.size > 2048) throw new Error('invalid receipt file');
      const receipt = JSON.parse(await fsp.readFile(metadata, 'utf8'));
      if (receipt.deliveryId !== deliveryId ||
          typeof receipt.fileName !== 'string' || !/^original-[^\u0000-\u001f\u007f<>:"/\\|?*]{1,120}$/u.test(receipt.fileName) ||
          receipt.path !== 'muse-inbox/' + deliveryId + '/' + receipt.fileName ||
          !Number.isSafeInteger(receipt.bytes) || receipt.bytes < 1 || receipt.bytes > MAX_HANDOFF_BYTES) {
        throw new Error('invalid receipt');
      }
      const original = path.join(target, receipt.fileName);
      const originalStat = await fsp.lstat(original);
      if (!originalStat.isFile() || originalStat.size !== receipt.bytes) throw new Error('material differs');
      if (await sha256File(original, receipt.bytes) !== receipt.sha256 || (await fsp.lstat(original)).size !== receipt.bytes) {
        throw new Error('material differs');
      }
      return receipt;
    } catch (error) {
      this.logger.warn('handoff verification failed: ' + error.message);
      throw httpError(409, 'HANDOFF_CONFLICT', '电脑上的材料已更改或不完整');
    }
  }

  async handleHandoffDocument(res, method, deliveryId, operation, download) {
    const kind = DOCUMENT_RESULTS[operation];
    const key = deliveryId + ':' + operation;
    const active = this.documentJobs.get(key);
    const base = { deliveryId, operation };
    if (active && !download) {
      if (method === 'DELETE' && !active.publishing) active.controller.abort();
      sendJson(res, 200, { ...base, status: active.controller.signal.aborted ? 'CANCELLING' : 'RUNNING' });
      return;
    }
    const inbox = await this.resolveWorkspacePath('muse-inbox');
    const handoff = path.join(inbox, deliveryId);
    const resultDir = path.join(handoff, 'document-' + operation);
    const result = await this.readHandoffDocument(resultDir, kind);
    if (result) {
      const receipt = await this.readHandoff(handoff, deliveryId);
      if (!receipt || receipt.sha256 !== result.sourceSha256) {
        throw httpError(409, 'DOC_SOURCE_CHANGED', '原件已更改，处理结果不可用');
      }
      if (download) {
        const target = path.join(resultDir, kind.name);
        if (await sha256File(target, result.bytes) !== result.sha256) {
          throw httpError(409, 'DOC_RESULT_CHANGED', '电脑上的处理结果已更改');
        }
        res.writeHead(200, {
          'content-type': kind.contentType,
          'content-length': result.bytes,
          'cache-control': 'no-store',
        });
        await pipeline(fs.createReadStream(target, { end: result.bytes - 1 }), res).catch((error) => {
          this.logger.warn('document download stopped: ' + (error.code || 'stream_error'));
        });
      } else {
        sendJson(res, 200, { ...base, status: 'READY', result });
      }
      return;
    }
    if (download) throw httpError(404, 'DOC_NO_RESULT', '还没有处理结果');
    if (method !== 'POST') {
      const latest = this.documentJobs.get(key);
      if (latest && method === 'DELETE' && !latest.publishing) latest.controller.abort();
      const state = latest
        ? { status: latest.controller.signal.aborted ? 'CANCELLING' : 'RUNNING' }
        : this.documentStates.get(key) || { status: 'IDLE' };
      sendJson(res, 200, { ...base, ...state });
      return;
    }
    if (!await pathExists(path.join(this.dataDir, 'accept-handoffs'))) {
      throw httpError(403, 'HANDOFF_REFUSED', '电脑未启用材料接收');
    }
    const receipt = await this.readHandoff(handoff, deliveryId);
    if (!receipt) throw httpError(404, 'HANDOFF_NOT_FOUND', '未找到这次交付');
    const extension = path.extname(receipt.fileName).toLowerCase();
    if (operation === 'index' ? !['.docx', '.xlsx'].includes(extension) : extension !== '.pdf') {
      throw httpError(400, 'DOC_UNSUPPORTED', '此格式不支持所选处理');
    }
    if (this.documentJobs.has(key)) {
      sendJson(res, 200, { ...base, status: 'RUNNING' });
      return;
    }
    if (this.stopped || this.documentJobs.size >= MAX_DOCUMENT_JOBS) {
      throw httpError(429, 'DOC_BUSY', '电脑正在处理其他文档');
    }
    this.documentStates.delete(key);
    const job = { controller: new AbortController(), publishing: false, done: null };
    this.documentJobs.set(key, job);
    job.done = this.processHandoffDocument(job, operation, kind, handoff, receipt, extension, resultDir)
      .catch((error) => {
        const state = job.controller.signal.aborted
          ? { status: 'CANCELLED' }
          : { status: 'FAILED', code: error.code?.startsWith('DOC_') ? error.code : 'DOC_FAILED' };
        if (this.documentStates.size >= MAX_DOCUMENT_STATES) this.documentStates.delete(this.documentStates.keys().next().value);
        this.documentStates.set(key, state);
      })
      .finally(() => this.documentJobs.delete(key));
    sendJson(res, 202, { ...base, status: 'RUNNING' });
  }

  async readHandoffDocument(directory, kind) {
    let info;
    try {
      info = await fsp.lstat(directory);
    } catch (error) {
      if (error.code === 'ENOENT') return null;
      throw error;
    }
    try {
      if (!info.isDirectory()) throw new Error('invalid result folder');
      const manifest = path.join(directory, 'receipt.json');
      const receipt = await fsp.lstat(manifest);
      if (!receipt.isFile() || receipt.size > 1024) throw new Error('invalid result receipt');
      const result = JSON.parse(await fsp.readFile(manifest, 'utf8'));
      const file = await fsp.lstat(path.join(directory, kind.name));
      if (!file.isFile() || result.name !== kind.name || result.bytes !== file.size ||
          result.bytes <= 0 || result.bytes > kind.maxBytes || !/^[a-f0-9]{64}$/.test(result.sha256 || '') ||
          !/^[a-f0-9]{64}$/.test(result.sourceSha256 || '')) throw new Error('invalid result file');
      return { name: kind.name, bytes: result.bytes, sha256: result.sha256, sourceSha256: result.sourceSha256 };
    } catch {
      throw httpError(409, 'DOC_RESULT_CHANGED', '电脑上的处理结果已更改');
    }
  }

  async processHandoffDocument(job, operation, kind, handoff, receipt, extension, destination) {
    const signal = job.controller.signal;
    const staging = await fsp.mkdtemp(path.join(handoff, '.document-'));
    try {
      const source = path.join(staging, 'input' + extension);
      const original = path.join(handoff, receipt.fileName);
      // Keep the converter's input fixed even when another program edits the received copy.
      await pipeline(
        fs.createReadStream(original, { end: receipt.bytes - 1 }),
        fs.createWriteStream(source, { flags: 'wx', mode: 0o600 }),
        { signal },
      );
      if ((await fsp.stat(source)).size !== receipt.bytes || (await fsp.lstat(original)).size !== receipt.bytes ||
          await sha256File(source, receipt.bytes) !== receipt.sha256) {
        throw httpError(409, 'DOC_SOURCE_CHANGED', '原件已更改');
      }
      const target = path.join(staging, kind.name);
      const options = { cwd: staging, timeoutMs: DOCUMENT_TIMEOUT_MS, signal, outputLimit: 4096 };
      const result = operation === 'index'
        ? await this.runDocumentIndex(source, target, options)
        : await this.runCommandCapture('qpdf', ['--object-streams=generate', '--recompress-flate', '--compression-level=9', source, target], options);
      signal.throwIfAborted();
      if (result.code === 127) throw httpError(503, 'DOC_TOOL_MISSING', '电脑缺少文档处理工具');
      if (operation === 'index' && result.code === 3) throw httpError(413, 'DOC_INPUT_LIMIT', '原件内容超过索引限额');
      if (result.code !== 0) throw httpError(422, result.timedOut ? 'DOC_TIMEOUT' : 'DOC_FAILED', '电脑未能处理此文档');
      const output = await fsp.lstat(target);
      if (!output.isFile() || output.size <= 0 || output.size > kind.maxBytes) {
        throw httpError(413, 'DOC_OUTPUT_LIMIT', '处理结果超过限额');
      }
      if (operation === 'compress' && output.size >= receipt.bytes) {
        throw httpError(422, 'DOC_NO_GAIN', '无损压缩后体积未减小');
      }
      await fsp.unlink(source);
      const manifest = {
        name: kind.name, bytes: output.size, sha256: await sha256File(target, output.size), sourceSha256: receipt.sha256,
      };
      await fsp.writeFile(path.join(staging, 'receipt.json'), JSON.stringify(manifest), { mode: 0o600 });
      if (!await pathExists(path.join(this.dataDir, 'accept-handoffs'))) {
        throw httpError(403, 'DOC_REFUSED', '电脑已关闭材料接收');
      }
      signal.throwIfAborted();
      job.publishing = true;
      await fsp.rename(staging, destination);
    } finally {
      await fsp.rm(staging, { recursive: true, force: true });
    }
  }

  async runDocumentIndex(source, target, options) {
    if (!await pathExists(DOCUMENT_INDEX)) return { code: 127 };
    for (const candidate of this.pythonCandidates()) {
      options.signal.throwIfAborted();
      const result = await this.runCommandCapture(candidate, ['-I', '-B', DOCUMENT_INDEX, source, target], options);
      if (result.code !== 127) return result;
    }
    return { code: 127 };
  }

  async handleAcp(req, res, method, route) {
    const [, id, turnId, cancel] = route;
    let session = this.acpSessions.get(id);
    if (method === 'PUT' && !turnId) {
      if (!session) {
        if (this.acpSessions.size >= ACP_MAX_SESSIONS) {
          throw httpError(409, 'ACP_SESSION_LIMIT', '请关闭不再使用的电脑 Agent 会话');
        }
        session = {
          id, state: 'connecting', issue: null, agent: null, agentSessionId: null,
          transport: null, activeTurn: null, turns: new Map(), timer: null,
        };
        this.acpSessions.set(id, session);
        void this.startAcpSession(session);
      }
      this.keepAcpSession(session);
      sendJson(res, 200, this.acpSessionSnapshot(session));
      return;
    }
    if (!session) throw httpError(404, 'ACP_SESSION_NOT_FOUND', '电脑 Agent 会话已结束');
    this.keepAcpSession(session);
    if (method === 'GET' && !turnId) {
      sendJson(res, 200, this.acpSessionSnapshot(session));
      return;
    }
    if (method === 'DELETE' && !turnId) {
      this.closeAcpSession(session);
      sendJson(res, 200, { id, state: 'closed' });
      return;
    }

    const existing = session.turns.get(turnId);
    if (method === 'GET' && turnId && !cancel && existing) {
      sendJson(res, 200, this.acpTurnSnapshot(existing));
      return;
    }
    if (method === 'POST' && cancel && existing) {
      this.cancelAcpTurn(session, existing);
      sendJson(res, 200, this.acpTurnSnapshot(existing));
      return;
    }
    if (method === 'PUT' && turnId && !cancel) {
      const body = await readJsonBody(req, 128 * 1024);
      const prompt = body.prompt;
      if (typeof prompt !== 'string' || prompt.trim().length === 0 || prompt.length > ACP_MAX_PROMPT_CHARS) {
        throw httpError(400, 'ACP_INVALID_PROMPT', '任务要求为空或超出长度限制');
      }
      if (this.acpSessions.get(id) !== session) throw httpError(404, 'ACP_SESSION_NOT_FOUND', '电脑 Agent 会话已结束');
      const repeated = session.turns.get(turnId);
      if (repeated) {
        if (repeated.prompt !== prompt) throw httpError(409, 'ACP_TURN_CONFLICT', '任务编号已用于其他请求');
        sendJson(res, 200, this.acpTurnSnapshot(repeated));
        return;
      }
      if (session.state !== 'ready' || !session.transport) throw httpError(409, 'ACP_NOT_READY', '电脑 Agent 会话未就绪');
      if (session.activeTurn) throw httpError(409, 'ACP_TURN_ACTIVE', '电脑 Agent 已在处理任务');
      if (session.turns.size >= ACP_MAX_TURNS) throw httpError(409, 'ACP_TURN_LIMIT', '请使用新的电脑 Agent 会话');
      const turn = { id: turnId, prompt, state: 'running', text: '', issue: null, stopReason: null, cancelTimer: null };
      session.turns.set(turnId, turn);
      session.activeTurn = turn;
      void this.runAcpTurn(session, turn);
      sendJson(res, 200, this.acpTurnSnapshot(turn));
      return;
    }
    throw httpError(404, 'ACP_TURN_NOT_FOUND', '电脑 Agent 任务不存在');
  }

  async startAcpSession(session) {
    try {
      const agentConfig = path.join(this.dataDir, 'acp-agent.json');
      if (!await pathExists(agentConfig)) throw new Error('ACP_NOT_CONFIGURED');
      const stat = await fsp.stat(agentConfig);
      if (!stat.isFile() || stat.size > 16 * 1024) throw new Error('ACP_INVALID_CONFIG');
      const config = JSON.parse(await fsp.readFile(agentConfig, 'utf8'));
      const args = config?.args ?? [];
      const executable = config?.executable;
      const directory = config?.workingDirectory ?? '.';
      if (typeof executable !== 'string' || !path.isAbsolute(executable) ||
          !Array.isArray(args) || args.length > 32 || args.some((arg) => typeof arg !== 'string' || arg.length > 2048) ||
          typeof directory !== 'string' || directory.length > 2048) {
        throw new Error('ACP_INVALID_CONFIG');
      }
      const cwd = await this.resolveWorkspacePath(directory, { mustExist: true, expectDirectory: true });
      if (this.acpSessions.get(session.id) !== session) return;
      const transport = new AcpStdioSession(
        executable, args, cwd, this.buildChildEnvironment(),
        (params) => this.updateAcpTurn(session, params),
        (issue) => {
          if (session.state !== 'failed' && this.acpSessions.get(session.id) === session) {
            session.state = 'failed';
            session.issue = issue;
          }
        },
      );
      session.transport = transport;
      const info = await transport.request('initialize', {
        protocolVersion: 1, clientCapabilities: {}, clientInfo: { name: 'Muse', version: '1' },
      }, ACP_START_TIMEOUT_MS);
      if (info.protocolVersion !== 1) throw new Error('ACP_PROTOCOL_VERSION');
      const opened = await transport.request('session/new', { cwd, mcpServers: [] }, ACP_START_TIMEOUT_MS);
      if (typeof opened.sessionId !== 'string' || !opened.sessionId || opened.sessionId.length > 512) {
        throw new Error('ACP_INVALID_REPLY');
      }
      if (this.acpSessions.get(session.id) !== session || transport.closed) return;
      session.agentSessionId = opened.sessionId;
      session.agent = typeof info.agentInfo?.name === 'string' ? info.agentInfo.name.slice(0, 120) : null;
      session.state = 'ready';
    } catch (error) {
      session.state = 'failed';
      session.issue = /^ACP_[A-Z_]+$/.test(error.message) ? error.message : 'ACP_INVALID_CONFIG';
      session.transport?.stop(session.issue);
    }
  }

  async runAcpTurn(session, turn) {
    try {
      const reply = await session.transport.request('session/prompt', {
        sessionId: session.agentSessionId,
        prompt: [{ type: 'text', text: turn.prompt }],
      }, ACP_PROMPT_TIMEOUT_MS);
      const stopReasons = ['end_turn', 'max_tokens', 'max_turn_requests', 'refusal', 'cancelled'];
      if (!stopReasons.includes(reply.stopReason)) throw new Error('ACP_INVALID_REPLY');
      turn.stopReason = reply.stopReason;
      turn.state = reply.stopReason === 'cancelled' ? 'cancelled' : 'completed';
    } catch (error) {
      turn.state = 'failed';
      turn.issue = /^ACP_[A-Z_]+$/.test(error.message) ? error.message : 'ACP_AGENT_ERROR';
    } finally {
      clearTimeout(turn.cancelTimer);
      session.activeTurn = null;
    }
  }

  updateAcpTurn(session, params) {
    const turn = session.activeTurn;
    const update = params?.update;
    if (!turn || params.sessionId !== session.agentSessionId || update?.sessionUpdate !== 'agent_message_chunk') return;
    if (update.content?.type !== 'text' || typeof update.content.text !== 'string') return;
    const remaining = ACP_MAX_ANSWER_CHARS - turn.text.length;
    if (update.content.text.length > remaining) {
      turn.text += update.content.text.slice(0, remaining);
      session.transport.stop('ACP_OUTPUT_LIMIT');
    } else {
      turn.text += update.content.text;
    }
  }

  cancelAcpTurn(session, turn) {
    if (turn.state !== 'running' || session.activeTurn !== turn || session.transport.closed) return;
    turn.state = 'cancelling';
    session.transport.send({ method: 'session/cancel', params: { sessionId: session.agentSessionId } });
    turn.cancelTimer = setTimeout(() => session.transport.stop('ACP_CANCEL_UNCONFIRMED'), 5000);
  }

  keepAcpSession(session) {
    clearTimeout(session.timer);
    session.timer = setTimeout(() => this.closeAcpSession(session), ACP_IDLE_TIMEOUT_MS);
    session.timer.unref();
  }

  closeAcpSession(session) {
    clearTimeout(session.timer);
    this.acpSessions.delete(session.id);
    session.transport?.stop();
  }

  acpSessionSnapshot(session) {
    return { id: session.id, state: session.state, issue: session.issue, agent: session.agent };
  }

  acpTurnSnapshot(turn) {
    return { id: turn.id, state: turn.state, text: turn.text, issue: turn.issue, stopReason: turn.stopReason };
  }

  async handleExecStart(req, res) {
    const payload = await readJsonBody(req);
    const runId = payload.runId;
    if (typeof runId !== 'string' || !EXEC_RUN_ID.test(runId)) {
      throw httpError(400, 'INVALID_RUN_ID', 'runId 缺失或格式不合法');
    }
    const kind = payload.kind;
    if (!['shell', 'python', 'node'].includes(kind)) {
      throw httpError(400, 'INVALID_KIND', 'kind 必须是 shell、python 或 node');
    }
    const command = typeof payload.command === 'string' ? payload.command : '';
    const code = typeof payload.code === 'string' ? payload.code : '';
    if (kind === 'shell' && !command.trim()) throw httpError(400, 'INVALID_COMMAND', 'shell 任务必须提供 command');
    if (kind !== 'shell' && !(code.trim() || command.trim())) throw httpError(400, 'INVALID_CODE', 'python/node 任务必须提供 code');

    const cwdRequested = typeof payload.cwd === 'string' && payload.cwd.trim() ? payload.cwd : '~/muse-workspace';
    const timeoutSec = toInt(payload.timeoutSec, DEFAULT_TIMEOUT_SEC, 1, MAX_TIMEOUT_SEC);
    const requestHash = sha256Hex(JSON.stringify([kind, command, code, cwdRequested, timeoutSec]));
    const existing = await this.lookupExec(runId);
    if (existing) {
      this.replyToExecReplay(res, existing, requestHash);
      return;
    }
    const cwd = await this.resolveWorkspacePath(cwdRequested, { mustExist: true, expectDirectory: true });
    this.pruneExecCancelFences();
    if (this.execCancelFences.has(runId)) throw httpError(409, 'RUN_CANCELLED', '该运行已取消');

    const job = {
      runId,
      kind,
      command,
      code,
      cwd,
      timeoutSec,
      requestHash,
      status: 'running',
      createdAt: Date.now(),
      startedAt: Date.now(),
      finishedAt: 0,
      exitCode: null,
      signal: null,
      timedOut: false,
      cancelled: false,
      chunks: [],
      bufferedBytes: 0,
      subscribers: new Map(),
      decoders: { stdout: new StringDecoder('utf8'), stderr: new StringDecoder('utf8') },
      lastSeq: 0,
      exitFrame: null,
      child: null,
      done: null,
      timer: null,
      retentionTimer: null,
    };
    const duplicate = await this.admitExec(job);
    if (duplicate) {
      this.replyToExecReplay(res, duplicate, requestHash);
      return;
    }
    if (this.execCancelFences.has(runId) || this.stopped) {
      job.cancelled = true;
      await this.finishJob(job, 130, null);
    } else {
      job.done = this.runJob(job).catch(async (error) => {
        this.logger.error('job ' + runId + ' crashed: ' + error.message);
        await this.finishJob(job, null, null);
      });
    }
    sendJson(res, 200, this.execSnapshot(job));
  }

  execSnapshot(job) {
    return { ok: true, runId: job.runId, status: job.status, exit: job.exitFrame, lastSeq: job.lastSeq };
  }

  replyToExecReplay(res, job, requestHash) {
    if (job.requestHash !== requestHash) throw httpError(409, 'RUN_EXISTS', '该 runId 已用于另一条命令');
    sendJson(res, 200, this.execSnapshot(job));
  }

  async handleExecStatus(res, runId) {
    if (!EXEC_RUN_ID.test(runId)) throw httpError(400, 'INVALID_RUN_ID', 'runId 格式不合法');
    const job = await this.lookupExec(runId);
    if (!job) throw httpError(404, 'RUN_NOT_FOUND', '未找到该运行');
    sendJson(res, 200, this.execSnapshot(job));
  }

  execReceiptPath(runId) {
    return path.join(this.execRunsDir, sha256Hex(runId) + '.json');
  }

  async lookupExec(runId) {
    await this.execAdmissions.get(runId);
    const running = this.jobs.get(runId);
    if (running) return running;
    try {
      const receipt = JSON.parse(await fsp.readFile(this.execReceiptPath(runId), 'utf8'));
      return this.jobs.get(runId) ?? {
        runId, requestHash: receipt.requestHash, status: receipt.exitFrame ? 'completed' : 'unknown',
        exitFrame: receipt.exitFrame, lastSeq: receipt.exitFrame?.seq ?? 0, chunks: [],
      };
    } catch (error) {
      if (error.code === 'ENOENT') return this.jobs.get(runId) ?? null;
      throw error;
    }
  }

  async admitExec(job) {
    if (this.execAdmissions.has(job.runId)) {
      const existing = await this.lookupExec(job.runId);
      if (!existing) throw new Error('Missing reserved exec receipt');
      return existing;
    }
    const admission = this.writeExecReceipt(job, true);
    this.execAdmissions.set(job.runId, admission);
    try {
      if (await admission) {
        this.jobs.set(job.runId, job);
        return null;
      }
      const existing = await this.lookupExec(job.runId);
      if (!existing) throw new Error('Missing reserved exec receipt');
      return existing;
    } finally {
      this.execAdmissions.delete(job.runId);
    }
  }

  async writeExecReceipt(job, admission) {
    const target = this.execReceiptPath(job.runId);
    const temp = target + '.' + crypto.randomUUID() + '.tmp';
    try {
      const file = await fsp.open(temp, 'wx', 0o600);
      try {
        await file.writeFile(JSON.stringify({ requestHash: job.requestHash, exitFrame: job.exitFrame }));
        await file.sync();
      } finally {
        await file.close();
      }
      if (admission) {
        try {
          await fsp.link(temp, target);
        } catch (error) {
          if (error.code === 'EEXIST') return false;
          throw error;
        }
      } else {
        await fsp.rename(temp, target);
      }
      if (process.platform === 'linux') {
        const directory = await fsp.open(this.execRunsDir, fs.constants.O_DIRECTORY | fs.constants.O_RDONLY);
        try {
          await directory.sync();
        } finally {
          await directory.close();
        }
      }
      return true;
    } finally {
      await fsp.rm(temp, { force: true }).catch((error) => this.logger.warn('exec receipt cleanup failed: ' + error.message));
    }
  }

  handleExecCancel(res, runId) {
    if (!/^[A-Za-z0-9._:-]{1,128}$/.test(runId)) {
      throw httpError(400, 'INVALID_RUN_ID', 'runId 缺失或格式不合法');
    }
    this.pruneExecCancelFences();
    const job = this.jobs.get(runId);
    if (job?.status === 'running') this.cancelJob(job);
    if (!this.execCancelFences.has(runId) && this.execCancelFences.size >= MAX_EXEC_CANCEL_FENCES) {
      throw httpError(429, 'CANCEL_FENCE_LIMIT', '当前取消请求过多');
    }
    this.execCancelFences.set(runId, Date.now() + EXEC_CANCEL_FENCE_MS);
    const status = !job ? 'fenced' : job.status === 'running' ? 'stopping' : 'finished';
    sendJson(res, 200, { ok: true, runId, status });
  }

  pruneExecCancelFences() {
    const now = Date.now();
    for (const [runId, expiresAt] of this.execCancelFences) {
      if (expiresAt <= now) this.execCancelFences.delete(runId);
    }
  }

  buildJobCommand(job) {
    if (job.kind === 'shell') {
      if (process.platform === 'win32') {
        return { command: process.env.ComSpec || 'cmd.exe', args: ['/d', '/s', '/c', job.command], shell: false };
      }
      return { command: '/bin/sh', args: ['-c', job.command], shell: false };
    }
    if (job.kind === 'node') {
      return { command: process.execPath, args: ['-e', job.code || job.command], shell: false };
    }
    return { command: this.pythonCandidates()[0].includes(path.sep) && fs.existsSync(this.pythonCandidates()[0]) ? this.pythonCandidates()[0] : (process.platform === 'win32' ? 'python' : 'python3'), args: ['-c', job.code || job.command], shell: false };
  }

  async runJob(job) {
    let spec;
    try {
      spec = this.buildJobCommand(job);
    } catch (error) {
      this.pushChunk(job, 'stderr', Buffer.from('无法启动命令: ' + error.message + '\n', 'utf8'));
      await this.finishJob(job, 127, null);
      return;
    }
    let child;
    try {
      child = spawn(spec.command, spec.args, {
        cwd: job.cwd,
        env: this.buildChildEnvironment(),
        shell: spec.shell,
        detached: process.platform !== 'win32',
        windowsHide: true,
        stdio: ['ignore', 'pipe', 'pipe'],
      });
    } catch (error) {
      this.pushChunk(job, 'stderr', Buffer.from('无法启动命令: ' + error.message + '\n', 'utf8'));
      await this.finishJob(job, 127, null);
      return;
    }
    job.child = child;
    child.stdout.on('data', (chunk) => this.pushChunk(job, 'stdout', chunk));
    child.stderr.on('data', (chunk) => this.pushChunk(job, 'stderr', chunk));
    child.on('error', (error) => this.pushChunk(job, 'stderr', Buffer.from(String(error.message) + '\n', 'utf8')));
    const closed = new Promise((resolve) => {
      child.once('close', (code, signal) => resolve({ code, signal }));
    });
    job.timer = setTimeout(() => {
      if (job.status !== 'running') return;
      job.timedOut = true;
      this.pushChunk(job, 'stderr', Buffer.from('\n[muse-node] timeout after ' + job.timeoutSec + 's\n', 'utf8'));
      this.signalExecJob(job, 'SIGTERM');
      const killTimer = setTimeout(() => {
        if (job.status === 'running') this.signalExecJob(job, 'SIGKILL');
      }, 2000);
      if (typeof killTimer.unref === 'function') killTimer.unref();
    }, job.timeoutSec * 1000);
    if (typeof job.timer.unref === 'function') job.timer.unref();
    const { code, signal } = await closed;
    await this.finishJob(job, code, signal);
  }

  pushChunk(job, type, buffer) {
    this.pushExecText(job, type, job.decoders[type].write(buffer));
  }

  pushExecText(job, type, text) {
    if (job.status !== 'running') return;
    if (!text) return;
    const frame = { type, text, ts: Date.now(), seq: ++job.lastSeq };
    job.chunks.push(frame);
    job.bufferedBytes += Buffer.byteLength(text);
    while (job.chunks.length > MAX_JOB_BUFFER_FRAMES ||
           job.bufferedBytes > MAX_JOB_BUFFER_BYTES && job.chunks.length > 1) {
      const removed = job.chunks.shift();
      job.bufferedBytes -= Buffer.byteLength(removed.text);
    }
    for (const [socket, subscription] of job.subscribers) this.pumpExecSocket(job, socket, subscription);
  }

  async finishJob(job, code, signal) {
    if (job.status !== 'running') return;
    for (const type of ['stdout', 'stderr']) this.pushExecText(job, type, job.decoders[type].end());
    job.status = 'completed';
    job.exitCode = typeof code === 'number' ? code : (signal ? 128 + (os.constants.signals[signal] || 0) : 1);
    job.signal = signal || null;
    job.finishedAt = Date.now();
    if (job.timer) clearTimeout(job.timer);
    job.exitFrame = { type: 'exit', text: '', exitCode: job.exitCode, ts: job.finishedAt, seq: ++job.lastSeq };
    try {
      await this.writeExecReceipt(job, false);
    } catch (error) {
      this.logger.warn('exec terminal receipt write failed: ' + error.message);
    }
    for (const [socket, subscription] of job.subscribers) this.pumpExecSocket(job, socket, subscription);
    try {
      const outputTail = truncateTail(job.chunks.filter((frame) => frame.type === 'stdout' || frame.type === 'stderr').map((frame) => frame.text).join(''), MAX_OUTBOX_TAIL_CHARS);
      await this.writeOutboxEvent({
        type: 'exec',
        runId: job.runId,
        status: job.exitCode === 0 ? 'completed' : 'failed',
        exitCode: job.exitCode,
        timedOut: job.timedOut,
        cancelled: job.cancelled,
        startedAt: job.startedAt,
        finishedAt: job.finishedAt,
        outputTail,
        fingerprint: fingerprintOf(outputTail),
      });
    } catch (error) {
      this.logger.warn('outbox write failed for ' + job.runId + ': ' + error.message);
    }
    if (this.stopped) return;
    job.retentionTimer = setTimeout(() => {
      if (this.jobs.get(job.runId) === job) this.jobs.delete(job.runId);
      for (const socket of job.subscribers.keys()) socket.destroy();
    }, this.jobRetentionMs);
    if (typeof job.retentionTimer.unref === 'function') job.retentionTimer.unref();
  }

  cancelJob(job) {
    if (!job || job.status !== 'running' || job.cancelled) return;
    job.cancelled = true;
    this.pushChunk(job, 'stderr', Buffer.from('\n[muse-node] cancelled by client\n', 'utf8'));
    this.signalExecJob(job, 'SIGTERM');
    const killTimer = setTimeout(() => {
      if (job.status === 'running') this.signalExecJob(job, 'SIGKILL');
    }, 1500);
    if (typeof killTimer.unref === 'function') killTimer.unref();
  }

  signalExecJob(job, signal) {
    const child = job.child;
    if (!child?.pid) return;
    try {
      if (process.platform === 'win32') child.kill(signal);
      else process.kill(-child.pid, signal);
    } catch (error) {
      if (error.code !== 'ESRCH') this.logger.warn('Unable to stop exec job ' + job.runId);
    }
  }

  async writeOutboxEvent(event) {
    const eventId = typeof event.eventId === 'string' && /^[A-Za-z0-9-]{1,64}$/.test(event.eventId) ? event.eventId : crypto.randomUUID();
    const record = { eventId, createdAt: event.createdAt || Date.now(), ...event };
    record.eventId = eventId;
    const target = path.join(this.outboxDir, eventId + '.json');
    const temporary = target + '.tmp';
    await fsp.writeFile(temporary, JSON.stringify(record, null, 0), { mode: 0o600 });
    await fsp.rename(temporary, target);
    return record;
  }

  async handleEnvEnsure(req, res) {
    const payload = await readJsonBody(req);
    const ecosystem = payload.ecosystem;
    if (!['pip', 'npm', 'apt'].includes(ecosystem)) {
      throw httpError(400, 'INVALID_ECOSYSTEM', 'ecosystem 必须是 pip、npm 或 apt');
    }
    const packages = Array.isArray(payload.packages) ? payload.packages : [];
    if (packages.length === 0 || packages.some((item) => typeof item !== 'string' || item.trim().length === 0)) {
      throw httpError(400, 'INVALID_PACKAGES', 'packages 必须是非空字符串数组');
    }
    for (const item of packages) {
      if (!/^[A-Za-z0-9@._/+^~:<>=*!\[\]-]{1,128}$/.test(item)) throw httpError(400, 'INVALID_PACKAGE_NAME', '包名包含非法字符');
    }
    const allowSystem = payload.allowSystem === true;
    if (ecosystem === 'apt' && !allowSystem) {
      sendJson(res, 200, { ok: false, code: 'APPROVAL_REQUIRED', message: '需要用户审批系统级安装' });
      return;
    }

    let command;
    let args;
    if (ecosystem === 'pip') {
      const python = this.pythonCandidates()[0].includes(path.sep) && fs.existsSync(this.pythonCandidates()[0]) ? this.pythonCandidates()[0] : 'python3';
      command = python;
      args = ['-m', 'pip', 'install', '--', ...packages];
    } else if (ecosystem === 'npm') {
      command = process.platform === 'win32' ? 'npm.cmd' : 'npm';
      args = ['install', '--prefix', this.toolsDir, '--', ...packages];
    } else {
      command = 'sudo';
      args = ['-n', 'apt-get', 'install', '-y', '--', ...packages];
    }
    const result = await this.runCommandCapture(command, args, { timeoutMs: 5 * 60 * 1000 });
    sendJson(res, 200, {
      ok: result.code === 0,
      ecosystem,
      packages,
      exitCode: result.code,
      outputTail: truncateTail(result.output, 8192),
      ...(result.code === 0 ? {} : { code: 'INSTALL_FAILED', message: '依赖安装失败' }),
    });
  }

  runCommandCapture(command, args, options = {}) {
    return new Promise((resolve) => {
      if (options.signal?.aborted) {
        resolve({ code: 1, output: '', timedOut: false });
        return;
      }
      let output = '';
      let child;
      let timedOut = false;
      try {
        child = spawn(command, args, { cwd: options.cwd || undefined, env: this.buildChildEnvironment(), windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
      } catch (error) {
        resolve({ code: 127, output: String(error.message) });
        return;
      }
      const kill = () => {
        try { child.kill('SIGKILL'); } catch { /* already gone */ }
      };
      const timer = setTimeout(() => {
        timedOut = true;
        kill();
      }, options.timeoutMs || 120000);
      const done = (code) => {
        clearTimeout(timer);
        options.signal?.removeEventListener('abort', kill);
        resolve({ code, output, timedOut });
      };
      if (typeof timer.unref === 'function') timer.unref();
      options.signal?.addEventListener('abort', kill, { once: true });
      if (options.signal?.aborted) kill();
      const capture = (chunk) => {
        const text = chunk.toString('utf8');
        output += options.outputLimit === undefined ? text : text.slice(0, Math.max(0, options.outputLimit - output.length));
      };
      child.stdout.on('data', capture);
      child.stderr.on('data', capture);
      child.on('error', (error) => {
        capture(Buffer.from(error.message));
        done(127);
      });
      child.on('close', (code) => {
        done(typeof code === 'number' ? code : 1);
      });
    });
  }

  async loadWatchers() {
    let entries = [];
    try {
      entries = await fsp.readdir(this.watchersDir);
    } catch {
      return;
    }
    for (const name of entries) {
      if (!name.endsWith('.json') || name.startsWith('.')) continue;
      try {
        const config = JSON.parse(await fsp.readFile(path.join(this.watchersDir, name), 'utf8'));
        if (config && typeof config.watcherId === 'string' && /^[A-Za-z0-9_-]{1,64}$/.test(config.watcherId)) {
          this.watcherConfigs.set(config.watcherId, config);
          this.scheduleWatcher(config.watcherId, config.intervalMinutes);
        }
      } catch (error) {
        this.logger.warn('skipping invalid watcher file ' + name + ': ' + error.message);
      }
    }
  }

  scheduleWatcher(watcherId, intervalMinutes) {
    const existing = this.watcherTimers.get(watcherId);
    if (existing) clearInterval(existing);
    const intervalMs = Math.max(60000, toInt(intervalMinutes, 30, 1, 10080) * 60000);
    const timer = setInterval(() => {
      this.runWatcher(watcherId).catch((error) => this.logger.warn('watcher ' + watcherId + ' failed: ' + error.message));
    }, intervalMs);
    if (typeof timer.unref === 'function') timer.unref();
    this.watcherTimers.set(watcherId, timer);
  }

  async handleWatcherUpsert(req, res) {
    const payload = await readJsonBody(req);
    const watcherId = payload.watcherId;
    if (typeof watcherId !== 'string' || !/^[A-Za-z0-9_-]{1,64}$/.test(watcherId)) {
      throw httpError(400, 'INVALID_WATCHER_ID', 'watcherId 缺失或格式不合法');
    }
    const intervalMinutes = toInt(payload.intervalMinutes, 30, 1, 10080);
    const script = typeof payload.script === 'string' ? payload.script : '';
    if (!script.trim()) throw httpError(400, 'INVALID_SCRIPT', 'script 不能为空');
    const kind = payload.kind === 'node' ? 'node' : payload.kind === 'python' ? 'python' : null;
    if (!kind) throw httpError(400, 'INVALID_KIND', 'kind 必须是 python 或 node');
    const webhookUrl = typeof payload.webhookUrl === 'string' ? payload.webhookUrl : '';
    if (webhookUrl && !/^https?:\/\//i.test(webhookUrl)) throw httpError(400, 'INVALID_WEBHOOK', 'webhookUrl 必须是 http/https 地址');

    let previous = {};
    try {
      previous = JSON.parse(await fsp.readFile(path.join(this.watchersDir, watcherId + '.json'), 'utf8'));
    } catch {
      previous = {};
    }
    const config = {
      watcherId,
      intervalMinutes,
      script,
      kind,
      webhookUrl,
      createdAt: previous.createdAt || Date.now(),
      updatedAt: Date.now(),
      lastFingerprint: typeof previous.lastFingerprint === 'string' ? previous.lastFingerprint : '',
      lastCheckedAt: typeof previous.lastCheckedAt === 'number' ? previous.lastCheckedAt : 0,
    };
    await fsp.writeFile(path.join(this.watchersDir, watcherId + '.json'), JSON.stringify(config), { mode: 0o600 });
    this.watcherConfigs.set(watcherId, config);
    this.scheduleWatcher(watcherId, intervalMinutes);
    sendJson(res, 200, { ok: true, watcherId, intervalMinutes });
  }

  async handleWatcherDelete(res, watcherId) {
    if (!/^[A-Za-z0-9_-]{1,64}$/.test(watcherId)) throw httpError(400, 'INVALID_WATCHER_ID', 'watcherId 格式不合法');
    const timer = this.watcherTimers.get(watcherId);
    if (timer) clearInterval(timer);
    this.watcherTimers.delete(watcherId);
    this.watcherConfigs.delete(watcherId);
    try {
      await fsp.unlink(path.join(this.watchersDir, watcherId + '.json'));
    } catch {
      // Deleting a missing watcher is idempotent.
    }
    sendJson(res, 200, { ok: true, watcherId, deleted: true });
  }

  async runWatcher(watcherId) {
    if (this.watcherRunning.has(watcherId)) return null;
    let config = this.watcherConfigs.get(watcherId);
    if (!config) {
      try {
        config = JSON.parse(await fsp.readFile(path.join(this.watchersDir, watcherId + '.json'), 'utf8'));
        this.watcherConfigs.set(watcherId, config);
      } catch {
        return null;
      }
    }
    this.watcherRunning.add(watcherId);
    const temporaryScript = path.join(this.watchersDir, '.run-' + watcherId + '.' + (config.kind === 'node' ? 'mjs' : 'py'));
    try {
      await fsp.writeFile(temporaryScript, config.script, { mode: 0o600 });
      const command = config.kind === 'node' ? process.execPath : (this.pythonCandidates()[0].includes(path.sep) && fs.existsSync(this.pythonCandidates()[0]) ? this.pythonCandidates()[0] : 'python3');
      const result = await this.runCommandCapture(command, [temporaryScript], { timeoutMs: 120000, cwd: this.workspaceReal });
      const normalized = normalizeOutput(result.output);
      const fingerprint = fingerprintOf(normalized);
      config.lastCheckedAt = Date.now();
      if (fingerprint !== config.lastFingerprint) {
        config.lastFingerprint = fingerprint;
        const record = await this.writeOutboxEvent({
          type: 'watcher',
          watcherId,
          status: 'changed',
          exitCode: result.code,
          output: truncateTail(normalized, MAX_OUTBOX_TAIL_CHARS),
          fingerprint,
        });
        if (config.webhookUrl) this.postWebhook(config.webhookUrl, record).catch((error) => this.logger.warn('webhook failed: ' + error.message));
      }
      await fsp.writeFile(path.join(this.watchersDir, watcherId + '.json'), JSON.stringify(config), { mode: 0o600 });
      return config;
    } finally {
      this.watcherRunning.delete(watcherId);
      try { await fsp.unlink(temporaryScript); } catch { /* already removed */ }
    }
  }

  async postWebhook(url, payload) {
    const body = Buffer.from(JSON.stringify(payload), 'utf8');
    const target = new URL(url);
    const client = target.protocol === 'https:' ? https : http;
    await new Promise((resolve, reject) => {
      const request = client.request({
        protocol: target.protocol,
        hostname: target.hostname,
        port: target.port || undefined,
        path: target.pathname + target.search,
        method: 'POST',
        headers: { 'content-type': 'application/json', 'content-length': String(body.length) },
        timeout: 10000,
      }, (response) => {
        response.resume();
        response.on('end', resolve);
      });
      request.on('error', reject);
      request.on('timeout', () => { request.destroy(new Error('webhook timeout')); });
      request.end(body);
    });
  }

  async handleOutboxList(req, res, url) {
    const since = Number.parseInt(url.searchParams.get('since') || '0', 10) || 0;
    let entries = [];
    try {
      entries = await fsp.readdir(this.outboxDir);
    } catch {
      entries = [];
    }
    const events = [];
    for (const name of entries) {
      if (!name.endsWith('.json')) continue;
      try {
        const record = JSON.parse(await fsp.readFile(path.join(this.outboxDir, name), 'utf8'));
        if (typeof record.createdAt === 'number' && record.createdAt > since) events.push(record);
      } catch {
        // A partially written file is skipped until a later poll.
      }
    }
    events.sort((left, right) => left.createdAt - right.createdAt);
    sendJson(res, 200, { ok: true, events, count: events.length, serverTime: Date.now() });
  }

  async handleOutboxAck(req, res) {
    const payload = await readJsonBody(req);
    let ids = [];
    if (Array.isArray(payload.eventIds)) ids = payload.eventIds;
    else if (Array.isArray(payload.ids)) ids = payload.ids;
    else if (typeof payload.eventId === 'string') ids = [payload.eventId];
    let acked = 0;
    for (const id of ids) {
      if (typeof id !== 'string' || !/^[A-Za-z0-9-]{1,64}$/.test(id)) continue;
      try {
        await fsp.unlink(path.join(this.outboxDir, id + '.json'));
        acked += 1;
      } catch {
        // Acking an already consumed event stays idempotent.
      }
    }
    sendJson(res, 200, { ok: true, acked });
  }

  async loadPlaywright() {
    if (this.playwrightModule !== undefined) return this.playwrightModule;
    try {
      this.playwrightModule = await import('playwright-core');
      return this.playwrightModule;
    } catch {
      try {
        const requireFromTools = createRequire(path.join(this.toolsDir, 'package.json'));
        const resolved = requireFromTools.resolve('playwright-core');
        this.playwrightModule = await import(pathToFileURL(resolved).href);
        return this.playwrightModule;
      } catch {
        this.playwrightModule = null;
        return null;
      }
    }
  }

  async ensureBrowser() {
    const playwright = await this.loadPlaywright();
    if (!playwright) throw httpError(501, 'BROWSER_NOT_INSTALLED', '浏览器能力包未安装');
    if (!this.browser || !this.browser.isConnected()) {
      this.browser = await playwright.chromium.launch({
        headless: true,
        args: ['--no-sandbox', '--disable-dev-shm-usage'],
        env: { ...process.env, PLAYWRIGHT_BROWSERS_PATH: path.join(this.toolsDir, 'ms-playwright') },
      });
    }
    return this.browser;
  }

  requireBrowserProfiles() {
    if (!this.browserProfilesEnabled) {
      throw httpError(403, 'BROWSER_PROFILE_NODE_REQUIRED', '请使用已启用私密浏览器的专用节点');
    }
  }

  withBrowserProfileLock(action) {
    const pending = this.browserProfileQueue.then(action);
    this.browserProfileQueue = pending.catch(() => {});
    return pending;
  }

  browserProfileRequest(payload) {
    this.requireBrowserProfiles();
    const origin = browserProfileOrigin(payload.url);
    const key = browserProfileKey(payload.profileKey);
    const id = crypto.createHmac('sha256', key).update('muse-browser-profile-v1\0' + origin).digest('hex');
    return { origin, key, id, file: path.join(this.browserProfilesDir, id + '.bin') };
  }

  browserSessionAuthorized(session, access) {
    if (!session.accessHash) return true;
    if (typeof access !== 'string' || !/^[0-9a-f]{64}$/.test(access)) return false;
    return crypto.timingSafeEqual(session.accessHash, crypto.createHash('sha256').update(access).digest());
  }

  async handleBrowserProfileSave(req, res) {
    this.requireBrowserProfiles();
    const payload = await readJsonBody(req, 4096);
    const profile = this.browserProfileRequest(payload);
    try {
      await this.withBrowserProfileLock(async () => {
        const session = this.browserSessions.get(payload.sid);
        if (session?.profileId !== profile.id || !this.browserSessionAuthorized(session, req.headers['x-muse-browser-session'])) {
          throw httpError(404, 'BROWSER_SESSION_NOT_FOUND', '找不到该私密会话');
        }
        if (browserProfileOrigin(session.page.url()) !== profile.origin) {
          throw httpError(409, 'BROWSER_PROFILE_ORIGIN_MISMATCH', '请先返回要保存登录状态的网站');
        }
        const state = filterBrowserProfileState(await session.context.storageState(), profile.origin);
        if (!state.cookies.length && !state.origins.some((entry) => entry.localStorage.length)) {
          throw httpError(409, 'BROWSER_PROFILE_EMPTY', '该网站没有可保存的登录状态');
        }
        const bytes = encodeBrowserProfile(state, profile.key, profile.origin);
        const temp = profile.file + '.' + crypto.randomUUID() + '.tmp';
        try {
          await fsp.writeFile(temp, bytes, { mode: 0o600, flag: 'wx' });
          await fsp.rename(temp, profile.file);
        } finally {
          await fsp.rm(temp, { force: true });
        }
        sendJson(res, 200, { ok: true });
      });
    } finally {
      profile.key.fill(0);
    }
  }

  async handleBrowserProfileForget(req, res) {
    this.requireBrowserProfiles();
    const profile = this.browserProfileRequest(await readJsonBody(req, 4096));
    try {
      await this.withBrowserProfileLock(async () => {
        for (const session of [...this.browserSessions.values()]) {
          if (session.profileId === profile.id) await this.closeBrowserSession(session, 'profile_revoked');
        }
        await fsp.rm(profile.file, { force: true });
        sendJson(res, 200, { ok: true });
      });
    } finally {
      profile.key.fill(0);
    }
  }

  async limitRestoredBrowserContext(context, origin) {
    const matchesOrigin = (url) => {
      try { return new URL(url).origin === origin; } catch { return false; }
    };
    await context.route('**/*', async (route) => {
      if (!matchesOrigin(route.request().url())) return await route.abort();
      try {
        // Do not allow Playwright to follow redirects past the request interceptor.
        const response = await route.fetch({ maxRedirects: 0, timeout: 30000 });
        try {
          // Playwright's interception callback can be skipped on redirected requests.
          // Restored mode requires a canonical URL rather than delegating any redirect to Chromium.
          if (response.status() >= 300 && response.status() < 400 && response.headers().location) {
            return await route.abort();
          }
          await route.fulfill({ response });
        } finally {
          await response.dispose().catch(() => {});
        }
      } catch {
        await route.abort().catch(() => {});
      }
    });
    // A stored cookie is not port-bound; disallow WebSocket upgrades outside the site too.
    await context.routeWebSocket('**/*', (socket) => {
      const url = socket.url().replace(/^wss:/i, 'https:');
      if (matchesOrigin(url)) socket.connectToServer();
      else return socket.close();
    });
  }

  async handleBrowserStart(req, res) {
    const payload = await readJsonBody(req, 16 * 1024);
    if (payload.profileMode !== undefined && payload.profileMode !== 'fresh' && payload.profileMode !== 'restore') {
      throw httpError(400, 'INVALID_BROWSER_PROFILE', '私密浏览器模式无效');
    }
    if (payload.profileMode) {
      const profile = this.browserProfileRequest(payload);
      try {
        const access = req.headers['x-muse-browser-session'];
        const accessBytes = browserProfileKey(access);
        accessBytes.fill(0);
        profile.accessHash = crypto.createHash('sha256').update(access).digest();
        await this.withBrowserProfileLock(async () => {
          if (payload.profileMode === 'restore') {
            const bytes = await fsp.readFile(profile.file).catch((error) => {
              if (error.code !== 'ENOENT') throw error;
              throw httpError(404, 'BROWSER_PROFILE_NOT_FOUND', '此网站在此手机上还没有保存登录状态');
            });
            profile.state = decodeBrowserProfile(bytes, profile.key, profile.origin);
          }
          await this.openBrowser(res, payload, profile);
        });
      } finally {
        profile.key.fill(0);
      }
      return;
    }
    if (this.browserProfilesEnabled) {
      throw httpError(403, 'PRIVATE_BROWSER_REQUIRED', '请通过手机的私密浏览器入口打开此节点');
    }
    await this.openBrowser(res, payload);
  }

  async openBrowser(res, payload, profile = null) {
    const url = typeof payload.url === 'string' && payload.url ? payload.url : 'about:blank';
    if (url !== 'about:blank' && !/^https?:\/\//i.test(url)) throw httpError(400, 'INVALID_URL', 'url 必须是 http/https 地址');
    const width = toInt(payload.width, 720, 240, 4096);
    const height = toInt(payload.height, 1280, 240, 4096);
    const browser = await this.ensureBrowser();
    const sid = crypto.randomUUID();
    const context = await browser.newContext({
      viewport: { width, height }, deviceScaleFactor: 1,
      ...(profile ? { acceptDownloads: false } : {}),
      ...(profile?.state ? { storageState: profile.state, serviceWorkers: 'block' } : {}),
    });
    let page;
    try {
      if (profile?.state) await this.limitRestoredBrowserContext(context, profile.origin);
      page = await context.newPage();
      if (url !== 'about:blank') await page.goto(url, { waitUntil: 'domcontentloaded', timeout: 30000 });
    } catch (error) {
      await context.close().catch(() => {});
      throw httpError(502, 'BROWSER_NAVIGATION_FAILED', profile
        ? '打开私密页面失败，保存的登录只能用于同一 HTTPS 网站'
        : '打开页面失败: ' + error.message);
    }
    const session = {
      sid,
      context,
      page,
      width,
      height,
      createdAt: Date.now(),
      lastActivity: Date.now(),
      subscribers: new Set(),
      frameTimer: null,
      capturing: false,
      profileId: profile?.id,
      accessHash: profile?.accessHash,
      restrictedOrigin: profile?.state ? profile.origin : null,
    };
    this.browserSessions.set(sid, session);
    sendJson(res, 200, {
      ok: true, sid, url: page.url(), title: await page.title().catch(() => ''), width, height,
      browserProfilesEnabled: this.browserProfilesEnabled,
    });
  }

  startFramePump(session) {
    if (session.frameTimer) return;
    session.frameTimer = setInterval(() => {
      this.pushBrowserFrame(session).catch((error) => this.logger.warn('browser frame failed: ' + error.message));
    }, 700);
    if (typeof session.frameTimer.unref === 'function') session.frameTimer.unref();
  }

  async pushBrowserFrame(session) {
    if (session.capturing || session.subscribers.size === 0) return;
    if (session.page.isClosed()) return;
    session.capturing = true;
    try {
      let quality = 55;
      let buffer = await session.page.screenshot({ type: 'jpeg', quality });
      let encoded = buffer.toString('base64');
      while (encoded.length > MAX_BROWSER_FRAME_BYTES && quality > 15) {
        quality -= 10;
        buffer = await session.page.screenshot({ type: 'jpeg', quality });
        encoded = buffer.toString('base64');
      }
      if (encoded.length > MAX_BROWSER_FRAME_BYTES) return;
      const title = await session.page.title().catch(() => '');
      const frame = {
        type: 'frame',
        url: session.page.url(),
        title,
        jpegBase64: encoded,
        width: session.width,
        height: session.height,
      };
      for (const socket of session.subscribers) sendWsText(socket, frame);
    } finally {
      session.capturing = false;
    }
  }

  async attachBrowserSocket(session, socket, head, parserFactory) {
    session.subscribers.add(socket);
    session.lastActivity = Date.now();
    this.startFramePump(session);
    const parser = parserFactory((frame) => {
      if (frame.opcode === 0x8) {
        session.subscribers.delete(socket);
        socket.destroy();
        return;
      }
      if (frame.opcode === 0x9) {
        try { socket.write(encodeWsFrame(frame.data, 0xA)); } catch { /* gone */ }
        return;
      }
      if (frame.opcode !== 0x1) return;
      let message;
      try {
        message = JSON.parse(frame.data.toString('utf8'));
      } catch {
        sendWsText(socket, { type: 'error', code: 'INVALID_JSON', message: '消息不是合法 JSON' });
        return;
      }
      this.handleBrowserMessage(session, message).catch((error) => {
        sendWsText(socket, { type: 'error', code: 'BROWSER_ACTION_FAILED', message: error.message });
      });
    });
    socket.on('data', parser);
    socket.on('close', () => {
      session.subscribers.delete(socket);
      if (session.profileId && session.subscribers.size === 0) {
        this.closeBrowserSession(session, 'private_session_closed').catch(() => {});
      }
    });
    if (head && head.length) parser(head);
    await this.pushBrowserFrame(session).catch(() => {});
  }

  async handleBrowserMessage(session, message) {
    session.lastActivity = Date.now();
    if (!message || typeof message.type !== 'string') return;
    if (message.type === 'tap') {
      const x = Number(message.x);
      const y = Number(message.y);
      if (!Number.isFinite(x) || !Number.isFinite(y)) throw new Error('tap 坐标不合法');
      await session.page.mouse.click(x, y);
      return;
    }
    if (message.type === 'text') {
      await session.page.keyboard.type(String(message.value ?? ''));
      return;
    }
    if (message.type === 'navigate') {
      const url = String(message.url || '');
      if (!/^https?:\/\//i.test(url) && url !== 'about:blank') throw new Error('navigate 地址不合法');
      if (session.restrictedOrigin && browserProfileOrigin(url) !== session.restrictedOrigin) {
        throw new Error('保存的登录只能用于同一 HTTPS 网站');
      }
      await session.page.goto(url, { waitUntil: 'domcontentloaded', timeout: 30000 });
      return;
    }
    if (message.type === 'handoff_done') {
      for (const socket of session.subscribers) sendWsText(socket, { type: 'ack', action: 'handoff_done', ts: Date.now() });
    }
  }

  get botLiveSupported() {
    return this.browserProfilesEnabled && this.botLiveDeviceKeys.size > 0 && this.botLiveOrigins.size > 0;
  }

  withBotLiveLease(lease, operation) {
    const pending = lease.queue.then(operation);
    lease.queue = pending.catch(() => {
      // A rejected request must not leave the lease locked.
    });
    return pending;
  }

  botLiveReceipt(lease, request) {
    return {
      protocol: BOT_LIVE_PROTOCOL, epoch: this.botLiveEpoch,
      leaseId: lease.grant.leaseId, approvalId: lease.grant.approvalId, nodeId: lease.grant.nodeId,
      requestId: request.id, lastCommandId: lease.lastCommandId, sequence: lease.sequence,
      phase: lease.phase, checkedAt: lease.checkedAt, pageStatus: lease.pageStatus,
    };
  }

  async handleBotLiveBrowser(req, res) {
    if (!this.botLiveSupported || this.stopped) {
      throw httpError(403, 'TASK_BROWSER_UNAVAILABLE', 'Task browser unavailable');
    }
    const envelope = await readJsonBody(req, 8192);
    if (typeof envelope?.payload !== 'string') throw httpError(400, 'TASK_BROWSER_PROTOCOL', 'Invalid request');
    let actor;
    let request;
    try {
      actor = materialSyncIdentity(envelope.key, envelope.signature, 'muse-bot-live-v1\n' + envelope.payload);
      request = JSON.parse(envelope.payload);
    } catch {
      throw httpError(403, 'TASK_BROWSER_IDENTITY', 'Native device signature required');
    }
    if (!this.botLiveDeviceKeys.has(actor)) throw httpError(403, 'TASK_BROWSER_IDENTITY', 'Device not approved');
    const currentTime = Date.now();
    if (!request || request.epoch !== this.botLiveEpoch || request.protocol !== BOT_LIVE_PROTOCOL ||
        !validBotLiveGrant(request.grant) || !BOT_LIVE_UUID.test(request.id) ||
        !Number.isSafeInteger(request.sequence) || request.sequence < 0 ||
        !Number.isSafeInteger(request.issuedAt) || Math.abs(currentTime - request.issuedAt) > BOT_LIVE_REQUEST_MS ||
        !['prepare', 'open', 'status', 'read', 'pause', 'takeover', 'return', 'cancel', 'alive'].includes(request.command)) {
      throw httpError(409, 'TASK_BROWSER_STALE', 'Request expired or unsupported');
    }
    const { grant } = request;
    const identity = botLiveGrantIdentity(grant);
    if (request.command === 'prepare') {
      if (!this.botLiveOrigins.has(grant.origin) || request.sequence !== 0 || grant.expiresAt <= currentTime ||
          grant.expiresAt > currentTime + BOT_LIVE_MAX_LEASE_MS + BOT_LIVE_REQUEST_MS) {
        throw httpError(409, 'TASK_BROWSER_DENIED', 'Site or expiry is outside the approved scope');
      }
      sendJson(res, 200, this.botLiveReceipt({
        grant, sequence: 0, phase: 'agent', lastCommandId: request.id, checkedAt: currentTime, pageStatus: 0,
      }, request));
      return;
    }
    let lease = this.botLiveLeases.get(grant.leaseId);
    if (!lease && request.command === 'open') {
      if (!this.botLiveOrigins.has(grant.origin) || request.sequence !== 0 || grant.expiresAt <= currentTime ||
          grant.expiresAt > currentTime + BOT_LIVE_MAX_LEASE_MS + BOT_LIVE_REQUEST_MS ||
          this.botLiveLeases.size >= BOT_LIVE_MAX_LEASES ||
          [...this.botLiveLeases.values()].some((other) => other.actor === actor &&
            other.grant.binding.taskId === grant.binding.taskId && !['cancelled', 'expired'].includes(other.phase))) {
        throw httpError(409, 'TASK_BROWSER_DENIED', 'Site, task or expiry is outside the approved scope');
      }
      lease = {
        grant, actor, identity, sequence: 0, phase: 'agent', lastCommandId: request.id, lastCommand: request.command,
        checkedAt: currentTime, pageStatus: 0, queue: Promise.resolve(),
        browser: null, desktopUntil: 0, expiry: null, desktopTimer: null,
      };
      this.botLiveLeases.set(grant.leaseId, lease);
      lease.expiry = setTimeout(() => {
        this.withBotLiveLease(lease, () => this.expireBotLiveLease(lease))
          .catch(() => this.logger.warn('Task browser expiry requires reconciliation'));
      }, grant.expiresAt - currentTime);
      lease.expiry.unref?.();
      sendJson(res, 200, this.botLiveReceipt(lease, request));
      return;
    }
    if (!lease || lease.actor !== actor || lease.identity !== identity) {
      throw httpError(404, 'TASK_BROWSER_NOT_FOUND', 'Task browser receipt unavailable');
    }
    const receipt = await this.withBotLiveLease(lease, async () => {
      if (this.stopped || Math.abs(Date.now() - request.issuedAt) > BOT_LIVE_REQUEST_MS) {
        throw httpError(409, 'TASK_BROWSER_STALE', 'Request expired before execution');
      }
      if (Date.now() >= grant.expiresAt) await this.expireBotLiveLease(lease);
      if (lease.phase === 'human' && Date.now() >= lease.desktopUntil) await this.stopBotLiveDesktop(lease);
      if (request.command === 'status' || (request.id === lease.lastCommandId && request.command === lease.lastCommand)) {
        return this.botLiveReceipt(lease, request);
      }
      if (request.sequence !== lease.sequence || request.command === 'open') {
        throw httpError(409, 'TASK_BROWSER_SEQUENCE', 'Request superseded');
      }
      if (request.command === 'alive') {
        if (lease.phase !== 'human') throw httpError(409, 'TASK_BROWSER_STALE', 'Desktop control ended');
        this.keepBotLiveDesktop(lease);
        return this.botLiveReceipt(lease, request);
      }
      const admissible = (request.command === 'read' && lease.phase === 'agent') ||
        (request.command === 'takeover' && ['agent', 'paused'].includes(lease.phase)) ||
        (request.command === 'return' && lease.phase === 'human') ||
        ['pause', 'cancel'].includes(request.command);
      if (!admissible) throw httpError(409, 'TASK_BROWSER_DENIED', 'Current operator does not allow this command');

      lease.sequence++;
      lease.lastCommandId = request.id;
      lease.lastCommand = request.command;
      try {
        await this.applyBotLiveCommand(lease, request.command);
      } catch {
        // Close the browser when an accepted operation cannot be verified.
        lease.phase = 'unknown';
        try {
          await this.closeBotLiveBrowser(lease);
          lease.phase = 'manual';
        } catch {
          this.logger.warn('Task browser closure could not be confirmed');
        }
      }
      lease.checkedAt = Date.now();
      return this.botLiveReceipt(lease, request);
    });
    sendJson(res, 200, receipt);
  }

  async applyBotLiveCommand(lease, command) {
    if (command === 'read') {
      if (lease.pageStatus === 0) {
        lease.pageStatus = await this.openBotLiveBrowser(lease, false);
        await this.closeBotLiveBrowser(lease);
      }
      return;
    }

    const previous = lease.phase;
    lease.phase = 'stopping';
    await this.closeBotLiveBrowser(lease);
    if (command === 'takeover') {
      lease.phase = 'human';
      this.keepBotLiveDesktop(lease);
      await this.openBotLiveBrowser(lease, true);
    } else if (command === 'return') {
      // Human browsing state never becomes an agent-observable profile.
      lease.phase = 'agent';
      lease.pageStatus = 0;
    } else if (command === 'cancel' || previous === 'cancelled') {
      lease.phase = 'cancelled';
      clearTimeout(lease.expiry);
    } else {
      lease.phase = previous === 'expired' ? 'expired' : 'paused';
    }
  }

  keepBotLiveDesktop(lease) {
    clearTimeout(lease.desktopTimer);
    lease.desktopUntil = Date.now() + BOT_LIVE_DESKTOP_MS;
    lease.desktopTimer = setTimeout(() => {
      this.withBotLiveLease(lease, async () => {
        if (Date.now() >= lease.desktopUntil) await this.stopBotLiveDesktop(lease);
      }).catch(() => this.logger.warn('Task browser desktop control requires reconciliation'));
    }, BOT_LIVE_DESKTOP_MS);
    lease.desktopTimer.unref?.();
  }

  async stopBotLiveDesktop(lease) {
    if (lease.phase !== 'human') return;
    lease.phase = 'stopping';
    await this.closeBotLiveBrowser(lease);
    lease.phase = 'paused';
    lease.sequence++;
    lease.lastCommandId = null;
    lease.checkedAt = Date.now();
  }

  async expireBotLiveLease(lease) {
    if (['expired', 'cancelled'].includes(lease.phase)) return;
    lease.phase = 'stopping';
    await this.closeBotLiveBrowser(lease);
    lease.phase = 'expired';
    lease.sequence++;
    lease.lastCommandId = null;
    lease.checkedAt = Date.now();
  }

  async sweepBotLiveLeases() {
    const now = Date.now();
    for (const [id, lease] of this.botLiveLeases) {
      if (now < lease.grant.expiresAt) continue;
      await this.withBotLiveLease(lease, () => this.expireBotLiveLease(lease));
      if (now > lease.grant.expiresAt + BOT_LIVE_MAX_LEASE_MS) this.botLiveLeases.delete(id);
    }
  }

  async closeBotLiveBrowser(lease) {
    clearTimeout(lease.desktopTimer);
    lease.desktopTimer = null;
    if (lease.browser) {
      await lease.browser.close();
      lease.browser = null;
    }
  }

  async openBotLiveBrowser(lease, manual) {
    const playwright = await this.loadPlaywright();
    if (!playwright || (manual && !process.env.DISPLAY && !process.env.WAYLAND_DISPLAY)) {
      throw new Error('Isolated desktop browser unavailable');
    }
    const origin = lease.grant.origin;
    const browser = await playwright.chromium.launch({
      chromiumSandbox: true,
      headless: !manual,
      timeout: 8000,
      args: ['--disable-sync', '--disable-extensions', '--no-proxy-server', '--no-first-run', '--app=about:blank'],
      env: {
        PATH: process.env.PATH,
        HOME: process.env.HOME,
        ...(manual ? { DISPLAY: process.env.DISPLAY, WAYLAND_DISPLAY: process.env.WAYLAND_DISPLAY,
          XAUTHORITY: process.env.XAUTHORITY, XDG_RUNTIME_DIR: process.env.XDG_RUNTIME_DIR } : {}),
        PLAYWRIGHT_BROWSERS_PATH: path.join(this.toolsDir, 'ms-playwright'),
      },
    });
    lease.browser = browser;
    const context = await browser.newContext({
      acceptDownloads: false, serviceWorkers: 'block', javaScriptEnabled: false, permissions: [],
    });
    const page = await context.newPage();
    context.on('page', (opened) => {
      if (opened !== page) opened.close().catch(() => this.logger.warn('Task browser blocked an extra page'));
    });
    const active = () => Date.now() < lease.grant.expiresAt && (manual
      ? lease.phase === 'human' && Date.now() < lease.desktopUntil : lease.phase === 'agent');
    await context.routeWebSocket('**/*', (socket) => socket.close());
    await context.route('**/*', async (route) => {
      const request = route.request();
      try {
        const url = new URL(request.url());
        if (!active() || url.origin !== origin || url.username || url.password ||
            (manual ? !['GET', 'HEAD', 'POST'].includes(request.method()) :
              request.method() !== 'GET' || url.href !== origin + '/' || !request.isNavigationRequest())) {
          await route.abort();
          return;
        }
        // The intermediary applies the origin policy before any redirect can reach the browser.
        const response = await route.fetch({ timeout: 6000, maxRedirects: 0, maxRetries: 0 });
        try {
          const headers = response.headers();
          if (!active() || (response.status() >= 300 && response.status() < 400) ||
              /attachment/i.test(headers['content-disposition'] || '')) {
            await route.abort();
            return;
          }
          // Public checks only consume the HTTP status and never import response bodies.
          if (manual) await route.fulfill({ response });
          else await route.fulfill({ status: response.status(), body: '' });
        } finally {
          await response.dispose();
        }
      } catch {
        // Browser errors can carry URLs or account data. Keep diagnostics generic.
        await route.abort().catch(() => {});
      }
    });
    const response = await page.goto(origin + '/', { waitUntil: 'domcontentloaded', timeout: 8000 });
    if (!response || !active() || new URL(page.url()).origin !== origin) throw new Error('Task site unavailable');
    if (manual) {
      await page.bringToFront();
    }
    return response.status();
  }

  async sweepIdleBrowserSessions() {
    const now = Date.now();
    for (const session of [...this.browserSessions.values()]) {
      if (now - session.lastActivity > this.browserIdleMs) {
        await this.closeBrowserSession(session, 'idle_timeout').catch((error) => this.logger.warn('close browser failed: ' + error.message));
      }
    }
  }

  async closeBrowserSession(session, reason) {
    if (!this.browserSessions.has(session.sid)) return;
    this.browserSessions.delete(session.sid);
    if (session.frameTimer) clearInterval(session.frameTimer);
    for (const socket of session.subscribers) {
      sendWsText(socket, { type: 'closed', reason, ts: Date.now() });
      sendWsClose(socket);
      try { socket.destroy(); } catch { /* already gone */ }
    }
    session.subscribers.clear();
    await session.context.close().catch(() => {});
  }

  async closeBrowser() {
    if (this.browser) {
      await this.browser.close().catch(() => {});
      this.browser = null;
    }
  }

  async handleUpgrade(req, socket, head) {
    let url;
    try {
      url = new URL(req.url || '/', 'http://localhost');
    } catch {
      socket.destroy();
      return;
    }
    if (!this.isAuthorized(req)) {
      try {
        socket.write('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\nContent-Length: 0\r\n\r\n');
      } catch { /* gone */ }
      socket.destroy();
      return;
    }
    const key = req.headers['sec-websocket-key'];
    if (typeof key !== 'string' || key.length === 0) {
      socket.write('HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n');
      socket.destroy();
      return;
    }

    const execMatch = !this.browserProfilesEnabled && /^\/exec\/([^/]+)$/.exec(url.pathname);
    const browserMatch = /^\/browser\/([^/]+)$/.exec(url.pathname);
    if (!execMatch && !browserMatch) {
      socket.write('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n');
      socket.destroy();
      return;
    }

    let job = null;
    let after = 0;
    let session = null;
    if (execMatch) {
      const runId = decodeURIComponent(execMatch[1]);
      job = EXEC_RUN_ID.test(runId) ? await this.lookupExec(runId) : null;
      if (!job || job.status === 'unknown') {
        socket.write('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n');
        socket.destroy();
        return;
      }
      after = Number(url.searchParams.get('after') ?? 0);
      if (!Number.isSafeInteger(after) || after < 0 || after > job.lastSeq) {
        socket.end('HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n');
        return;
      }
    } else {
      const sid = decodeURIComponent(browserMatch[1]);
      session = this.browserSessions.get(sid);
      if (!session || !this.browserSessionAuthorized(session, req.headers['x-muse-browser-session'])) {
        socket.write('HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n');
        socket.destroy();
        return;
      }
    }

    const headers = [
      'HTTP/1.1 101 Switching Protocols',
      'Upgrade: websocket',
      'Connection: Upgrade',
      'Sec-WebSocket-Accept: ' + wsAccept(key),
      '\r\n',
    ];
    socket.write(headers.join('\r\n'));
    socket.setNoDelay?.(true);

    if (job) {
      this.attachExecSocket(job, socket, head, after);
    } else {
      await this.attachBrowserSocket(session, socket, head, createWsFrameParser);
    }
  }

  attachExecSocket(job, socket, head, after) {
    const subscription = { after, done: false };
    job.subscribers?.set(socket, subscription);
    const cancel = () => {
      subscription.done = true;
      job.subscribers?.delete(socket);
    };
    const parser = createWsFrameParser((frame) => {
      if (frame.opcode === 0x8) {
        cancel();
        sendWsClose(socket);
        socket.end();
      } else if (frame.opcode === 0x9) {
        socket.write(encodeWsFrame(frame.data, 0xA));
      } else if (frame.opcode === 0x1) {
        try {
          if (JSON.parse(frame.data.toString('utf8'))?.type === 'cancel') this.cancelJob(job);
        } catch {
          // Ignore malformed client frames.
        }
      }
    });
    socket.on('data', parser);
    socket.on('drain', () => this.pumpExecSocket(job, socket, subscription));
    socket.on('close', cancel);
    socket.on('error', cancel);
    if (head?.length) parser(head);
    this.pumpExecSocket(job, socket, subscription);
  }

  pumpExecSocket(job, socket, subscription) {
    if (subscription.done || socket.destroyed) return;
    const first = job.chunks[0]?.seq ?? job.exitFrame?.seq ?? job.lastSeq + 1;
    while (socket.writableLength < MAX_EXEC_SOCKET_QUEUE) {
      const next = subscription.after + 1;
      const frame = next < first
        ? { type: 'stderr', text: '\n[muse-node] 部分历史输出已截断\n', gap: true, ts: Date.now(), seq: first - 1 }
        : job.chunks[next - first] ?? job.exitFrame;
      if (!frame) return;
      if (!sendWsText(socket, frame)) {
        socket.destroy();
        return;
      }
      subscription.after = frame.seq;
      if (frame.type === 'exit') {
        subscription.done = true;
        job.subscribers?.delete(socket);
        sendWsClose(socket);
        socket.end();
        return;
      }
    }
  }
}

export function createMuseNodeServer(options = {}) {
  return new MuseNodeServer(options);
}

export default createMuseNodeServer;
export { MuseNodeServer, fingerprintOf, pairingShortCode, readLocalPairingShortCode, normalizeOutput, MAX_FILE_BYTES };

function parseMainArgs(argv) {
  const parsed = {};
  for (let index = 0; index < argv.length; index += 1) {
    const item = argv[index];
    if (item === '--config') parsed.config = argv[++index];
    else if (item === '--port') parsed.port = Number.parseInt(argv[++index], 10);
    else if (item === '--bind') parsed.bind = argv[++index];
    else if (item === '--tls') parsed.tls = true;
    else if (item === '--home') parsed.home = argv[++index];
    else if (item === '--pairing-code') parsed.pairingCode = true;
  }
  return parsed;
}

async function main() {
  const args = parseMainArgs(process.argv.slice(2));
  const homeDir = args.home || process.env.MUSE_NODE_HOME || os.homedir();
  if (args.pairingCode === true) {
    try {
      const code = await readLocalPairingShortCode({ homeDir, configPath: args.config });
      process.stdout.write(code + '\n');
    } catch (error) {
      process.stderr.write('muse-node pairing code unavailable: ' + pairingFailureMessage(error) + '\n');
      process.exitCode = 1;
    }
    return;
  }
  const configPath = args.config || path.join(homeDir, '.muse-node', 'node.json');
  let config = {};
  try {
    config = JSON.parse(await fsp.readFile(configPath, 'utf8'));
  } catch {
    config = {};
  }
  const logger = createRotatingLogger(path.join(homeDir, '.muse-node', 'logs', 'muse-node.log'));
  const app = createMuseNodeServer({
    homeDir,
    port: Number.isFinite(args.port) ? args.port : (Number.isFinite(config.port) ? config.port : DEFAULT_PORT),
    bind: args.bind || config.bind || '127.0.0.1',
    packs: Array.isArray(config.packs) ? config.packs : undefined,
    tls: args.tls === true || config.tls === true,
    logger,
  });
  await app.start();
  logger.info('muse-node ' + SERVER_VERSION + ' listening on ' + app.bind + ':' + app.address().port);
  const shutdown = async (signal) => {
    logger.info('muse-node stopping on ' + signal);
    await app.stop();
    process.exit(0);
  };
  process.on('SIGTERM', () => { shutdown('SIGTERM').catch(() => process.exit(1)); });
  process.on('SIGINT', () => { shutdown('SIGINT').catch(() => process.exit(1)); });
}

const invokedPath = process.argv[1] ? pathToFileURL(path.resolve(process.argv[1])).href : '';
if (invokedPath === import.meta.url) {
  main().catch((error) => {
    process.stderr.write('muse-node failed: ' + (error?.stack || error?.message || String(error)) + '\n');
    process.exit(1);
  });
}
