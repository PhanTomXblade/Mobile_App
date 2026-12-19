import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { DatabaseSync } from "node:sqlite";
import {
  appendFileSync, existsSync, linkSync, mkdirSync, mkdtempSync, readFileSync, readdirSync,
  realpathSync, renameSync, rmSync, unlinkSync, utimesSync, writeFileSync,
} from "node:fs";
import path from "node:path";
import { tmpdir } from "node:os";
import { test, type TestContext } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { DuplicateCandidate, Storage, StorageError } from "../src/storage.js";

const ntfs = { skip: process.platform !== "win32" };
const alice = "phone-a";
const bob = "phone-b";
const bytes = Buffer.from("sample photo bytes");

function fixture(context: TestContext) {
  const parent = realpathSync.native(tmpdir());
  const dir = mkdtempSync(path.join(parent, "storage-test-"));
  const root = path.join(dir, "photos");
  const db = path.join(dir, "state.db");
  mkdirSync(root);
  let now = Date.now();
  let passes = 0;
  const active: Storage[] = [];
  const open = () => {
    const store = new Storage(root, db, {
      now: () => now,
      checkpoint: point => { if (point === "hashing") passes++; },
    });
    active.push(store);
    return store;
  };
  context.after(() => {
    for (const store of active) store.close();
    // The only recursive cleanup is this test's freshly generated temporary directory.
    assert.equal(path.dirname(realpathSync.native(dir)), parent);
    assert.match(path.basename(dir), /^storage-test-[a-zA-Z0-9]+$/);
    rmSync(dir, { recursive: true, maxRetries: 5 });
  });
  return { root, db, open, passes: () => passes, advance: () => { now += 8 * 86400_000; } };
}

function stage(root: string, store: Storage, id: string) {
  return path.join(root, ".mobile-backup-" + store.destinationId, id + ".part");
}

function code(status: number) {
  return (error: unknown) => error instanceof StorageError && error.status === status;
}

async function ready(store: Storage, operation: string, data = bytes, filename = "photo.jpg", album: string | null = null) {
  const { upload_id: id } = store.create(alice, operation, filename, data.length, null, album);
  const { sealed_version: seal } = store.patch(alice, id, 0, data);
  assert.ok(seal);
  const body = {
    destination_id: store.destinationId, sealed_version: seal,
    byte_length: data.length, source_sha256: createHash("sha256").update(data).digest("hex"),
  };
  for (let i = 0; i < 250; i++) {
    const digest = store.digest(alice, id, seal);
    if (digest) {
      assert.equal(digest.sha256, body.source_sha256);
      assert.equal(digest.byte_length, data.length);
      return { id, body };
    }
    await delay(20);
  }
  assert.fail("Hash worker did not complete");
}

test("restart uses the durable offset, drops an unacknowledged tail and reuses a sealed hash", ntfs, async t => {
  const env = fixture(t);
  const first = env.open();
  const op = "picture";
  const { upload_id: id } = first.create(alice, op, "photo.jpg", bytes.length);
  assert.equal(first.create(alice, op, "photo.jpg", bytes.length).upload_id, id);
  assert.throws(() => first.create(alice, op, "other.jpg", bytes.length), code(409));
  assert.throws(() => first.patch(alice, id, 0, Buffer.alloc(bytes.length + 1)), code(413));
  first.patch(alice, id, 0, bytes.subarray(0, 3));
  first.close();
  appendFileSync(stage(env.root, first, id), "unacknowledged tail");
  const next = env.open();
  assert.equal(next.status(alice, id).durable_offset, 3);
  assert.throws(() => next.patch(alice, id, 0, bytes), code(409));
  const { sealed_version: seal } = next.patch(alice, id, 3, bytes.subarray(3));
  assert.ok(seal);
  next.close(); // crash while the hash worker is running
  const recovered = env.open();
  assert.equal(recovered.status(alice, id).durable_offset, bytes.length);
  assert.throws(() => recovered.digest(alice, id, "old"), code(412));
  for (let i = 0; i < 250 && !recovered.digest(alice, id, seal); i++) await delay(20);
  const digest = recovered.digest(alice, id, seal);
  assert.equal(digest?.sha256, createHash("sha256").update(bytes).digest("hex"));
  recovered.close();
  const reopened = env.open();
  assert.deepEqual(reopened.digest(alice, id, seal), digest);
  assert.equal(env.passes(), 2);
  assert.deepEqual(reopened.receipts(alice).receipts, []);
});

