import assert from "node:assert/strict";
import { createHash, randomUUID } from "node:crypto";
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, realpathSync, renameSync, rmSync, writeFileSync } from "node:fs";
import https from "node:https";
import path from "node:path";
import { test, type TestContext } from "node:test";
import { ConnectorRuntime, type KeyStore } from "../src/runtime.js";

const ntfs = { skip: process.platform !== "win32" };

const testKeyStore: KeyStore = {
  encryptString: data => Buffer.from(data, "utf8"),
  decryptString: data => data.toString("utf8"),
};

function setupTemp(context: TestContext) {
  const build = realpathSync.native(path.resolve(import.meta.dirname, "../.."));
  const dir = mkdtempSync(path.join(build, "runtime-test-"));
  const dataDir = path.join(dir, "data");
  const mediaDir = path.join(dir, "media");
  mkdirSync(dataDir);
  mkdirSync(mediaDir);
  const runtimes: ConnectorRuntime[] = [];
  context.after(async () => {
    for (const rt of runtimes) await rt.stop();
    assert.equal(path.dirname(realpathSync.native(dir)), build);
    assert.match(path.basename(dir), /^runtime-test-[a-zA-Z0-9]+$/);
    rmSync(dir, { recursive: true, maxRetries: 5 });
  });
  return {
    dir,
    dataDir,
    mediaDir,
    track: (rt: ConnectorRuntime) => {
      runtimes.push(rt);
      return rt;
    },
  };
}

function sendHttps(
  port: number,
  method: string,
  reqPath: string,
  headers: Record<string, string | number>,
  body?: Buffer | string,
): Promise<{ status: number; headers: Record<string, string | string[] | undefined>; body: string }> {
  return new Promise((resolve, reject) => {
    const req = https.request(
      {
        host: "127.0.0.1",
        port,
        method,
        path: `/api/mobile/v2${reqPath}`,
        rejectUnauthorized: false,
        headers,
      },
      res => {
        const chunks: Buffer[] = [];
        res.on("data", chunk => chunks.push(chunk as Buffer));
        res.on("end", () => {
          resolve({
            status: res.statusCode ?? 0,
            headers: res.headers,
            body: Buffer.concat(chunks).toString("utf8"),
          });
        });
      },
    );
    req.on("error", reject);
    if (body !== undefined) req.write(body);
    req.end();
  });
}

async function pairPhone(runtime: ConnectorRuntime, port: number, name: string, approve: boolean, folderPath?: string) {
  const stateWithInvite = await runtime.createInvite(undefined, folderPath);
  assert.ok(stateWithInvite.invite);
  if (folderPath) {
    assert.equal(stateWithInvite.invite.folderPath, path.resolve(folderPath));
  }
  assert.ok(stateWithInvite.invite.qrDataUrl.startsWith("data:image/png;base64,"));
  const parsed = new URL(stateWithInvite.invite.link);
  const nonce = parsed.searchParams.get("n")!;

  const reqPayload = JSON.stringify({ nonce, device_name: name, client_version: "1.0.0" });
  const reqRes = await sendHttps(port, "POST", "/pairing/requests", {
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(reqPayload),
  }, reqPayload);
  assert.equal(reqRes.status, 201);
  const { request_id, exchange_secret } = JSON.parse(reqRes.body) as {
    request_id: string;
    exchange_secret: string;
  };

  assert.equal(runtime.getState().pendingApproval?.phoneName, name);
  if (folderPath) {
    assert.equal(runtime.getState().pendingApproval?.folderPath, path.resolve(folderPath));
  }
  runtime.resolveApproval(approve);

  const exPayload = JSON.stringify({ exchange_secret });
  const exRes = await sendHttps(port, "POST", `/pairing/requests/${request_id}/exchange`, {
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(exPayload),
  }, exPayload);
  return { exRes, exchange_secret };
}

