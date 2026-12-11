import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import crypto from 'node:crypto';
import fs from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { Readable } from 'node:stream';
import { fileURLToPath } from 'node:url';
import { createMuseNodeServer } from '../server.mjs';

const TOKEN = 'test-token-placeholder';

async function createHarness(t, options = {}) {
  const homeDir = await fs.mkdtemp(path.join(os.tmpdir(), 'muse-node-test-'));
  const app = createMuseNodeServer({
    homeDir,
    token: TOKEN,
    packs: ['core'],
    logger: { info() {}, warn() {}, error() {} },
    browserIdleMs: 60000,
    ...options,
  });
  const address = await app.start(0);
  t.after(async () => {
    await app.stop();
    await fs.rm(homeDir, { recursive: true, force: true });
  });
  return { app, homeDir, port: address.port, base: 'http://127.0.0.1:' + address.port };
}

async function request(base, method, pathName, options = {}) {
  const headers = {};
  if (options.token !== null) headers.authorization = 'Bearer ' + (options.token || TOKEN);
  let body = options.body;
  if (body !== undefined && !(body instanceof Uint8Array) && typeof body !== 'string') {
    headers['content-type'] = 'application/json';
    body = JSON.stringify(body);
  }
  Object.assign(headers, options.headers || {});
  const response = await fetch(base + pathName, { method, headers, body });
  const text = await response.text();
  let json = null;
  try {
    json = JSON.parse(text);
  } catch {
    json = null;
  }
  return { status: response.status, json, text, headers: response.headers };
}

function materialDevice() {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  const der = publicKey.export({ type: 'spki', format: 'der' });
  return {
    fingerprint: crypto.createHash('sha256').update(der).digest('hex'),
    proof(message) {
      return {
        'x-muse-material-key': der.toString('base64'),
        'x-muse-material-signature': crypto.sign('sha256', Buffer.from(message), privateKey).toString('base64'),
      };
    },
  };
}

function materialDelivery(sender, recipient, bytes) {
  const sha256 = crypto.createHash('sha256').update(bytes).digest('hex');
  const mailbox = '/material-sync/' + recipient.fingerprint;
  return {
    sha256,
    mailbox,
    route: mailbox + '/' + sha256,
    headers: {
      'content-type': 'application/x-muse-material',
      'x-muse-material-bytes': String(bytes.length),
      ...sender.proof(`muse-material-sync-v1\n${recipient.fingerprint}\n${sha256}\n${bytes.length}`),
    },
  };
}

test('signed material sync keeps one verified delivery and a durable recipient acknowledgement', async (t) => {
  const { app, base, homeDir } = await createHarness(t);
  const sender = materialDevice();
  const recipient = materialDevice();
  const another = materialDevice();
  const bytes = Buffer.from([0, 1, 5, 137, 255, 1]);
  const envelope = materialDelivery(sender, recipient, bytes);
  const upload = () => request(base, 'PUT', envelope.route, { headers: envelope.headers, body: bytes });
  assert.equal((await upload()).json.code, 'MATERIAL_SYNC_DISABLED');
  await fs.writeFile(path.join(app.dataDir, 'accept-material-sync'), '');
  assert.equal((await request(base, 'GET', envelope.mailbox, { token: null })).status, 401);
  const concurrent = await Promise.all([upload(), upload()]);
  const expected = { recipient: recipient.fingerprint, sender: sender.fingerprint, sha256: envelope.sha256, bytes: bytes.length };
  assert.deepEqual(concurrent.map(item => item.json), [expected, expected]);
  const saved = path.join(app.dataDir, 'material-sync', recipient.fingerprint, envelope.sha256);
  assert.deepEqual(await fs.readdir(path.dirname(saved)), [envelope.sha256]);
  assert.deepEqual(await fs.readFile(path.join(saved, 'package.muse-material')), bytes);
  assert.deepEqual((await request(base, 'GET', envelope.mailbox)).json.deliveries, [expected]);
  assert.deepEqual((await request(base, 'GET', '/material-sync/' + another.fingerprint)).json.deliveries, []);
  const response = await fetch(base + envelope.route, { headers: { authorization: 'Bearer ' + TOKEN } });
  assert.equal(response.headers.get('content-type'), 'application/x-muse-material');
  assert.equal(response.headers.get('content-length'), String(bytes.length));
  assert.deepEqual(Buffer.from(await response.arrayBuffer()), bytes);
  const ack = `muse-material-sync-ack-v1\n${recipient.fingerprint}\n${envelope.sha256}`;
  assert.equal((await request(base, 'POST', envelope.route + '/ack', { headers: sender.proof(ack) })).status, 403);
  assert.equal((await request(base, 'POST', envelope.route + '/ack', { headers: recipient.proof(ack) })).json.received, true);
  assert.deepEqual((await request(base, 'GET', envelope.mailbox)).json.deliveries, []);

  await app.stop();
  const restarted = createMuseNodeServer({ homeDir, token: TOKEN });
  const address = await restarted.start(0);
  try {
    const restartedUrl = 'http://127.0.0.1:' + address.port;
    assert.deepEqual((await request(restartedUrl, 'PUT', envelope.route, { headers: envelope.headers, body: bytes })).json, expected);
    assert.deepEqual((await request(restartedUrl, 'GET', envelope.mailbox)).json.deliveries, []);
    assert.equal((await request(restartedUrl, 'POST', envelope.route + '/ack', { headers: recipient.proof(ack) })).json.received, true);
    assert.deepEqual(await fs.readFile(path.join(saved, 'package.muse-material')), bytes);
  } finally {
    await restarted.stop();
  }
});