test("operation, digest, destination and device checks gate publication and retirement", ntfs, async t => {
  const env = fixture(t);
  const store = env.open();
  const { id, body } = await ready(store, "one");
  assert.throws(() => store.patch(bob, id, 0, bytes), code(404));
  assert.throws(() => store.digest(bob, id, body.sealed_version), code(404));
  assert.throws(() => store.commit(bob, id, "one", body), code(404));
  assert.throws(() => store.commit(alice, id, "other", body), code(409));
  assert.throws(() => store.commit(alice, id, "one", { ...body, destination_id: "other" }), code(403));
  assert.throws(() => store.commit(alice, id, "one", { ...body, byte_length: 1 }), code(409));
  assert.throws(() => store.commit(alice, id, "one", { ...body, source_sha256: "0".repeat(64) }), code(409));
  assert.equal(store.receipts(alice).receipts.length, 0);
  const receipt = store.commit(alice, id, "one", body);
  assert.deepEqual(store.commit(alice, id, "one", body), receipt);
  assert.equal(env.passes(), 1);
  assert.throws(() => store.cancel(alice, id), code(409));
  assert.throws(() => store.commit(alice, id, "one", { ...body, byte_length: 8 }), code(409));
  assert.equal(store.receipts(bob).receipts.length, 0);
  await assert.rejects(store.verify(bob, receipt.receipt_id), code(404));
  await assert.rejects(store.check(bob, receipt.receipt_id, receipt.file_version), code(404));
  assert.deepEqual(await store.verify(alice, receipt.receipt_id), receipt);
  assert.throws(() => store.checkReceipts(bob, [receipt.receipt_id]), code(404));
  assert.equal(store.checkReceipts(alice, [receipt.receipt_id])[0].status, "needs_hash");
  const proof = await store.check(alice, receipt.receipt_id, receipt.file_version);
  await assert.rejects(store.resolve(alice, receipt.receipt_id, proof.evidence_id, false, () => {}), code(412));
  assert.deepEqual(await store.resolve(alice, receipt.receipt_id, proof.evidence_id, true, () => {}), receipt);
  writeFileSync(path.join(env.root, receipt.relative_path), "edited");
  const changed = await store.check(alice, receipt.receipt_id, receipt.file_version);
  assert.equal(changed.valid, false);
  await store.resolve(alice, receipt.receipt_id, changed.evidence_id, false, () => {});
  assert.equal(store.receipts(alice).receipts.length, 0);
  await assert.rejects(store.verify(alice, receipt.receipt_id), code(410));
  assert.equal(readFileSync(path.join(env.root, receipt.relative_path), "utf8"), "edited");
});

test("same-content commits share intact files, preserve collisions and stay inside the approved folder", ntfs, async t => {
  const env = fixture(t);
  const store = env.open();
  const photoFolder = path.join(env.root, "photo");
  mkdirSync(photoFolder, { recursive: true });
  const original = path.join(photoFolder, "photo.jpg");
  writeFileSync(original, "original");
  const [a, b] = await Promise.all([ready(store, "a"), ready(store, "b")]);
  const saved = store.commit(alice, a.id, "a", a.body);
  assert.throws(() => store.commit(alice, b.id, "b", b.body), DuplicateCandidate);
  assert.deepEqual(store.receipts(alice).receipts, [saved]);
  const proof = await store.check(alice, saved.receipt_id, saved.file_version);
  assert.equal(readFileSync(original, "utf8"), "original");
  const target = path.join(env.root, saved.relative_path);
  assert.deepEqual(readFileSync(target), bytes);
  // An editor can restore the exact NTFS last-write time after changing every byte.
  const edit = spawnSync("powershell.exe", ["-NoProfile", "-NonInteractive", "-Command", [
    "$file = $env:BACKUP_TEST_MEDIA",
    "$timestamp = [IO.File]::GetLastWriteTimeUtc($file)",
    "$bytes = [IO.File]::ReadAllBytes($file)",
    "for ($i = 0; $i -lt $bytes.Length; $i++) { $bytes[$i] = 1 }",
    "[IO.File]::WriteAllBytes($file, $bytes)",
    "[IO.File]::SetLastWriteTimeUtc($file, $timestamp)",
  ].join("\n")], { windowsHide: true, env: { ...process.env, BACKUP_TEST_MEDIA: target } });
  assert.equal(edit.status, 0);
  assert.equal(store.operation(alice, "a")?.file_version, saved.file_version);
  await assert.rejects(store.verify(alice, saved.receipt_id), code(409));
  await assert.rejects(store.resolve(alice, saved.receipt_id, proof.evidence_id, true, () => {}), code(412));
  const changed = await store.check(alice, saved.receipt_id, saved.file_version);
  await store.resolve(alice, saved.receipt_id, changed.evidence_id, false, () => {});
  const c = await ready(store, "c", bytes, "../../CON.exe");
  const other = store.commit(alice, c.id, "c", c.body);
  assert.equal(other.relative_path, "photo/Media.bin");
  const v = await ready(store, "v", Buffer.from("video-bytes"), "clip.mp4");
  const videoReceipt = store.commit(alice, v.id, "v", v.body);
  assert.equal(videoReceipt.relative_path, "video/clip.mp4");
  assert.deepEqual(readFileSync(target), Buffer.alloc(bytes.length, 1));
});