test("runtime requires folder first, then pairs, pauses, isolates devices and handles revocation", ntfs, async context => {
  const { dir, dataDir, mediaDir, track } = setupTemp(context);
  const runtime = track(new ConnectorRuntime({
    dataDir,
    keyStore: testKeyStore,
    enableMdns: false,
    preferredPort: 0,
  }));

  const initial = await runtime.start();
  assert.equal(initial.status, "needs_folder");
  assert.equal(initial.port, null);
  assert.equal(initial.startWithPc, true);
  assert.equal(runtime.setStartWithPc(false).startWithPc, false);
  assert.equal(runtime.setStartWithPc(true).startWithPc, true);
  await assert.rejects(() => runtime.createInvite());

  const readyState = await runtime.setDestination(mediaDir);
  assert.equal(readyState.status, "ready");
  assert.ok(readyState.port && readyState.port > 0);
  assert.ok(readyState.destinationId);
  const port = readyState.port;

  // Denied pairing returns 403 and grants no token.
  const denied = await pairPhone(runtime, port, "Stranger Phone", false);
  assert.equal(denied.exRes.status, 403);
  assert.equal(runtime.getState().devices.length, 0);

  // Pair two distinct devices.
  const alicePair = await pairPhone(runtime, port, "Alice Pixel", true);
  assert.equal(alicePair.exRes.status, 200);
  const alice = JSON.parse(alicePair.exRes.body) as { device_id: string; device_token: string; destination_id: string };

  const bobPair = await pairPhone(runtime, port, "Bob Galaxy", true);
  assert.equal(bobPair.exRes.status, 200);
  const bob = JSON.parse(bobPair.exRes.body) as { device_id: string; device_token: string };

  assert.equal(runtime.getState().devices.length, 2);

  // Pause blocks /health with 503; resume restores 200.
  assert.equal(runtime.setPaused(true).status, "paused");
  const pausedHealth = await sendHttps(port, "GET", "/health", {
    Authorization: `Bearer ${alice.device_token}`,
  });
  assert.equal(pausedHealth.status, 503);
  assert.equal(runtime.setPaused(false).status, "ready");

  const okHealth = await sendHttps(port, "GET", "/health", {
    Authorization: `Bearer ${alice.device_token}`,
  });
  assert.equal(okHealth.status, 200);

  // Alice uploads & commits a file; Bob cannot inspect Alice's upload or receipt.
  const payload = Buffer.from("family-photo-bytes");
  const sha256 = createHash("sha256").update(payload).digest("hex");
  const opId = randomUUID();
  const meta = `filename ${Buffer.from("vacation.jpg").toString("base64")},album ${Buffer.from("Camera").toString("base64")},destination_id ${Buffer.from(alice.destination_id).toString("base64")}`;
  const createRes = await sendHttps(port, "POST", "/uploads", {
    Authorization: `Bearer ${alice.device_token}`,
    "Tus-Resumable": "1.0.0",
    "Idempotency-Key": opId,
    "Upload-Length": payload.length,
    "Upload-Metadata": meta,
  });
  assert.equal(createRes.status, 201);
  const uploadPath = String(createRes.headers.location).replace("/api/mobile/v2", "");

  const bobRead = await sendHttps(port, "GET", uploadPath, {
    Authorization: `Bearer ${bob.device_token}`,
  });
  assert.equal(bobRead.status, 404);

  const bobOperation = randomUUID();
  const second = await sendHttps(port, "POST", "/uploads", {
    Authorization: `Bearer ${bob.device_token}`,
    "Tus-Resumable": "1.0.0",
    "Idempotency-Key": bobOperation,
    "Upload-Length": payload.length + 1,
    "Upload-Metadata": meta,
  });
  assert.equal(second.status, 201);
  const bobPath = String(second.headers.location).replace("/api/mobile/v2", "");
  const patch = (path: string, token: string) => sendHttps(port, "PATCH", path, {
    Authorization: `Bearer ${token}`,
    "Tus-Resumable": "1.0.0",
    "Content-Type": "application/offset+octet-stream",
    "Content-Length": payload.length,
    "Upload-Offset": 0,
  }, payload);
  const [patchRes, bobPatch] = await Promise.all([
    patch(uploadPath, alice.device_token), patch(bobPath, bob.device_token),
  ]);
  assert.equal(patchRes.status, 204);
  assert.equal(bobPatch.status, 204);
  assert.deepEqual(runtime.getState().devices.map(d => d.pending), [1, 1]);
  const removed = await sendHttps(port, "DELETE", bobPath, {
    Authorization: `Bearer ${bob.device_token}`, "Tus-Resumable": "1.0.0",
  });
  assert.equal(removed.status, 204);
  const bobAuth = { Authorization: `Bearer ${bob.device_token}` };
  const ended = await sendHttps(port, "GET", `/operations/${bobOperation}?destination_id=${alice.destination_id}`, bobAuth);
  assert.equal(ended.status, 422);
  assert.equal((await sendHttps(port, "GET", `/operations/${bobOperation}`, bobAuth)).status, 410);
  assert.equal(runtime.getState().committedCount, 0);
  assert.ok(runtime.getState().transferBytesPerSec > 0);

  const statusRes = await sendHttps(port, "GET", uploadPath, {
    Authorization: `Bearer ${alice.device_token}`,
  });
  assert.equal(statusRes.status, 200);
  const { sealed_version } = JSON.parse(statusRes.body) as { sealed_version: string };

  let digestReady = false;
  for (let i = 0; i < 40; i++) {
    const digestRes = await sendHttps(port, "GET", `${uploadPath}/digest`, {
      Authorization: `Bearer ${alice.device_token}`,
      "If-Match": `"${sealed_version}"`,
    });
    if (digestRes.status === 200) {
      const digestBody = JSON.parse(digestRes.body) as { sha256: string; byte_length: number };
      assert.equal(digestBody.sha256, sha256);
      assert.equal(digestBody.byte_length, payload.length);
      digestReady = true;
      break;
    }
    assert.equal(digestRes.status, 202);
    await new Promise(r => setTimeout(r, 25));
  }
  assert.equal(digestReady, true);

  const operationUrl = `/operations/${opId}?destination_id=${alice.destination_id}`;
  const aliceAuth = { Authorization: `Bearer ${alice.device_token}` };
  assert.equal((await sendHttps(port, "GET", operationUrl, aliceAuth)).status, 204);
  assert.equal((await sendHttps(port, "GET", `/operations/${opId}`, aliceAuth)).status, 202);
  assert.equal((await sendHttps(port, "GET", operationUrl, {
    Authorization: `Bearer ${bob.device_token}`,
  })).status, 404);
  assert.equal((await sendHttps(port, "GET", `/operations/${opId}?destination_id=${randomUUID()}`, aliceAuth)).status, 403);

  const commitBody = JSON.stringify({
    destination_id: alice.destination_id,
    sealed_version,
    byte_length: payload.length,
    source_sha256: sha256,
  });
  const commitRes = await sendHttps(port, "POST", `${uploadPath}/commit`, {
    Authorization: `Bearer ${alice.device_token}`,
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(commitBody),
    "Idempotency-Key": opId,
  }, commitBody);
  assert.equal(commitRes.status, 201);
  const receipt = JSON.parse(commitRes.body) as { receipt_id: string; relative_path: string };
  const recovered = await sendHttps(port, "GET", operationUrl, aliceAuth);
  assert.equal(recovered.status, 200);
  assert.deepEqual(JSON.parse(recovered.body), receipt);
  assert.equal(receipt.relative_path, "Camera/vacation.jpg");
  const publishedPath = path.join(mediaDir, receipt.relative_path);
  assert.equal(existsSync(publishedPath), true);
  assert.equal(readdirSync(mediaDir, { withFileTypes: true, recursive: true }).filter(entry => entry.isFile()).length, 1);
  assert.equal(runtime.getState().committedCount, 1);

  assert.deepEqual(runtime.getState().devices.map(d => [d.saved, d.pending]), [[1, 0], [0, 0]]);
  // Revoking Alice invalidates her token while preserving the published file and Bob's access.
  runtime.revokeDevice(alice.device_id);
  const revokedHealth = await sendHttps(port, "GET", "/health", {
    Authorization: `Bearer ${alice.device_token}`,
  });
  assert.equal(revokedHealth.status, 401);
  assert.deepEqual(readFileSync(publishedPath), payload);

  const bobHealth = await sendHttps(port, "GET", "/health", {
    Authorization: `Bearer ${bob.device_token}`,
  });
  assert.equal(bobHealth.status, 200);

  // Logs must never leak tokens or exchange secrets.
  const allLogs = runtime.getState().logs.join("\n");
  assert.equal(allLogs.includes(alice.device_token), false);
  assert.equal(allLogs.includes(alicePair.exchange_secret), false);
  assert.equal(allLogs.includes("PRIVATE KEY"), false);

  const alternate = path.join(dir, "second");
  mkdirSync(alternate);
  const switched = await runtime.setDestination(alternate);
  assert.notEqual(switched.destinationId, readyState.destinationId);
  assert.equal(switched.committedCount, 0);
  const restored = await runtime.setDestination(mediaDir);
  assert.equal(restored.destinationId, readyState.destinationId);
  assert.equal(restored.committedCount, 1);

  // Disconnecting/renaming the approved root surfaces an error state and 503.
  const movedMedia = path.join(dir, "media-moved");
  renameSync(mediaDir, movedMedia);
  const brokenState = runtime.refresh();
  assert.equal(brokenState.status, "error");
  const brokenHealth = await sendHttps(restored.port!, "GET", "/health", {
    Authorization: `Bearer ${bob.device_token}`,
  });
  assert.equal(brokenHealth.status, 503);
});

