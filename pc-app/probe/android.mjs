import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { readFileSync, readdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import { Probe } from "./runner.mjs";

const adb = join(process.env.LOCALAPPDATA, "Android", "Sdk", "platform-tools", "adb.exe");
const device = process.argv[2];
const parallel = process.argv.includes("--parallel");
const expected = parallel ? 8 : 2;
assert.match(device, /^emulator-\d+$/);
function run(...args) {
  return execFileSync(adb, ["-s", device, ...args], { windowsHide: true, encoding: "utf8", timeout: 160000 });
}
const apk = resolve(import.meta.dirname, "../../mobile-app/app/build/outputs/apk");
for (const file of ["debug/app-debug.apk", "androidTest/debug/app-debug-androidTest.apk"]) {
  assert.match(run("install", "-r", "-t", join(apk, file)), /Success/);
}
const exe = resolve(import.meta.dirname, process.argv.includes("--unpacked")
  ? "../build/probe/win-unpacked/Mobile Backup Probe.exe" : "../build/probe-installed/Mobile Backup Probe.exe");
const probe = new Probe(exe);
const second = process.argv.includes("--multi") ? new Probe(exe) : null;
const port = "tcp:49484";
const otherPort = "tcp:49485";
let otherMapped = false;
let mapped = false;
try {
  const { link } = await probe.start("--connector", "--android");
  assert.ok(/^backuppair:\/\/127\.0\.0\.1:49484\?fp=[a-f0-9]{64}&n=[a-zA-Z0-9_-]+$/.test(link));
  run("reverse", "--no-rebind", port, port);
  mapped = true;
  const extra = [];
  let otherLink;
  if (second) {
    const server = await second.start("--connector");
    assert.match(server.link, /^backuppair:\/\/127\.0\.0\.1:\d+\?fp=[a-f0-9]{64}&n=[a-zA-Z0-9_-]+$/);
    otherLink = server.link.replace(":" + server.port + "?", ":49485?");
    run("reverse", "--no-rebind", otherPort, "tcp:" + server.port);
    otherMapped = true;
    extra.push("-e", "otherPc", "'" + otherLink + "'");
  }
  const result = run("shell", "am", "instrument", "-w", "-e", "pairingLink", "'" + link + "'",
    ...extra, "-e", "parallel", String(parallel), "com.backup.mobile.test/androidx.test.runner.AndroidJUnitRunner");
  console.log(result.replaceAll(link, "[redacted]").replaceAll(otherLink ?? link, "[redacted]"));
  assert.match(result, /ConnectorRoundTripTest:\./);
  assert.match(result, /RoomMigrationTest:\./);
  assert.match(result, /OK \(\d+ tests\)/);
  const first = await verifyFiles(probe, expected);
  if (process.argv.includes("--albums")) {
    assert.ok(first.some(item => item.relative_path.startsWith("Camera/round-trip-")));
    assert.ok(first.some(item => item.relative_path.startsWith("Screenshots/cancel-round-trip-")));
    console.log("Verified Camera and Screenshots directories and file contents");
  }
  if (second) {
    const [copy] = await verifyFiles(second, 1);
    if (process.argv.includes("--albums")) assert.ok(copy.relative_path.startsWith("Screenshots/"));
    assert.ok(first.some(item => item.sha256 === copy.sha256 && item.receipt_id !== copy.receipt_id));
  }
} finally {
  if (otherMapped) run("reverse", "--remove", otherPort);
  if (mapped) run("reverse", "--remove", port);
  await second?.dispose();
  await probe.dispose();
}

async function verifyFiles(probe, expected) {
  await probe.interrupt();
  const db = new DatabaseSync(join(probe.root, "backup.db"), { readOnly: true });
  const rows = db.prepare("SELECT receipt FROM uploads WHERE state='COMMITTED'").all();
  db.close();
  // One resumed photo and one distinct cancelled-then-retried photo.
  // The manual duplicate of the first photo must reuse its receipt.
  const receipts = rows.map(row => JSON.parse(row.receipt));
  assert.equal(receipts.length, expected);
  assert.equal(new Set(receipts.map(item => item.sha256)).size, expected);
  assert.equal(new Set(receipts.map(item => item.relative_path)).size, expected);
  const media = join(probe.root, "media");
  assert.equal(readdirSync(media, { recursive: true, withFileTypes: true }).filter(entry => entry.isFile()).length, expected);
  for (const receipt of receipts) {
    const saved = readFileSync(join(media, receipt.relative_path));
    const digest = createHash("sha256").update(saved).digest("hex");
    assert.equal(receipt.sha256, digest);
    console.log({ bytes: saved.length, digest });
  }
  return receipts;
}