test('material sync rejects redirected identity, a conflicting sender, interrupted bytes and damaged data', async (t) => {
  const { app, base } = await createHarness(t);
  const sender = materialDevice();
  const recipient = materialDevice();
  const another = materialDevice();
  const bytes = Buffer.from('archive body');
  const envelope = materialDelivery(sender, recipient, bytes);
  const permission = path.join(app.dataDir, 'accept-material-sync');
  await fs.writeFile(permission, '');
  const wrongRoute = '/material-sync/' + another.fingerprint + '/' + envelope.sha256;
  assert.equal((await request(base, 'PUT', wrongRoute, { headers: envelope.headers, body: bytes })).json.code, 'MATERIAL_SYNC_SIGNATURE');
  assert.equal((await request(base, 'PUT', envelope.route, { headers: envelope.headers, body: Buffer.alloc(bytes.length) })).json.code, 'HANDOFF_INTEGRITY');

  await new Promise((resolve, reject) => {
    const outgoing = http.request(base + envelope.route, {
      method: 'PUT', headers: { ...envelope.headers, authorization: 'Bearer ' + TOKEN, 'content-length': bytes.length },
    });
    outgoing.once('error', error => error.code === 'ECONNRESET' ? resolve() : reject(error));
    outgoing.write(bytes.subarray(0, 3), () => outgoing.destroy());
  });
  assert.deepEqual((await request(base, 'GET', envelope.mailbox)).json.deliveries, []);
  assert.equal((await request(base, 'PUT', envelope.route, { headers: envelope.headers, body: bytes })).status, 200);
  const conflict = materialDelivery(another, recipient, bytes);
  assert.equal((await request(base, 'PUT', conflict.route, { headers: conflict.headers, body: bytes })).json.code, 'MATERIAL_SYNC_CONFLICT');
  const saved = path.join(app.dataDir, 'material-sync', recipient.fingerprint, envelope.sha256);
  await fs.writeFile(path.join(saved, 'package.muse-material'), Buffer.alloc(bytes.length));
  assert.equal((await request(base, 'GET', envelope.route)).json.code, 'MATERIAL_SYNC_CONFLICT');
  await fs.writeFile(path.join(saved, 'receipt.json'), 'invalid receipt');
  assert.deepEqual((await request(base, 'GET', envelope.mailbox)).json.deliveries, []);
  await fs.unlink(permission);
  assert.equal((await request(base, 'GET', envelope.mailbox)).json.code, 'MATERIAL_SYNC_DISABLED');
});

test('material sync returns a cursor across pages even when acknowledged deliveries precede new packages', async (t) => {
  const { app, base } = await createHarness(t);
  const sender = materialDevice();
  const recipient = materialDevice();
  await fs.writeFile(path.join(app.dataDir, 'accept-material-sync'), '');
  const deliveries = Array.from({ length: 49 }, (_, index) => {
    const data = Buffer.from('fixture ' + index);
    return { ...materialDelivery(sender, recipient, data), bytes: data };
  }).sort((left, right) => left.sha256.localeCompare(right.sha256));
  for (const envelope of deliveries) {
    assert.equal((await request(base, 'PUT', envelope.route, { headers: envelope.headers, body: envelope.bytes })).status, 200);
  }
  const first = deliveries[0];
  const ack = recipient.proof(`muse-material-sync-ack-v1\n${recipient.fingerprint}\n${first.sha256}`);
  assert.equal((await request(base, 'POST', first.route + '/ack', { headers: ack })).status, 200);
  const page = (await request(base, 'GET', first.mailbox)).json;
  assert.equal(page.deliveries.length, 47);
  assert.equal(page.next, deliveries[47].sha256);
  const tail = (await request(base, 'GET', first.mailbox + '?after=' + page.next)).json;
  assert.deepEqual(tail.deliveries.map(item => item.sha256), [deliveries[48].sha256]);
  assert.equal(tail.next, null);
});

test('handoffs require receiver opt-in and publish one verified copy across concurrent retries', async (t) => {
  const { app, base, homeDir } = await createHarness(t);
  const bytes = Buffer.from('preserved original');
  const hash = crypto.createHash('sha256').update(bytes).digest('hex');
  const deliveryId = 'a'.repeat(64);
  const route = '/handoffs/' + deliveryId;
  const destination = route + '?' + new URLSearchParams({ title: '课程.pdf', sha256: hash });

  assert.equal((await request(base, 'POST', route)).json.code, 'HANDOFF_REFUSED');
  assert.equal((await request(base, 'PUT', destination, { body: bytes })).json.code, 'HANDOFF_REFUSED');
  assert.equal((await request(base, 'GET', route)).json.code, 'HANDOFF_NOT_FOUND');
  await fs.writeFile(path.join(app.dataDir, 'accept-handoffs'), '');
  assert.deepEqual((await request(base, 'POST', route)).json, { deliveryId, ready: true, maxBytes: 128 * 1024 * 1024 });
  assert.equal((await request(base, 'PUT', destination, { body: bytes, token: null })).status, 401);
  assert.equal((await request(base, 'PUT', destination, { body: Buffer.from('tampered') })).json.code, 'HANDOFF_INTEGRITY');
  const deliveries = await Promise.all(Array.from({ length: 6 }, () => request(base, 'PUT', destination, { body: bytes })));
  assert.ok(deliveries.every((delivery) => delivery.status === 200));
  const receipt = (await request(base, 'GET', route)).json;
  assert.deepEqual(receipt, deliveries[0].json);
  assert.equal(receipt.sha256, hash);
  assert.deepEqual(await fs.readFile(path.join(app.workspaceDir, receipt.path)), bytes);
  assert.deepEqual(await fs.readdir(path.join(app.workspaceDir, 'muse-inbox')), [deliveryId]);
  const replacement = route + '?' + new URLSearchParams({ title: 'another.pdf', sha256: hash });
  assert.equal((await request(base, 'PUT', replacement, { body: bytes })).json.code, 'HANDOFF_CONFLICT');
  await fs.unlink(path.join(app.dataDir, 'accept-handoffs'));
  assert.equal((await request(base, 'PUT', destination, { body: bytes })).json.code, 'HANDOFF_REFUSED');
  assert.deepEqual((await request(base, 'GET', route)).json, receipt);

  await app.stop();
  const restarted = createMuseNodeServer({ homeDir, token: TOKEN });
  const address = await restarted.start(0);
  try {
    assert.deepEqual((await request('http://127.0.0.1:' + address.port, 'GET', route)).json, receipt);
  } finally {
    await restarted.stop();
  }
});

test('handoff with interrupted request body stays unpublished and can be retried', async (t) => {
  const { app, base } = await createHarness(t);
  await fs.writeFile(path.join(app.dataDir, 'accept-handoffs'), '');
  const bytes = Buffer.from('original after reconnect');
  const sha256 = crypto.createHash('sha256').update(bytes).digest('hex');
  const route = '/handoffs/' + 'b'.repeat(64);
  const destination = route + '?' + new URLSearchParams({ title: 'file.txt', sha256 });
  await new Promise((resolve, reject) => {
    const outgoing = http.request(base + destination, {
      method: 'PUT',
      headers: { authorization: 'Bearer ' + TOKEN, 'content-length': bytes.length },
    });
    outgoing.once('error', (error) => {
      if (error.code === 'ECONNRESET') resolve();
      else reject(error);
    });
    outgoing.write(bytes.subarray(0, 3), () => outgoing.destroy());
  });
  assert.equal((await request(base, 'GET', route)).json.code, 'HANDOFF_NOT_FOUND');
  assert.equal((await request(base, 'PUT', destination, { body: bytes })).status, 200);
  const receipt = (await request(base, 'GET', route)).json;
  await fs.writeFile(path.join(app.workspaceDir, receipt.path), 'altered');
  assert.equal((await request(base, 'GET', route)).json.code, 'HANDOFF_CONFLICT');
});