test("runtime surfaces startup identity decryption errors instead of throwing unhandled", async t => {
  const { dataDir, track } = setupTemp(t);
  writeFileSync(path.join(dataDir, "identity-san.bin"), Buffer.from("corrupt"));
  const runtime = track(new ConnectorRuntime({
    dataDir,
    enableMdns: false,
    keyStore: {
      encryptString: data => Buffer.from(data, "utf8"),
      decryptString: () => {
        throw new Error("Keystore unavailable");
      },
    },
  }));
  const state = await runtime.start();
  assert.equal(state.status, "error");
  assert.match(state.statusDetail, /Keystore unavailable/);
});

test("paired devices remain valid across connector restarts until explicitly revoked", ntfs, async t => {
  const { dataDir, mediaDir, track } = setupTemp(t);
  const rt1 = track(new ConnectorRuntime({
    dataDir,
    enableMdns: false,
    preferredPort: 0,
    keyStore: testKeyStore,
  }));
  await rt1.start();
  await rt1.setDestination(mediaDir);
  const { exRes } = await pairPhone(rt1, rt1.getState().port!, "Persistent Phone", true);
  assert.equal(exRes.status, 200);
  const paired = JSON.parse(exRes.body) as { device_id: string; device_token: string };
  await rt1.stop();

  // Restart with a fresh ConnectorRuntime instance on the same dataDir: pairing must persist.
  const rt2 = track(new ConnectorRuntime({
    dataDir,
    enableMdns: false,
    preferredPort: 0,
    keyStore: testKeyStore,
  }));
  const restarted = await rt2.start();
  assert.equal(restarted.devices.length, 1);
  assert.equal(restarted.devices[0].id, paired.device_id);
  const healthAfterRestart = await sendHttps(restarted.port!, "GET", "/health", {
    Authorization: `Bearer ${paired.device_token}`,
  });
  assert.equal(healthAfterRestart.status, 200);

  // Only explicit revocation removes access.
  const afterRevoke = rt2.revokeDevice(paired.device_id);
  assert.equal(afterRevoke.devices.length, 0);
  const healthAfterRevoke = await sendHttps(restarted.port!, "GET", "/health", {
    Authorization: `Bearer ${paired.device_token}`,
  });
  assert.equal(healthAfterRevoke.status, 401);
});