test("album labels survive restart and cannot escape the selected folder", ntfs, async t => {
  const env = fixture(t);
  let store = env.open();
  for (const invalid of ["..", "../outside", "C:\\Windows", "a/b", "a".repeat(256)]) {
    assert.throws(() => store.create(alice, "bad", "photo.jpg", 1, null, invalid), code(400));
  }
  const examples = [
    ["Camera", "IMG.jpg", "Camera"],
    ["Camera", "VID.mp4", "Camera"],
    ["Screenshot", "IMG.jpg", "Screenshots"],
    ["Screenshots", "not-obvious.png", "Screenshots"],
    ["WhatsApp Images", "image.jpg", "WhatsApp Images"],
    ["ভ্রমণ", "trip.jpg", "ভ্রমণ"],
    ["CON", "reserved.jpg", "Other"],
    [null, "Screenshot_20261214.png", "Screenshots"],
    ["ScreenRecordings", "capture.mp4", "Screen recordings"],
  ] as const;
  for (const [index, [album, filename, folder]] of examples.entries()) {
    const op = "album-" + index;
    const data = Buffer.from(op);
    const { id, body } = await ready(store, op, data, filename, album);
    if (index === 0) {
      store.close();
      store = env.open();
      assert.throws(() => store.create(alice, op, filename, data.length, null, "Downloads"), code(409));
    }
    const receipt = store.commit(alice, id, op, body);
    assert.equal(receipt.relative_path, folder + "/" + filename);
    assert.deepEqual(readFileSync(path.join(env.root, folder, filename)), data);
    assert.deepEqual(await store.verify(alice, receipt.receipt_id), receipt);
  }
});

test("cleanup respects a running hash, and writes reject replacement folders or extra links", ntfs, async t => {
  const env = fixture(t);
  const store = env.open();
  const id = store.create(alice, "a", "a.jpg", bytes.length).upload_id;
  const second = store.create(alice, "b", "b.mp4", 2 ** 32).upload_id;
  const link = path.join(env.root, "user-file");
  linkSync(stage(env.root, store, second), link);
  assert.throws(() => store.patch(alice, second, 0, bytes), code(409));
  assert.equal(readFileSync(link).length, 0);
  unlinkSync(link);
  store.patch(alice, id, 0, bytes);
  env.advance();
  store.cleanup();
  assert.equal(store.status(alice, id).state, "HASHING");
  assert.throws(() => store.status(alice, second), code(410));
  assert.throws(() => store.cancel(bob, id), code(404));
  store.close();
  renameSync(env.root, env.root + "-disconnected");
  mkdirSync(env.root);
  assert.throws(env.open, code(503));
  assert.deepEqual(readdirSync(env.root), []);
});