test('streamed handoff accepts files above the legacy limit and verifies the saved bytes', async (t) => {
  const { app, base } = await createHarness(t);
  await fs.writeFile(path.join(app.dataDir, 'accept-handoffs'), '');
  const chunk = Buffer.alloc(64 * 1024, 42);
  const chunks = 193;
  const digest = crypto.createHash('sha256');
  for (let i = 0; i < chunks; i++) digest.update(chunk);
  const sha256 = digest.digest('hex');
  const route = '/handoffs/' + 'c'.repeat(64);
  const destination = base + route + '?' + new URLSearchParams({ title: 'scan.pdf', sha256 });
  const upload = () => fetch(destination, {
    method: 'PUT',
    duplex: 'half',
    headers: { authorization: 'Bearer ' + TOKEN, 'content-length': String(chunks * chunk.length) },
    body: Readable.from((function* () { for (let i = 0; i < chunks; i++) yield chunk; })()),
  });
  const response = await upload();
  assert.equal(response.status, 200);
  const receipt = await response.json();
  assert.equal(receipt.bytes, chunks * chunk.length);
  assert.equal(receipt.sha256, sha256);
  assert.deepEqual((await request(base, 'GET', route)).json, receipt);
  assert.deepEqual(await (await upload()).json(), receipt);
  assert.deepEqual(await fs.readdir(path.join(app.workspaceDir, 'muse-inbox')), [receipt.deliveryId]);
});

test('declining a streamed handoff mid-transfer discards staging and receipt', async (t) => {
  const { app, base } = await createHarness(t);
  const permission = path.join(app.dataDir, 'accept-handoffs');
  await fs.writeFile(permission, '');
  const chunk = Buffer.alloc(64 * 1024, 17);
  const chunks = 176;
  const digest = crypto.createHash('sha256');
  for (let i = 0; i < chunks; i++) digest.update(chunk);
  const route = '/handoffs/' + 'd'.repeat(64);
  const destination = base + route + '?' + new URLSearchParams({ title: 'blocked.pdf', sha256: digest.digest('hex') });
  const inbox = path.join(app.workspaceDir, 'muse-inbox');
  const response = await fetch(destination, {
    method: 'PUT',
    duplex: 'half',
    headers: { authorization: 'Bearer ' + TOKEN, 'content-length': String(chunks * chunk.length) },
    body: Readable.from((async function* () {
      yield chunk;
      await waitFor(async () => (await fs.readdir(inbox).catch(() => [])).some((name) => name.startsWith('.incoming-')));
      await fs.unlink(permission);
      for (let i = 1; i < chunks; i++) yield chunk;
    })()),
  });
  assert.equal(response.status, 403);
  assert.equal((await response.json()).code, 'HANDOFF_REFUSED');
  assert.equal((await request(base, 'GET', route)).json.code, 'HANDOFF_NOT_FOUND');
  assert.deepEqual(await fs.readdir(inbox), []);
});

async function deliverFixture(app, base, bytes, title) {
  await fs.writeFile(path.join(app.dataDir, 'accept-handoffs'), '');
  const id = crypto.randomBytes(32).toString('hex');
  const sha256 = crypto.createHash('sha256').update(bytes).digest('hex');
  const route = '/handoffs/' + id;
  const uploaded = await request(base, 'PUT', route + '?' + new URLSearchParams({ title, sha256 }), { body: bytes });
  assert.equal(uploaded.status, 200);
  return { route, receipt: uploaded.json };
}

async function makeOfficeFixture(app, entries) {
  const target = path.join(app.dataDir, 'fixture.zip');
  const program = [
    'import json, sys',
    'from zipfile import ZipFile, ZIP_DEFLATED',
    'with ZipFile(sys.argv[1], "w", compression=ZIP_DEFLATED) as output:',
    '    for name, value in json.loads(sys.argv[2]).items():',
    '        output.writestr(name, value)',
  ].join('\n');
  for (const python of app.pythonCandidates()) {
    const result = await app.runCommandCapture(python, ['-I', '-c', program, target, JSON.stringify(entries)]);
    if (result.code === 0) return fs.readFile(target);
  }
  return null;
}

test('handoff documents index sparse sheets and check the original before download', async (t) => {
  const { app, base } = await createHarness(t);
  const sheet = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main';
  const relationship = 'http://schemas.openxmlformats.org/officeDocument/2006/relationships';
  const entries = {
    'xl/workbook.xml': `<workbook xmlns="${sheet}" xmlns:r="${relationship}"><sheets><sheet name="Costs" r:id="rId1"/>
      <sheet name="Private" state="hidden" r:id="rId2"/></sheets></workbook>`,
    'xl/_rels/workbook.xml.rels': `<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
      <Relationship Id="rId1" Type="${relationship}/worksheet" Target="worksheets/sheet1.xml"/>
      <Relationship Id="rId2" Type="${relationship}/worksheet" Target="worksheets/sheet2.xml"/></Relationships>`,
    'xl/sharedStrings.xml': `<sst xmlns="${sheet}"><si><r><t>Cafe</t></r><r><t> budget</t></r></si></sst>`,
    'xl/worksheets/sheet1.xml': `<worksheet xmlns="${sheet}"><sheetData><row r="7">
      <c r="B7" t="s"><v>0</v></c><c r="G7"><f>8+5</f><v>13</v></c></row></sheetData></worksheet>`,
    'xl/worksheets/sheet2.xml': `<worksheet xmlns="${sheet}"><sheetData><row r="1">
      <c r="A1" t="inlineStr"><is><t>Hidden entry</t></is></c></row></sheetData></worksheet>`,
  };
  const fixture = await makeOfficeFixture(app, entries);
  if (!fixture) return t.skip('Python is unavailable');
  const { route, receipt } = await deliverFixture(app, base, fixture, 'costs.xlsx');
  const processing = route + '/documents/index';
  assert.equal((await request(base, 'POST', processing, { token: null })).status, 401);
  assert.equal((await request(base, 'POST', processing)).status, 202);
  const ready = await waitFor(async () => {
    const { json } = await request(base, 'GET', processing);
    if (json?.status === 'FAILED') assert.fail(json.code);
    return json?.status === 'READY' ? json : null;
  });
  assert.equal(ready.result.sourceSha256, receipt.sha256);
  const result = await request(base, 'GET', processing + '/file');
  assert.equal(result.status, 200);
  assert.match(result.text, /Costs · B7:G7/);
  assert.match(result.text, /B7 · Cafe budget/);
  assert.match(result.text, /G7 · 13/);
  assert.doesNotMatch(result.text, /Hidden entry/);
  assert.equal(crypto.createHash('sha256').update(result.text).digest('hex'), ready.result.sha256);
  assert.deepEqual((await request(base, 'POST', processing)).json, ready);
  await fs.writeFile(path.join(app.workspaceDir, receipt.path), 'changed input');
  assert.equal((await request(base, 'GET', processing + '/file')).json.code, 'HANDOFF_CONFLICT');
});