test("adding another phone with a different selected folder routes backups separately and persists", ntfs, async t => {
  const { dir, dataDir, mediaDir, track } = setupTemp(t);
  const phoneTwoDir = path.join(dir, "phone-two");
  mkdirSync(phoneTwoDir);

  const rt1 = track(new ConnectorRuntime({
    dataDir,
    enableMdns: false,
    preferredPort: 0,
    keyStore: testKeyStore,
  }));
  await rt1.start();
  const ready = await rt1.setDestination(mediaDir);
  const port = ready.port!;

  const p1 = await pairPhone(rt1, port, "Phone One", true);
  assert.equal(p1.exRes.status, 200);
  const d1 = JSON.parse(p1.exRes.body) as { device_id: string; device_token: string; destination_id: string };

  const p2 = await pairPhone(rt1, port, "Phone Two", true, phoneTwoDir);
  assert.equal(p2.exRes.status, 200);
  const d2 = JSON.parse(p2.exRes.body) as { device_id: string; device_token: string; destination_id: string };
  assert.notEqual(d2.destination_id, d1.destination_id);

  const devices = rt1.getState().devices;
  assert.equal(devices.find(d => d.id === d1.device_id)?.folderPath, path.resolve(mediaDir));
  assert.equal(devices.find(d => d.id === d2.device_id)?.folderPath, path.resolve(phoneTwoDir));
  await rt1.stop();

  const rt2 = track(new ConnectorRuntime({
    dataDir,
    enableMdns: false,
    preferredPort: 0,
    keyStore: testKeyStore,
  }));
  const restarted = await rt2.start();
  const p2Conn = await sendHttps(restarted.port!, "GET", "/connection", {
    Authorization: `Bearer ${d2.device_token}`,
  });
  assert.equal(p2Conn.status, 200);
  assert.equal((JSON.parse(p2Conn.body) as { destination_id: string }).destination_id, d2.destination_id);
  const p1Conn = await sendHttps(restarted.port!, "GET", "/connection", {
    Authorization: `Bearer ${d1.device_token}`,
  });
  assert.equal(p1Conn.status, 200);
  assert.equal((JSON.parse(p1Conn.body) as { destination_id: string }).destination_id, d1.destination_id);
});