for (const point of ["before-intent", "prepared", "published", "recorded", "cleaned"]) {
  test(`abrupt process exit after ${point} recovers one file and one matching receipt`, ntfs, async t => {
    const env = fixture(t);
    const store = env.open();
    const { id, body } = await ready(store, "operation");
    store.close();
    const script = `
      import { Storage } from ${JSON.stringify(new URL("../src/storage.js", import.meta.url))};
      const [root, db, point, id, json] = process.argv.slice(1);
      const store = new Storage(root, db, {
        checkpoint: step => { if (step === point) process.exit(83); }
      });
      store.commit("phone-a", id, "operation", JSON.parse(json));
    `;
    const child = spawnSync(process.execPath,
      ["--input-type=module", "-e", script, env.root, env.db, point, id, JSON.stringify(body)],
      { windowsHide: true, encoding: "utf8", timeout: 30_000 });
    assert.equal(child.status, 83, child.stderr);
    const reopened = env.open();
    const receipt = reopened.commit(alice, id, "operation", body);
    assert.equal(reopened.status(alice, id).state, "COMMITTED");
    assert.deepEqual(reopened.operation(alice, "operation", reopened.destinationId), receipt);
    assert.deepEqual(reopened.receipts(alice).receipts, [receipt]);
    assert.equal(reopened.digest(alice, id, body.sealed_version)?.sha256, body.source_sha256);
    assert.equal(env.passes(), 1);
    const files = readdirSync(env.root, { withFileTypes: true, recursive: true }).filter(entry => entry.isFile());
    assert.equal(files.length, 1);
    const saved = readFileSync(path.join(env.root, receipt.relative_path));
    assert.equal(createHash("sha256").update(saved).digest("hex"), body.source_sha256);
    assert.equal(receipt.sha256, body.source_sha256);
    assert.deepEqual(readdirSync(path.dirname(stage(env.root, reopened, id))), []);
  });
}

test("patchAsync writes and seals cleanly, and safeName sanitizes superscript COM and post-slice trailing dots", ntfs, async t => {
  const env = fixture(t);
  const store = env.open();
  const { upload_id: id1 } = store.create(alice, "async-op-1", "COM¹.jpg", bytes.length);
  const s1 = await store.patchAsync(alice, id1, 0, bytes.subarray(0, 6));
  assert.equal(s1.state, "RECEIVING");
  assert.equal(s1.durable_offset, 6);
  const s2 = await store.patchAsync(alice, id1, 6, bytes.subarray(6));
  assert.ok(s2.sealed_version);
  for (let i = 0; i < 250 && !store.digest(alice, id1, s2.sealed_version); i++) await delay(20);
  const digest = store.digest(alice, id1, s2.sealed_version);
  assert.ok(digest);
  const r1 = store.commit(alice, id1, "async-op-1", {
    destination_id: store.destinationId,
    sealed_version: s2.sealed_version,
    byte_length: bytes.length,
    source_sha256: digest.sha256,
  });
  assert.equal(path.basename(r1.relative_path), "Media.jpg");

  const otherBytes = Buffer.from("other sample photo bytes");
  const longWithDotAtBoundary = "a".repeat(115) + " . .jpg";
  const { upload_id: id2 } = store.create(alice, "async-op-2", longWithDotAtBoundary, otherBytes.length);
  const s3 = await store.patchAsync(alice, id2, 0, otherBytes);
  assert.ok(s3.sealed_version);
  for (let i = 0; i < 250 && !store.digest(alice, id2, s3.sealed_version); i++) await delay(20);
  const d2 = store.digest(alice, id2, s3.sealed_version)!;
  const r2 = store.commit(alice, id2, "async-op-2", {
    destination_id: store.destinationId,
    sealed_version: s3.sealed_version,
    byte_length: otherBytes.length,
    source_sha256: d2.sha256,
  });
  const stem = path.basename(r2.relative_path, ".jpg");
  assert.equal(stem.endsWith(" ") || stem.endsWith("."), false);
});

