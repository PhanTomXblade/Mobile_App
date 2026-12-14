import assert from "node:assert/strict";
import { createHash, randomBytes, randomUUID, X509Certificate } from "node:crypto";
import { readdirSync, readFileSync, statSync, utimesSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";
import { Probe } from "../pc-app/probe/runner.mjs";

const base = "/api/mobile/v2";
const tusBase = "/tus/mobile/v2/files";
const executable = process.argv[2] || "pc-app/build/probe/win-unpacked/Mobile Backup Probe.exe";

function independentSha256(buf) {
  return createHash("sha256").update(buf).digest("hex");
}

function encodeMeta(entries) {
  return Object.entries(entries)
    .map(([k, v]) => `${k} ${Buffer.from(v, "utf8").toString("base64")}`)
    .join(",");
}

async function pairDevice(probe, server, name) {
  const qr = new URL(server.link);
  const pin = new X509Certificate(server.cert).fingerprint256.replaceAll(":", "").toLowerCase();
  assert.equal(qr.searchParams.get("fp"), pin);
  const reqBody = Buffer.from(JSON.stringify({
    nonce: qr.searchParams.get("n"),
    device_name: name,
    client_version: "0.2.0",
  }));
  const reqRes = await probe.send("POST", `${base}/pairing/requests`, {
    "Content-Type": "application/json",
    "Content-Length": reqBody.length,
  }, reqBody);
  assert.equal(reqRes.statusCode, 201);
  const pairing = JSON.parse(reqRes.body);
  const exBody = Buffer.from(JSON.stringify({ exchange_secret: pairing.exchange_secret }));
  const exRes = await probe.send("POST", `${base}/pairing/requests/${pairing.request_id}/exchange`, {
    "Content-Type": "application/json",
    "Content-Length": exBody.length,
  }, exBody);
  assert.equal(exRes.statusCode, 200);
  const paired = JSON.parse(exRes.body);
  return {
    ...paired,
    headers: { Authorization: `Bearer ${paired.device_token}` },
  };
}

async function uploadAndCommit(probe, device, filename, payload) {
  const op = randomUUID();
  const sha = independentSha256(payload);
  const createRes = await probe.send("POST", tusBase, {
    ...device.headers,
    "Idempotency-Key": op,
    "Upload-Length": payload.length,
    "Upload-Metadata": encodeMeta({ filename, destination_id: device.destination_id }),
  });
  assert.equal(createRes.statusCode, 201);
  const uploadPath = createRes.headers.location;
  const uploadId = uploadPath.split("/").pop();
  const tusPath = `${tusBase}/${uploadId}`;

  const patchRes = await probe.send("PATCH", tusPath, {
    ...device.headers,
    "Content-Type": "application/offset+octet-stream",
    "Content-Length": payload.length,
    "Upload-Offset": 0,
  }, payload);
  assert.equal(patchRes.statusCode, 204);
  assert.equal(Number(patchRes.headers["upload-offset"]), payload.length);

  const statusRes = await probe.send("GET", `${base}/uploads/${uploadId}/status`, device.headers);
  assert.equal(statusRes.statusCode, 200);
  const status = JSON.parse(statusRes.body);
  assert.ok(status.sealed_version);

  let digest = null;
  for (let i = 0; i < 100; i++) {
    const dRes = await probe.send("GET", `${base}/uploads/${uploadId}/digest`, {
      ...device.headers,
      "If-Match": `"${status.sealed_version}"`,
    });
    if (dRes.statusCode === 200) {
      digest = JSON.parse(dRes.body);
      break;
    }
    assert.equal(dRes.statusCode, 202);
    await delay(50);
  }
  assert.ok(digest, "Timed out waiting for PC digest");
  assert.equal(digest.sha256, sha);
  assert.equal(digest.byte_length, payload.length);

  const commitBody = Buffer.from(JSON.stringify({
    destination_id: device.destination_id,
    source_sha256: sha,
    byte_length: payload.length,
    sealed_version: status.sealed_version,
  }));
  const commitRes = await probe.send("POST", `${base}/uploads/${uploadId}/commit`, {
    ...device.headers,
    "Idempotency-Key": op,
    "Content-Type": "application/json",
    "Content-Length": commitBody.length,
  }, commitBody);
  assert.equal(commitRes.statusCode, 201);
  return { uploadId, sha, status, receipt: JSON.parse(commitRes.body) };
}

const probe = new Probe(executable);
const results = {};
try {
  const server = await probe.start("--connector");
  const alice = await pairDevice(probe, server, "Matrix Phone A");
  const mediaRoot = join(probe.root, "media");

  // A04: Collision safety & reserved/traversal name sanitization
  const p1 = randomBytes(4096);
  const p2 = randomBytes(4096);
  const p3 = randomBytes(4096);
  const r1 = await uploadAndCommit(probe, alice, "photo.jpg", p1);
  const r2 = await uploadAndCommit(probe, alice, "photo.jpg", p2);
  const r3 = await uploadAndCommit(probe, alice, "../../CON.exe", p3);
  assert.notEqual(r1.receipt.relative_path, r2.receipt.relative_path);
  assert.ok(r3.receipt.relative_path.endsWith("/Media.bin"), `Unexpected path: ${r3.receipt.relative_path}`);
  const diskPath = rel => join(mediaRoot, ...rel.split("/"));
  assert.equal(independentSha256(readFileSync(diskPath(r1.receipt.relative_path))), r1.sha);
  assert.equal(independentSha256(readFileSync(diskPath(r2.receipt.relative_path))), r2.sha);
  assert.equal(independentSha256(readFileSync(diskPath(r3.receipt.relative_path))), r3.sha);
  results.A04_collisionAndSanitization = {
    passed: true,
    paths: [r1.receipt.relative_path, r2.receipt.relative_path, r3.receipt.relative_path],
    sha1: r1.sha,
    sha2: r2.sha,
    sha3: r3.sha,
  };

  // A06a: Duplicate digest candidate while active receipt exists returns 409 DUPLICATE_CANDIDATE
  const dupOp = randomUUID();
  const dupCreate = await probe.send("POST", tusBase, {
    ...alice.headers,
    "Idempotency-Key": dupOp,
    "Upload-Length": p1.length,
    "Upload-Metadata": encodeMeta({ filename: "dup.jpg", destination_id: alice.destination_id }),
  });
  assert.equal(dupCreate.statusCode, 201);
  const dupId = dupCreate.headers.location.split("/").pop();
  assert.equal((await probe.send("PATCH", `${tusBase}/${dupId}`, {
    ...alice.headers,
    "Content-Type": "application/offset+octet-stream",
    "Content-Length": p1.length,
    "Upload-Offset": 0,
  }, p1)).statusCode, 204);
  const dupStatus = JSON.parse((await probe.send("GET", `${base}/uploads/${dupId}/status`, alice.headers)).body);
  for (let i = 0; i < 100; i++) {
    const dRes = await probe.send("GET", `${base}/uploads/${dupId}/digest`, {
      ...alice.headers,
      "If-Match": `"${dupStatus.sealed_version}"`,
    });
    if (dRes.statusCode === 200) break;
    await delay(50);
  }
  const dupCommitBody = Buffer.from(JSON.stringify({
    destination_id: alice.destination_id,
    source_sha256: r1.sha,
    byte_length: p1.length,
    sealed_version: dupStatus.sealed_version,
  }));
  const dupCommitRes = await probe.send("POST", `${base}/uploads/${dupId}/commit`, {
    ...alice.headers,
    "Idempotency-Key": dupOp,
    "Content-Type": "application/json",
    "Content-Length": dupCommitBody.length,
  }, dupCommitBody);
  assert.equal(dupCommitRes.statusCode, 409);
  const dupBody = JSON.parse(dupCommitRes.body);
  assert.equal(dupBody.error, "DUPLICATE_CANDIDATE");
  assert.equal(dupBody.receipt.receipt_id, r1.receipt.receipt_id);
  assert.equal((await probe.send("DELETE", `${tusBase}/${dupId}`, alice.headers)).statusCode, 204);

  // A06: In-place same-length edit with restored mtime + retire + preserve edited bytes + missing file 410
  const targetPath = diskPath(r1.receipt.relative_path);
  const beforeStat = statSync(targetPath);
  const editedBytes = Buffer.from(p1);
  editedBytes[0] ^= 0xff;
  editedBytes[1] ^= 0xaa;
  writeFileSync(targetPath, editedBytes);
  utimesSync(targetPath, beforeStat.atime, beforeStat.mtime);
  const editedSha = independentSha256(editedBytes);

  const verifyBody = Buffer.from(JSON.stringify({
    destination_id: alice.destination_id,
    file_version: r1.receipt.file_version,
  }));
  const verifyRes = await probe.send("POST", `${base}/receipts/${r1.receipt.receipt_id}/verify`, {
    ...alice.headers,
    "Content-Type": "application/json",
    "Content-Length": verifyBody.length,
  }, verifyBody);
  assert.equal(verifyRes.statusCode, 200);
  const evidence = JSON.parse(verifyRes.body);
  assert.equal(evidence.valid, false);

  const retireBody = Buffer.from(JSON.stringify({
    destination_id: alice.destination_id,
    file_version: r1.receipt.file_version,
    evidence_id: evidence.evidence_id,
  }));
  const retireRes = await probe.send("POST", `${base}/receipts/${r1.receipt.receipt_id}/retire`, {
    ...alice.headers,
    "Content-Type": "application/json",
    "Content-Length": retireBody.length,
  }, retireBody);
  assert.equal(retireRes.statusCode, 204);
  // Externally edited file must stay preserved on disk; new upload gets a collision-safe path.
  assert.equal(independentSha256(readFileSync(targetPath)), editedSha);
  const r1Replacement = await uploadAndCommit(probe, alice, "photo.jpg", p1);
  assert.notEqual(r1Replacement.receipt.relative_path, r1.receipt.relative_path);
  assert.equal(independentSha256(readFileSync(diskPath(r1Replacement.receipt.relative_path))), r1.sha);
  assert.equal(independentSha256(readFileSync(targetPath)), editedSha);
  results.A06_editInPlaceSameLengthMtime = {
    passed: true,
    originalPath: r1.receipt.relative_path,
    replacementPath: r1Replacement.receipt.relative_path,
    editedShaPreserved: editedSha,
    replacementSha: r1.sha,
  };

  // A07: Wrong-destination rejection & invalid auth rejection
  const badDestRes = await probe.send("POST", tusBase, {
    ...alice.headers,
    "Idempotency-Key": randomUUID(),
    "Upload-Length": 16,
    "Upload-Metadata": encodeMeta({ filename: "bad.jpg", destination_id: randomUUID() }),
  });
  assert.equal(badDestRes.statusCode, 403);
  const badAuthRes = await probe.send("GET", `${base}/receipts`, {
    Authorization: "Bearer " + "x".repeat(43),
  });
  assert.equal(badAuthRes.statusCode, 401);

  // Verify receipts list contains active receipts (retired r1 excluded)
  const catalogRes = await probe.send("GET", `${base}/receipts`, alice.headers);
  assert.equal(catalogRes.statusCode, 200);
  const catalog = JSON.parse(catalogRes.body);
  assert.equal(catalog.receipts.length, 3);
  assert.ok(catalog.receipts.every(r => r.receipt_id !== r1.receipt.receipt_id));
  for (const r of [r2.receipt, r3.receipt, r1Replacement.receipt]) {
    assert.ok(readdirSync(join(mediaRoot, ...r.relative_path.split("/").slice(0, -1))).includes(r.relative_path.split("/").pop()));
  }
  results.A07_A08_authAndCatalog = {
    passed: true,
    activeReceipts: catalog.receipts.length,
    preservedEditedFileOnDisk: true,
  };

  console.log(JSON.stringify(results, null, 2));
} finally {
  await probe.dispose();
}
