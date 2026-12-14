import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { createHash, randomUUID, X509Certificate } from "node:crypto";
import { createReadStream, readdirSync, statfsSync, statSync } from "node:fs";
import { release } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { Probe } from "./runner.mjs";

const base = "/api/mobile/v2";
const executable = process.argv.slice(2).find(arg => !arg.startsWith("--"));
const photo = Buffer.from(
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
  "base64"
);

function peakWorkingSet(pid) {
  const shell = join(process.env.SystemRoot, "System32/WindowsPowerShell/v1.0/powershell.exe");
  return Number(execFileSync(shell, [
    "-NoProfile", "-NonInteractive", "-Command",
    "[Diagnostics.Process]::GetProcessById([int]$env:PROBE_PID).PeakWorkingSet64"
  ], { windowsHide: true, env: { ...process.env, PROBE_PID: String(pid) } }));
}

async function readHash(file) {
  const hash = createHash("sha256");
  for await (const block of createReadStream(file, { highWaterMark: 1024 * 1024 })) hash.update(block);
  return hash.digest("hex");
}

async function exercise(fault) {
  const probe = new Probe(executable);
  const large = fault === undefined;
  const filename = large ? "large.mp4" : "photo.png";
  const length = large ? 2 ** 32 : photo.length;
  const started = Date.now();
  let workingSet = 0;
  let recoveryMs;
  let resumeOffset;
  let authorization = {};

  async function send(method, path, expected, headers = {}, data) {
    const reply = await probe.send(method, path, { ...authorization, ...headers }, data);
    assert.equal(reply.statusCode, expected, `${method} ${path} returned ${reply.statusCode}`);
    return reply;
  }

  async function post(path, body, expected, headers = {}) {
    const data = Buffer.from(JSON.stringify(body));
    const reply = await send("POST", path, expected, {
      "Content-Type": "application/json", "Content-Length": data.length, ...headers
    }, data);
    return JSON.parse(reply.body);
  }

  try {
    if (large) {
      const volume = statfsSync(probe.root);
      assert.ok(volume.bavail * volume.bsize >= length + 512 * 1024 * 1024,
        "Need 4.5 GiB free in the temporary folder");
    }
    const server = await probe.start("--connector", ...(large ? [] : ["--fault=" + fault]));
    const qr = new URL(server.link);
    const pin = new X509Certificate(server.cert).fingerprint256.replaceAll(":", "").toLowerCase();
    assert.equal(qr.searchParams.get("fp"), pin);
    const pairing = await post(base + "/pairing/requests", {
      nonce: qr.searchParams.get("n"), device_name: "Loopback probe", client_version: "1.0"
    }, 201);
    const paired = await post(base + "/pairing/requests/" + pairing.request_id + "/exchange", {
      exchange_secret: pairing.exchange_secret
    }, 200);
    authorization = { Authorization: "Bearer " + paired.device_token };
    const operation = randomUUID();
    const key = { "Idempotency-Key": operation };
    const encoded = value => Buffer.from(value).toString("base64");
    const created = await send("POST", base + "/uploads", 201, {
      ...key, "Upload-Length": length,
      "Upload-Metadata": "filename " + encoded(filename) + ",destination_id " + encoded(paired.destination_id)
    });
    const path = created.headers.location;
    assert.ok(path.startsWith(base + "/uploads/"));
    const hash = createHash("sha256");
    const block = large ? Buffer.alloc(4 * 1024 * 1024, 0x5a) : photo;
    const transferStart = Date.now();
    let offset = 0;
    while (offset < length) {
      if (large) block.writeBigUInt64LE(BigInt(offset));
      hash.update(block);
      const reply = await send("PATCH", path, 204, {
        "Content-Type": "application/offset+octet-stream", "Content-Length": block.length,
        "Upload-Offset": offset
      }, block);
      offset += block.length;
      assert.equal(Number(reply.headers["upload-offset"]), offset);
      if (large && offset === length / 2) {
        workingSet = peakWorkingSet(probe.child.pid);
        const time = Date.now();
        await probe.interrupt();
        const next = await probe.start("--connector");
        assert.equal(next.cert, server.cert);
        const head = await send("HEAD", path, 200);
        resumeOffset = Number(head.headers["upload-offset"]);
        assert.equal(resumeOffset, offset);
        assert.equal(Number(head.headers["upload-length"]), length);
        recoveryMs = Date.now() - time;
      }
    }
    const transferMs = Date.now() - transferStart;
    const sha256 = hash.digest("hex");
    const status = JSON.parse((await send("GET", path, 200)).body);
    assert.equal(status.durable_offset, length);
    assert.ok(status.sealed_version);
    const hashStart = Date.now();
    const headers = { ...authorization, "If-Match": `"${status.sealed_version}"` };
    let digest;
    for (let i = 0; i < 1200; i++) {
      const reply = await probe.send("GET", path + "/digest", headers);
      if (reply.statusCode === 200) {
        digest = JSON.parse(reply.body);
        break;
      }
      assert.equal(reply.statusCode, 202);
      await delay(100);
    }
    const waitForDigestMs = Date.now() - hashStart;
    assert.equal(digest?.sha256, sha256);
    assert.equal(digest.byte_length, length);
    assert.equal(digest.device_id, paired.device_id);
    assert.equal(digest.destination_id, paired.destination_id);
    assert.equal(digest.sealed_version, status.sealed_version);
    const commit = {
      destination_id: paired.destination_id, source_sha256: sha256,
      byte_length: length, sealed_version: status.sealed_version
    };
    workingSet = Math.max(workingSet, peakWorkingSet(probe.child.pid));
    if (fault) {
      const time = Date.now();
      await assert.rejects(post(path + "/commit", commit, 201, key), { code: "ECONNRESET" });
      assert.equal(await probe.waitForExit(), 83);
      const next = await probe.start("--connector");
      assert.equal(next.cert, server.cert);
      recoveryMs = Date.now() - time;
    }
    const receipt = await post(path + "/commit", commit, fault && fault !== "before-intent" ? 200 : 201, key);
    assert.deepEqual(await post(path + "/commit", commit, 200, key), receipt);
    assert.equal(receipt.operation_id, operation);
    assert.equal(receipt.device_id, paired.device_id);
    assert.equal(receipt.destination_id, paired.destination_id);
    assert.equal(receipt.upload_id, status.upload_id);
    assert.equal(receipt.sealed_version, status.sealed_version);
    assert.equal(receipt.verification_method, "pc_sha256_v1");
    assert.equal(receipt.byte_length, length);
    assert.equal(receipt.sha256, sha256);
    assert.ok(receipt.relative_path.endsWith("/" + filename));
    const catalog = JSON.parse((await send("GET", base + "/receipts", 200)).body);
    assert.deepEqual(catalog, { receipts: [receipt], next_cursor: null });
    const root = join(probe.root, "media");
    const files = readdirSync(root, { withFileTypes: true, recursive: true }).filter(item => item.isFile());
    assert.equal(files.length, 1);
    assert.deepEqual(readdirSync(join(root, ".mobile-backup-" + paired.destination_id)), []);
    const target = join(root, receipt.relative_path);
    assert.equal(statSync(target).size, length);
    assert.equal(await readHash(target), sha256);
    return {
      windows: release(), fault, starts: probe.starts, resumeOffset, recoveryMs, transferMs,
      waitForDigestMs, totalMs: Date.now() - started, peakMainWorkingSetBytes: workingSet,
      sentBytes: offset, diskBytes: length, sha256, files: files.length, receipts: catalog.receipts.length
    };
  } finally {
    await probe.dispose();
  }
}

if (!process.argv.includes("--large-only")) {
  for (const fault of ["before-intent", "prepared", "published", "recorded", "cleaned"]) {
    console.log(JSON.stringify(await exercise(fault)));
  }
}
if (process.argv.includes("--large") || process.argv.includes("--large-only")) {
  console.log(JSON.stringify(await exercise()));
}