test("startup isolates a corrupted COMMITTING intent without blocking valid intents", ntfs, async t => {
  const env = fixture(t);
  const store = env.open();
  const a = await ready(store, "op-bad", Buffer.from("bad-intent-bytes"), "bad.jpg");
  const b = await ready(store, "op-good", Buffer.from("good-intent-bytes"), "good.jpg");
  const badStage = stage(env.root, store, a.id);
  store.close();

  const childScript = `
    import { Storage } from ${JSON.stringify(new URL("../src/storage.js", import.meta.url))};
    const [root, db, id, op, json] = process.argv.slice(1);
    const store = new Storage(root, db, {
      checkpoint: step => { if (step === "prepared") process.exit(83); }
    });
    store.commit("phone-a", id, op, JSON.parse(json));
  `;
  const res = spawnSync(process.execPath,
    ["--input-type=module", "-e", childScript, env.root, env.db, b.id, "op-good", JSON.stringify(b.body)],
    { windowsHide: true, encoding: "utf8", timeout: 30_000 });
  assert.equal(res.status, 83, res.stderr);

  // Stage a second corrupted COMMITTING intent (missing .part file) alongside valid b.id.
  const rawDb = new DatabaseSync(env.db);
  rawDb.prepare("UPDATE uploads SET state='COMMITTING', final_name='photo/bad.jpg' WHERE upload_id=?").run(a.id);
  rawDb.close();
  unlinkSync(badStage);

  const reopened = env.open();
  assert.equal(reopened.status(alice, a.id).state, "FAILED");
  assert.throws(() => reopened.operation(alice, "op-bad", reopened.destinationId), code(409));
  assert.equal(reopened.status(alice, b.id).state, "COMMITTED");
  assert.equal(reopened.receipts(alice).receipts.length, 1);
});

test("hash worker applies exponential backoff and marks FAILED after 3 failures", ntfs, async t => {
  const parent = realpathSync.native(tmpdir());
  const dir = mkdtempSync(path.join(parent, "storage-test-"));
  const root = path.join(dir, "photos");
  const db = path.join(dir, "state.db");
  mkdirSync(root);
  let now = 1_000_000;
  let attempts = 0;
  const store = new Storage(root, db, {
    now: () => now,
    maxHashWorkers: 1,
    hashRetryBaseMs: 100,
    hashWorkerFactory: async () => {
      attempts++;
      throw new StorageError(503, "Simulated hash failure");
    },
  });
  t.after(() => {
    store.close();
    rmSync(dir, { recursive: true, maxRetries: 5 });
  });

  const { upload_id: id } = store.create(alice, "hash-fail-op", "photo.jpg", bytes.length);
  const { sealed_version: seal } = store.patch(alice, id, 0, bytes);
  assert.ok(seal);

  // Failure 1 -> SEALED with 100ms backoff
  assert.equal(store.digest(alice, id, seal), null);
  await delay(20);
  assert.equal(attempts, 1);
  assert.equal(store.status(alice, id).state, "SEALED");

  // Rapid poll before backoff elapses must not invoke worker
  assert.equal(store.digest(alice, id, seal), null);
  await delay(20);
  assert.equal(attempts, 1);

  // Advance past 100ms -> Failure 2 -> SEALED with 200ms backoff
  now += 150;
  assert.equal(store.digest(alice, id, seal), null);
  await delay(20);
  assert.equal(attempts, 2);

  // Advance past 200ms -> Failure 3 -> permanent FAILED
  now += 250;
  assert.equal(store.digest(alice, id, seal), null);
  await delay(20);
  assert.equal(attempts, 3);
  assert.equal(store.status(alice, id).state, "FAILED");
});

test("cleanup removes expired and orphaned .part files while preserving active transfers", ntfs, t => {
  const env = fixture(t);
  const store = env.open();
  const { upload_id: expiredId } = store.create(alice, "old-op", "old.jpg", 64);
  env.advance();

  const { upload_id: activeId } = store.create(alice, "active-op", "active.jpg", 64);
  store.patch(alice, activeId, 0, Buffer.from("partial"));

  const orphanId = "00000000-0000-4000-8000-000000000123";
  const orphanFile = stage(env.root, store, orphanId);
  writeFileSync(orphanFile, "orphan");
  const twoHoursAgo = new Date(Date.now() - 2 * 60 * 60 * 1000);
  utimesSync(orphanFile, twoHoursAgo, twoHoursAgo);

  const removed = store.cleanup();
  assert.equal(removed, 2);
  assert.equal(existsSync(stage(env.root, store, activeId)), true);
  assert.equal(existsSync(stage(env.root, store, expiredId)), false);
  assert.equal(existsSync(orphanFile), false);
});