test("wrong exchange_secret invalidates pending pairing against brute-force retries", ntfs, async t => {
  const { dataDir, mediaDir, track } = setupTemp(t);
  const runtime = track(new ConnectorRuntime({
    dataDir,
    enableMdns: false,
    preferredPort: 0,
    keyStore: testKeyStore,
  }));
  await runtime.start();
  const ready = await runtime.setDestination(mediaDir);
  const port = ready.port!;
  const stateWithInvite = await runtime.createInvite();
  const nonce = new URL(stateWithInvite.invite!.link).searchParams.get("n")!;
  const reqPayload = JSON.stringify({ nonce, device_name: "Pixel", client_version: "0.2.0" });
  const reqRes = await sendHttps(port, "POST", "/pairing/requests", {
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(reqPayload),
  }, reqPayload);
  assert.equal(reqRes.status, 201);
  const { request_id, exchange_secret } = JSON.parse(reqRes.body) as { request_id: string; exchange_secret: string };
  runtime.resolveApproval(true);

  const wrongPayload = JSON.stringify({ exchange_secret: "wrong_" + exchange_secret.slice(6) });
  const wrongRes = await sendHttps(port, "POST", `/pairing/requests/${request_id}/exchange`, {
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(wrongPayload),
  }, wrongPayload);
  assert.equal(wrongRes.status, 403);

  const retryPayload = JSON.stringify({ exchange_secret });
  const retryRes = await sendHttps(port, "POST", `/pairing/requests/${request_id}/exchange`, {
    "Content-Type": "application/json",
    "Content-Length": Buffer.byteLength(retryPayload),
  }, retryPayload);
  assert.equal(retryRes.status, 410);
});

test("Upload-Checksum mismatch rejects corrupted chunk with 460 without advancing offset", ntfs, async t => {
  const { dataDir, mediaDir, track } = setupTemp(t);
  const runtime = track(new ConnectorRuntime({
    dataDir,
    enableMdns: false,
    preferredPort: 0,
    keyStore: testKeyStore,
  }));
  await runtime.start();
  const ready = await runtime.setDestination(mediaDir);
  const port = ready.port!;
  const paired = await pairPhone(runtime, port, "Checksum Phone", true);
  assert.equal(paired.exRes.status, 200);
  const { device_token, destination_id } = JSON.parse(paired.exRes.body) as {
    device_token: string;
    destination_id: string;
  };
  const payload = Buffer.from("chunk-integrity-payload");
  const createRes = await sendHttps(port, "POST", "/uploads", {
    Authorization: `Bearer ${device_token}`,
    "Tus-Resumable": "1.0.0",
    "Idempotency-Key": randomUUID(),
    "Upload-Length": payload.length,
    "Upload-Metadata": `filename ${Buffer.from("check.jpg").toString("base64")},destination_id ${Buffer.from(destination_id).toString("base64")}`,
  });
  assert.equal(createRes.status, 201);
  const uploadId = String(createRes.headers.location).split("/").pop()!;

  const badDigest = createHash("sha256").update("wrong").digest("base64");
  const badPatch = await sendHttps(port, "PATCH", `/uploads/${uploadId}`, {
    Authorization: `Bearer ${device_token}`,
    "Tus-Resumable": "1.0.0",
    "Content-Type": "application/offset+octet-stream",
    "Content-Length": payload.length,
    "Upload-Offset": 0,
    "Upload-Checksum": `sha256 ${badDigest}`,
  }, payload);
  assert.equal(badPatch.status, 460);

  const headRes = await sendHttps(port, "HEAD", `/uploads/${uploadId}`, {
    Authorization: `Bearer ${device_token}`,
    "Tus-Resumable": "1.0.0",
  });
  assert.equal(headRes.status, 200);
  assert.equal(headRes.headers["upload-offset"], "0");

  const goodDigest = createHash("sha256").update(payload).digest("base64");
  const goodPatch = await sendHttps(port, "PATCH", `/uploads/${uploadId}`, {
    Authorization: `Bearer ${device_token}`,
    "Tus-Resumable": "1.0.0",
    "Content-Type": "application/offset+octet-stream",
    "Content-Length": payload.length,
    "Upload-Offset": 0,
    "Upload-Checksum": `sha256 ${goodDigest}`,
  }, payload);
  assert.equal(goodPatch.status, 204);
  assert.equal(goodPatch.headers["upload-offset"], String(payload.length));
});