test('handoff documents index original Word paragraphs and reject an oversized XML entry', async (t) => {
  const { app, base } = await createHarness(t);
  const namespace = 'http://schemas.openxmlformats.org/wordprocessingml/2006/main';
  const key = 'word/document.xml';
  const word = { [key]: `<w:document xmlns:w="${namespace}"><w:body>
    <w:p/><w:tbl><w:tr><w:tc><w:p><w:r><w:t>Table text</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
    <w:p><w:r><w:t>&lt;review&gt;</w:t></w:r></w:p>
    </w:body></w:document>` };
  const fixture = await makeOfficeFixture(app, word);
  if (!fixture) return t.skip('Python is unavailable');
  const { route } = await deliverFixture(app, base, fixture, 'notes.docx');
  const processing = route + '/documents/index';
  assert.equal((await request(base, 'POST', processing)).status, 202);
  await waitFor(async () => (await request(base, 'GET', processing)).json.status === 'READY');
  const result = await request(base, 'GET', processing + '/file');
  assert.match(result.text, /## Paragraph 2\s+Table text/);
  assert.match(result.text, /## Paragraph 3\s+&lt;review&gt;/);

  // Generate a large member inside the fixture rather than sending an oversized CLI argument.
  const target = path.join(app.dataDir, 'huge-fixture.docx');
  const program = [
    'import sys',
    'from zipfile import ZipFile, ZIP_DEFLATED',
    'with ZipFile(sys.argv[1], "w", compression=ZIP_DEFLATED) as output:',
    '    output.writestr("word/document.xml", "A" * (12 * 1024 * 1024 + 1))',
  ].join('\n');
  let created = false;
  for (const python of app.pythonCandidates()) {
    const { code } = await app.runCommandCapture(python, ['-I', '-c', program, target]);
    if (code === 0) {
      created = true;
      break;
    }
  }
  assert.ok(created);
  const large = await deliverFixture(app, base, await fs.readFile(target), 'large.docx');
  const largeRoute = large.route + '/documents/index';
  assert.equal((await request(base, 'POST', largeRoute)).status, 202);
  const failed = await waitFor(async () => {
    const state = (await request(base, 'GET', largeRoute)).json;
    return state.status === 'FAILED' ? state : null;
  });
  assert.equal(failed.code, 'DOC_INPUT_LIMIT');
  assert.equal((await request(base, 'GET', largeRoute + '/file')).status, 404);
});

function rasterPdf(image) {
  const commands = 'q 256 0 0 256 0 0 cm /Scan Do Q';
  const objects = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Kids [3 0 R] /Count 1 >>',
    '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 256 256] /Resources << /XObject << /Scan 5 0 R >> >> /Contents 4 0 R >>',
    `<< /Length ${commands.length} >>\nstream\n${commands}\nendstream`,
    Buffer.concat([
      Buffer.from(`<< /Type /XObject /Subtype /Image /Width 256 /Height 256 /BitsPerComponent 8 /ColorSpace /DeviceGray /Length ${image.length} >>\nstream\n`),
      image,
      Buffer.from('\nendstream'),
    ]),
  ];
  const parts = [Buffer.from('%PDF-1.5\n%\xe2\xe3\xcf\xd3\n', 'latin1')];
  let offset = parts[0].length;
  const offsets = [];
  for (let i = 0; i < objects.length; i++) {
    offsets.push(offset);
    const object = Buffer.concat([Buffer.from(`${i + 1} 0 obj\n`), Buffer.from(objects[i]), Buffer.from('\nendobj\n')]);
    parts.push(object);
    offset += object.length;
  }
  const xref = offsets.map((pos) => `${String(pos).padStart(10, '0')} 00000 n \n`).join('');
  parts.push(Buffer.from(`xref\n0 6\n0000000000 65535 f \n${xref}trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n${offset}\n%%EOF\n`));
  return Buffer.concat(parts);
}

test('handoff document compresses a scanned PDF losslessly with qpdf', async (t) => {
  const { app, base } = await createHarness(t);
  const tool = await app.runCommandCapture('qpdf', ['--version']);
  if (tool.code === 127) return t.skip('qpdf is not installed');
  assert.equal(tool.code, 0);
  const image = Buffer.alloc(256 * 256, 65);
  image.fill(74, 4096, 8192);
  const original = rasterPdf(image);
  const { route, receipt } = await deliverFixture(app, base, original, 'scan.pdf');
  const processing = route + '/documents/compress';
  assert.equal((await request(base, 'POST', processing)).status, 202);
  const ready = await waitFor(async () => {
    const state = (await request(base, 'GET', processing)).json;
    if (state?.status === 'FAILED') assert.fail(state.code);
    return state?.status === 'READY' ? state : null;
  });
  assert.ok(ready.result.bytes < original.length);
  const response = await fetch(base + processing + '/file', { headers: { authorization: 'Bearer ' + TOKEN } });
  assert.equal(response.status, 200);
  const copy = Buffer.from(await response.arrayBuffer());
  assert.equal(copy.length, ready.result.bytes);
  assert.equal(crypto.createHash('sha256').update(copy).digest('hex'), ready.result.sha256);
  const download = path.join(app.dataDir, 'download.pdf');
  await fs.writeFile(download, copy);
  assert.equal((await app.runCommandCapture('qpdf', ['--check', download])).code, 0);
  const pages = await app.runCommandCapture('qpdf', ['--show-pages', '--with-images', download]);
  const imageObject = /\/Scan:\s+(\d+)\s+\d+\s+R/.exec(pages.output);
  assert.ok(imageObject, pages.output);
  const decoded = await app.runCommandCapture('qpdf', ['--show-object=' + imageObject[1], '--filtered-stream-data', download]);
  assert.equal(decoded.code, 0);
  assert.deepEqual(Buffer.from(decoded.output), image);
  assert.deepEqual(await fs.readFile(path.join(app.workspaceDir, receipt.path)), original);
});

test('handoff document cancellation stops processing before publishing', async (t) => {
  const { app, base } = await createHarness(t);
  const { route, receipt } = await deliverFixture(app, base, Buffer.from('%PDF-1.7 sample input'), 'cancel.pdf');
  let commands = 0;
  const runCommand = app.runCommandCapture.bind(app);
  app.runCommandCapture = (command, args, options) => {
    commands++;
    assert.equal(command, 'qpdf');
    // A local waiting process lets the server exercise its real cancellation handler.
    return runCommand(process.execPath, ['-e', 'setInterval(() => {}, 1000)'], options);
  };
  const processing = route + '/documents/compress';
  assert.equal((await request(base, 'POST', processing)).status, 202);
  await waitFor(() => commands > 0);
  assert.equal((await request(base, 'POST', processing)).json.status, 'RUNNING');
  assert.equal((await request(base, 'DELETE', processing)).json.status, 'CANCELLING');
  await waitFor(async () => (await request(base, 'GET', processing)).json.status === 'CANCELLED');
  assert.equal(commands, 1);
  assert.equal((await request(base, 'GET', processing + '/file')).json.code, 'DOC_NO_RESULT');
  assert.deepEqual(await fs.readFile(path.join(app.workspaceDir, receipt.path)), Buffer.from('%PDF-1.7 sample input'));
});

async function waitFor(check, timeoutMs = 5000) {
  const started = Date.now();
  for (;;) {
    const value = await check();
    if (value) return value;
    if (Date.now() - started > timeoutMs) throw new Error('waitFor timeout');
    await new Promise((resolve) => setTimeout(resolve, 25));
  }
}

test('ACP keeps turns in one authorized stdio session and supports exact cancel and close', async (t) => {
  const { app, base } = await createHarness(t);
  const session = '/acp/sessions/' + crypto.randomUUID();
  const fixture = fileURLToPath(new URL('./fixtures/acp-fixture.mjs', import.meta.url));
  const newTurn = () => session + '/turns/' + crypto.randomUUID();
  await fs.writeFile(path.join(app.dataDir, 'acp-agent.json'), JSON.stringify({ executable: process.execPath, args: [fixture] }));
  assert.equal((await request(base, 'GET', '/health')).json.acpAvailable, true);
  assert.equal((await request(base, 'PUT', session, { token: null })).status, 401);
  await request(base, 'PUT', session);
  const ready = await waitFor(async () => {
    const info = (await request(base, 'GET', session)).json;
    return info.state === 'ready' && info;
  });
  assert.equal(ready.agent, 'fixture');
  const first = newTurn();
  assert.equal((await request(base, 'PUT', first, { body: { prompt: 'first' } })).status, 200);
  const complete = await waitFor(async () => {
    const info = (await request(base, 'GET', first)).json;
    return info.state === 'completed' && info;
  });
  assert.equal(complete.text, 'turn 1: first');
  assert.deepEqual((await request(base, 'PUT', first, { body: { prompt: 'first' } })).json, complete);
  assert.equal((await request(base, 'PUT', first, { body: { prompt: 'different' } })).json.code, 'ACP_TURN_CONFLICT');

  const second = newTurn();
  await request(base, 'PUT', second, { body: { prompt: 'wait for cancel' } });
  assert.equal((await request(base, 'PUT', newTurn(), { body: { prompt: 'another' } })).json.code, 'ACP_TURN_ACTIVE');
  assert.equal((await request(base, 'POST', first + '/cancel')).json.state, 'completed');
  assert.equal((await request(base, 'POST', second + '/cancel')).json.state, 'cancelling');
  await waitFor(async () => (await request(base, 'GET', second)).json.state === 'cancelled');

  const third = newTurn();
  await request(base, 'PUT', third, { body: { prompt: 'check permissions' } });
  await waitFor(async () => (await request(base, 'GET', third)).json.state === 'completed');
  const fourth = newTurn();
  await request(base, 'PUT', fourth, { body: { prompt: 'after' } });
  const followup = await waitFor(async () => {
    const info = (await request(base, 'GET', fourth)).json;
    return info.state === 'completed' && info;
  });
  assert.equal(followup.text, 'turn 4: after');
  assert.equal((await request(base, 'DELETE', session)).json.state, 'closed');
  assert.equal((await request(base, 'GET', session)).status, 404);
});

test('ACP rejects unconfigured nodes and unsupported protocol versions before prompting', async (t) => {
  const { app, base } = await createHarness(t);
  const unavailable = '/acp/sessions/' + crypto.randomUUID();
  await request(base, 'PUT', unavailable);
  await waitFor(async () => (await request(base, 'GET', unavailable)).json.issue === 'ACP_NOT_CONFIGURED');
  const fixture = fileURLToPath(new URL('./fixtures/acp-fixture.mjs', import.meta.url));
  await fs.writeFile(path.join(app.dataDir, 'acp-agent.json'), JSON.stringify({
    executable: process.execPath, args: [fixture, '--unsupported'],
  }));
  const incompatible = '/acp/sessions/' + crypto.randomUUID();
  await request(base, 'PUT', incompatible);
  await waitFor(async () => (await request(base, 'GET', incompatible)).json.issue === 'ACP_PROTOCOL_VERSION');
  const blocked = await request(base, 'PUT', incompatible + '/turns/' + crypto.randomUUID(), { body: { prompt: 'test' } });
  assert.equal(blocked.json.code, 'ACP_NOT_READY');
});

function encodeClientFrame(text) {
  const data = Buffer.from(text, 'utf8');
  const mask = crypto.randomBytes(4);
  let header;
  if (data.length < 126) {
    header = Buffer.alloc(2);
    header[0] = 0x81;
    header[1] = 0x80 | data.length;
  } else if (data.length < 65536) {
    header = Buffer.alloc(4);
    header[0] = 0x81;
    header[1] = 0x80 | 126;
    header.writeUInt16BE(data.length, 2);
  } else {
    header = Buffer.alloc(10);
    header[0] = 0x81;
    header[1] = 0x80 | 127;
    header.writeBigUInt64BE(BigInt(data.length), 2);
  }
  const masked = Buffer.from(data);
  for (let index = 0; index < masked.length; index += 1) masked[index] ^= mask[index % 4];
  return Buffer.concat([header, mask, masked]);
}

function createClientFrameParser(onMessage) {
  let buffer = Buffer.alloc(0);
  return (chunk) => {
    buffer = buffer.length === 0 ? Buffer.from(chunk) : Buffer.concat([buffer, chunk]);
    for (;;) {
      if (buffer.length < 2) return;
      const first = buffer[0];
      const second = buffer[1];
      const opcode = first & 0x0f;
      let length = second & 0x7f;
      let offset = 2;
      if (length === 126) {
        if (buffer.length < 4) return;
        length = buffer.readUInt16BE(2);
        offset = 4;
      } else if (length === 127) {
        if (buffer.length < 10) return;
        length = buffer.readUInt32BE(2) * 2 ** 32 + buffer.readUInt32BE(6);
        offset = 10;
      }
      if ((second & 0x80) !== 0) {
        if (buffer.length < offset + 4) return;
        offset += 4;
      }
      if (buffer.length < offset + length) return;
      const data = Buffer.from(buffer.subarray(offset, offset + length));
      buffer = buffer.subarray(offset + length);
      if (opcode === 0x1) onMessage(data.toString('utf8'));
      if (opcode === 0x8) {
        onMessage(JSON.stringify({ type: 'ws-close' }));
        return;
      }
    }
  };
}

function connectWebSocket(url, token) {
  return new Promise((resolve, reject) => {
    const target = new URL(url);
    const key = crypto.randomBytes(16).toString('base64');
    const req = http.request({
      hostname: target.hostname,
      port: target.port,
      path: target.pathname + target.search,
      method: 'GET',
      headers: {
        Connection: 'Upgrade',
        Upgrade: 'websocket',
        'Sec-WebSocket-Version': '13',
        'Sec-WebSocket-Key': key,
        Authorization: 'Bearer ' + token,
      },
    });
    req.on('upgrade', (response, socket, head) => {
      const messages = [];
      const waiters = [];
      const deliver = (message) => {
        for (let index = 0; index < waiters.length; index += 1) {
          if (waiters[index].predicate(message)) {
            const waiter = waiters.splice(index, 1)[0];
            clearTimeout(waiter.timer);
            waiter.resolve(message);
            return;
          }
        }
        messages.push(message);
      };
      const parser = createClientFrameParser((text) => {
        let message;
        try {
          message = JSON.parse(text);
        } catch {
          message = { type: 'raw', text };
        }
        deliver(message);
      });
      socket.on('data', parser);
      if (head && head.length > 0) parser(head);
      resolve({
        socket,
        messages,
        waitFor(predicate, timeoutMs = 8000) {
          const existing = messages.find(predicate);
          if (existing) return Promise.resolve(existing);
          return new Promise((resolveWait, rejectWait) => {
            const timer = setTimeout(() => rejectWait(new Error('websocket wait timeout')), timeoutMs);
            waiters.push({ predicate, resolve: resolveWait, timer });
          });
        },
        send(payload) {
          socket.write(encodeClientFrame(JSON.stringify(payload)));
        },
        close() {
          socket.destroy();
        },
      });
    });
    req.on('response', (response) => {
      response.resume();
      reject(new Error('websocket upgrade rejected with ' + response.statusCode));
    });
    req.on('error', reject);
    req.end();
  });
}

test('GET /health requires the Bearer token and reports node facts', async (t) => {
  const { base } = await createHarness(t);

  const anonymous = await request(base, 'GET', '/health', { token: null });
  assert.equal(anonymous.status, 401);
  assert.equal(anonymous.json.ok, false);
  assert.equal(anonymous.json.code, 'AUTH_REQUIRED');

  const wrong = await request(base, 'GET', '/health', { token: 'wrong-token' });
  assert.equal(wrong.status, 401);

  const ping = await request(base, 'GET', '/ping', { token: null });
  assert.equal(ping.status, 200);
  assert.equal(ping.json.ok, true);

  const health = await request(base, 'GET', '/health');
  assert.equal(health.status, 200);
  assert.equal(health.json.ok, true);
  assert.equal(health.json.nodeVersion, process.version);
  assert.equal(typeof health.json.pythonVersion, 'string');
  assert.equal(typeof health.json.cpuPercent, 'number');
  assert.equal(typeof health.json.memUsedMb, 'number');
  assert.equal(typeof health.json.memTotalMb, 'number');
  assert.equal(typeof health.json.diskFreeMb, 'number');
  assert.deepEqual(health.json.packs, ['core']);
  assert.equal(health.json.runningJobs, 0);
  assert.equal(health.json.outboxCount, 0);
});

test('POST /exec streams stdout, stderr and exit frames over WebSocket', async (t) => {
  const { base, port } = await createHarness(t);
  const runId = 'run-stream-' + Date.now();
  const started = await request(base, 'POST', '/exec', {
    body: {
      runId,
      kind: 'node',
      code: "console.log('stdout-line'); console.error('stderr-line');",
      cwd: '~/muse-workspace',
      timeoutSec: 30,
    },
  });
  assert.equal(started.status, 200);
  assert.equal(started.json.ok, true);
  assert.equal(started.json.runId, runId);
  assert.equal(started.json.status, 'running');

  const ws = await connectWebSocket('ws://127.0.0.1:' + port + '/exec/' + encodeURIComponent(runId), TOKEN);
  t.after(() => ws.close());
  const stdoutFrame = await ws.waitFor((message) => message.type === 'stdout' && String(message.text).includes('stdout-line'));
  assert.match(stdoutFrame.text, /stdout-line/);
  const stderrFrame = await ws.waitFor((message) => message.type === 'stderr' && String(message.text).includes('stderr-line'));
  assert.match(stderrFrame.text, /stderr-line/);
  const exitFrame = await ws.waitFor((message) => message.type === 'exit');
  assert.equal(exitFrame.exitCode, 0);
});

test('exec resumes after its last consumed sequence and retains terminal status', async (t) => {
  const { base, port } = await createHarness(t);
  const runId = 'resume-output';
  const started = await request(base, 'POST', '/exec', {
    body: { runId, kind: 'node', code: "console.log('first'); setTimeout(() => console.log('second'), 300)" },
  });
  assert.equal(started.status, 200);
  const url = 'ws://127.0.0.1:' + port + '/exec/' + runId;
  const first = await connectWebSocket(url, TOKEN);
  t.after(() => first.close());
  const consumed = await first.waitFor((frame) => frame.type === 'stdout');
  first.close();
  assert.equal(consumed.text, 'first\n');

  const resumed = await connectWebSocket(url + '?after=' + consumed.seq, TOKEN);
  t.after(() => resumed.close());
  const terminal = await resumed.waitFor((frame) => frame.type === 'exit');
  assert.equal(terminal.exitCode, 0);
  assert.deepEqual(resumed.messages.filter((frame) => frame.type === 'stdout').map((frame) => frame.text), ['second\n']);
  const status = await request(base, 'GET', '/exec/' + runId);
  assert.deepEqual(status.json.exit, terminal);
});

test('exec reports a replay gap and preserves the terminal frame and split UTF-8 output', async (t) => {
  const { base, port } = await createHarness(t);
  const runId = 'bounded-replay';
  const code = "process.stdout.write('a'.repeat(3 * 1024 * 1024)); " +
    "process.stdout.write(Buffer.from([0xe4])); " +
    "setTimeout(() => process.stdout.write(Buffer.from([0xbd, 0xa0])), 50);";
  const started = await request(base, 'POST', '/exec', { body: { runId, kind: 'node', code } });
  assert.equal(started.status, 200);
  for (let attempt = 0; attempt < 100; attempt += 1) {
    const status = await request(base, 'GET', '/exec/' + runId);
    if (status.json.exit) break;
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  const ws = await connectWebSocket('ws://127.0.0.1:' + port + '/exec/' + runId + '?after=0', TOKEN);
  t.after(() => ws.close());
  const terminal = await ws.waitFor((frame) => frame.type === 'exit');
  assert.equal(terminal.exitCode, 0);
  assert.equal(ws.messages[0].gap, true);
  const output = ws.messages.filter((frame) => frame.type === 'stdout').map((frame) => frame.text).join('');
  assert.equal(output.endsWith('你'), true);
  assert.equal(output.includes('\ufffd'), false);
});

test('exec admission is idempotent across concurrent requests, cache eviction, and restart', async (t) => {
  const { app, base, homeDir } = await createHarness(t, { jobRetentionMs: 20 });
  const runId = 'same-admission';
  const body = {
    runId, kind: 'node',
    code: "require('node:fs').appendFileSync('admitted.txt', 'one')",
  };
  const submissions = await Promise.all([request(base, 'POST', '/exec', { body }), request(base, 'POST', '/exec', { body })]);
  assert.deepEqual(submissions.map((result) => result.status), [200, 200]);
  for (let attempt = 0; app.jobs.has(runId) && attempt < 100; attempt += 1) {
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  assert.equal(app.jobs.has(runId), false);
  const replay = await request(base, 'POST', '/exec', { body });
  assert.equal(replay.json.exit.exitCode, 0);
  const conflict = await request(base, 'POST', '/exec', { body: { ...body, code: "console.log('different')" } });
  assert.equal(conflict.status, 409);
  await app.stop();

  const reopened = createMuseNodeServer({ homeDir, token: TOKEN, packs: ['core'] });
  const address = await reopened.start(0);
  t.after(() => reopened.stop());
  const replayAfterRestart = await request('http://127.0.0.1:' + address.port, 'POST', '/exec', { body });
  assert.deepEqual(replayAfterRestart.json.exit, replay.json.exit);
  assert.equal(await fs.readFile(path.join(homeDir, 'muse-workspace', 'admitted.txt'), 'utf8'), 'one');
});

test('WS /exec accepts a cancel message for a running job', async (t) => {
  const { base, port } = await createHarness(t);
  const runId = 'run-cancel-' + Date.now();
  const started = await request(base, 'POST', '/exec', {
    body: {
      runId,
      kind: 'node',
      code: 'setInterval(() => {}, 1000);',
      cwd: '~/muse-workspace',
      timeoutSec: 60,
    },
  });
  assert.equal(started.status, 200);
  assert.equal(started.json.ok, true);

  const ws = await connectWebSocket('ws://127.0.0.1:' + port + '/exec/' + encodeURIComponent(runId), TOKEN);
  t.after(() => ws.close());
  await new Promise((resolve) => setTimeout(resolve, 100));
  ws.send({ type: 'cancel' });
  const cancelled = await ws.waitFor((message) => message.type === 'stderr' && String(message.text).includes('cancelled'));
  assert.match(cancelled.text, /cancelled/);
  const exitFrame = await ws.waitFor((message) => message.type === 'exit');
  assert.notEqual(exitFrame.exitCode, 0);
});

test('exec cancellation before admission prevents a delayed submission of the same run', async (t) => {
  const { base } = await createHarness(t);
  const runId = 'exec-cancelled-before-start';
  const route = '/exec/' + runId + '/cancel';
  assert.equal((await request(base, 'POST', route, { token: null })).status, 401);
  const stopped = await request(base, 'POST', route);
  assert.equal(stopped.status, 200);
  assert.deepEqual(stopped.json, { ok: true, runId, status: 'fenced' });
  const late = await request(base, 'POST', '/exec', {
    body: { runId, kind: 'node', code: "console.log('must not run')", timeoutSec: 10 },
  });
  assert.equal(late.status, 409);
  assert.equal(late.json.code, 'RUN_CANCELLED');
});

test('exec cancellation after admission uses the same run without needing an attached websocket', async (t) => {
  const { base, port } = await createHarness(t);
  const runId = 'exec-cancelled-after-start';
  const started = await request(base, 'POST', '/exec', {
    body: { runId, kind: 'node', code: 'setInterval(() => {}, 1000)', timeoutSec: 30 },
  });
  assert.equal(started.status, 200);
  const stop = await request(base, 'POST', '/exec/' + runId + '/cancel');
  assert.equal(stop.json.status, 'stopping');
  const ws = await connectWebSocket('ws://127.0.0.1:' + port + '/exec/' + runId, TOKEN);
  t.after(() => ws.close());
  const result = await ws.waitFor((message) => message.type === 'exit');
  assert.notEqual(result.exitCode, 0);
  const retry = await request(base, 'POST', '/exec/' + runId + '/cancel');
  assert.equal(retry.json.status, 'finished');
});

test('POST /env/ensure returns APPROVAL_REQUIRED for apt without allowSystem', async (t) => {
  const { base } = await createHarness(t);
  const response = await request(base, 'POST', '/env/ensure', {
    body: { ecosystem: 'apt', packages: ['fonts-noto-cjk'], allowSystem: false },
  });
  assert.equal(response.status, 200);
  assert.equal(response.json.ok, false);
  assert.equal(response.json.code, 'APPROVAL_REQUIRED');
  assert.equal(response.json.message, '需要用户审批系统级安装');
});

test('GET /files blocks ../ traversal outside the workspace', async (t) => {
  const { base } = await createHarness(t);
  const traversal = await request(base, 'GET', '/files?path=' + encodeURIComponent('../../etc/passwd'));
  assert.equal(traversal.status, 403);
  assert.equal(traversal.json.ok, false);
  assert.equal(traversal.json.code, 'PATH_OUT_OF_WORKSPACE');

  const encodedTraversal = await request(base, 'GET', '/files?path=' + encodeURIComponent('..\\..\\Windows\\win.ini'));
  assert.equal(encodedTraversal.status, 403);
  assert.equal(encodedTraversal.json.code, 'PATH_OUT_OF_WORKSPACE');

  const absoluteOutside = await request(base, 'GET', '/files?path=' + encodeURIComponent(path.resolve(os.tmpdir(), 'muse-outside.txt')));
  assert.equal(absoluteOutside.status, 403);
  assert.equal(absoluteOutside.json.code, 'PATH_OUT_OF_WORKSPACE');
});

test('PUT and GET /files round-trip inside the workspace', { skip: process.platform !== 'linux' }, async (t) => {
  const { base } = await createHarness(t);
  const put = await request(base, 'PUT', '/files?path=' + encodeURIComponent('notes/hello.txt'), {
    body: 'hello muse',
    headers: { 'content-type': 'text/plain' },
  });
  assert.equal(put.status, 200);
  assert.equal(put.json.ok, true);
  assert.equal(put.json.bytes, 10);

  const get = await request(base, 'GET', '/files?path=' + encodeURIComponent('notes/hello.txt'));
  assert.equal(get.status, 200);
  assert.equal(get.text, 'hello muse');
});

test('workspace reads stay bound to the opened parent during a concurrent directory rename',
  { skip: process.platform !== 'linux' }, async (t) => {
    const { app, base, homeDir } = await createHarness(t);
    const root = path.join(homeDir, 'muse-workspace');
    const directory = path.join(root, 'notes');
    const moved = path.join(root, 'renamed');
    await fs.mkdir(directory);
    await fs.writeFile(path.join(directory, 'report.txt'), 'original');
    const read = app.readWorkspaceFile.bind(app);
    app.readWorkspaceFile = async (target, parent, directoryPath) => {
      await fs.rename(directory, moved);
      await fs.mkdir(directory);
      await fs.writeFile(path.join(directory, 'report.txt'), 'replacement');
      return read(target, parent, directoryPath);
    };
    const response = await request(base, 'GET', '/files?path=notes/report.txt');
    if (response.status === 200) assert.equal(response.text, 'original');
    else assert.equal(response.json?.code, 'FILE_CHANGED');
  });

test('workspace writes refuse a replacement directory during publication', { skip: process.platform !== 'linux' }, async (t) => {
  const { app, base, homeDir } = await createHarness(t);
  const root = path.join(homeDir, 'muse-workspace');
  const directory = path.join(root, 'notes');
  const moved = path.join(root, 'renamed');
  await fs.mkdir(directory);
  await fs.writeFile(path.join(directory, 'report.txt'), 'original');
  const write = app.writeWorkspaceFile.bind(app);
  app.writeWorkspaceFile = async (target, parent, directoryPath, body) => {
    await fs.rename(directory, moved);
    await fs.mkdir(directory);
    await fs.writeFile(path.join(directory, 'report.txt'), 'replacement');
    return write(target, parent, directoryPath, body);
  };

  const response = await request(base, 'PUT', '/files?path=notes/report.txt', { body: 'new' });

  assert.equal(response.json?.code, 'FILE_CHANGED');
  assert.equal(await fs.readFile(path.join(directory, 'report.txt'), 'utf8'), 'replacement');
  assert.equal(await fs.readFile(path.join(moved, 'report.txt'), 'utf8'), 'original');
});

test('outbox records an exec result and ack consumes it', async (t) => {
  const { base } = await createHarness(t);
  const runId = 'run-outbox-' + Date.now();
  const started = await request(base, 'POST', '/exec', {
    body: {
      runId,
      kind: 'node',
      code: "console.log('outbox-event-line');",
      cwd: '~/muse-workspace',
      timeoutSec: 30,
    },
  });
  assert.equal(started.status, 200);

  const event = await waitFor(async () => {
    const list = await request(base, 'GET', '/outbox?since=0');
    assert.equal(list.status, 200);
    assert.equal(list.json.ok, true);
    return list.json.events.find((item) => item.type === 'exec' && item.runId === runId) || null;
  });
  assert.equal(event.exitCode, 0);
  assert.equal(event.status, 'completed');
  assert.match(event.fingerprint, /^sha256:[0-9a-f]{64}$/);
  assert.match(event.outputTail, /outbox-event-line/);

  const ack = await request(base, 'POST', '/outbox/ack', { body: { eventIds: [event.eventId] } });
  assert.equal(ack.status, 200);
  assert.equal(ack.json.ok, true);
  assert.equal(ack.json.acked, 1);

  const empty = await request(base, 'GET', '/outbox?since=0');
  assert.equal(empty.json.count, 0);
});

test('watcher upsert runs the script and only emits an outbox event when the fingerprint changes', async (t) => {
  const { app, base } = await createHarness(t);
  const upsert = await request(base, 'POST', '/watchers/upsert', {
    body: {
      watcherId: 'watcher-test',
      intervalMinutes: 60,
      script: "console.log('watcher-value');",
      kind: 'node',
      webhookUrl: '',
    },
  });
  assert.equal(upsert.status, 200);
  assert.equal(upsert.json.ok, true);

  const first = await app.runWatcher('watcher-test');
  assert.ok(first);
  const firstEvent = await waitFor(async () => {
    const list = await request(base, 'GET', '/outbox?since=0');
    return list.json.events.find((item) => item.type === 'watcher' && item.watcherId === 'watcher-test') || null;
  });
  assert.match(firstEvent.fingerprint, /^sha256:[0-9a-f]{64}$/);
  assert.match(firstEvent.output, /watcher-value/);

  const ack = await request(base, 'POST', '/outbox/ack', { body: { eventIds: [firstEvent.eventId] } });
  assert.equal(ack.json.acked, 1);

  await app.runWatcher('watcher-test');
  const secondList = await request(base, 'GET', '/outbox?since=0');
  assert.equal(secondList.json.count, 0);

  const deleted = await request(base, 'DELETE', '/watchers/watcher-test');
  assert.equal(deleted.status, 200);
  assert.equal(deleted.json.ok, true);
});
