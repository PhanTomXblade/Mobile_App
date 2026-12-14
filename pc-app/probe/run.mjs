import { randomBytes, createHash } from "node:crypto";
import { readFileSync, statSync } from "node:fs";
import { release } from "node:os";
import { basename, join } from "node:path";
import assert from "node:assert/strict";
import { Probe } from "./runner.mjs";

const probe = new Probe(process.argv[2]);
const source = randomBytes(5 * 1024 * 1024);
const split = 2 * 1024 * 1024;
const sha256 = data => createHash("sha256").update(data).digest("hex");

async function patch(path, start, end) {
  const res = await probe.send("PATCH", path, {
    "Content-Type": "application/offset+octet-stream", "Content-Length": end - start,
    "Upload-Offset": start
  }, source.subarray(start, end));
  assert.equal(res.statusCode, 204);
  assert.equal(Number(res.headers["upload-offset"]), end);
}
try {
  await probe.start();
  const post = await probe.send("POST", "/uploads", { "Upload-Length": source.length });
  assert.equal(post.statusCode, 201);
  const path = post.headers.location;
  await patch(path, 0, split);
  const startTime = Date.now();
  await probe.interrupt();
  const server = await probe.start();
  const head = await probe.send("HEAD", path);
  assert.equal(head.statusCode, 200);
  const offset = Number(head.headers["upload-offset"]);
  assert.equal(offset, split);
  const recoveryMs = Date.now() - startTime;
  await patch(path, offset, source.length);
  const file = join(probe.root, "files", basename(path));
  assert.equal(sha256(readFileSync(file)), sha256(source));
  const { node, electron, starts, sqlite, rss } = server;
  console.log(JSON.stringify({ windows: release(), node, electron, sqlite, starts, offset,
    recoveryMs, startupRss: rss, sent: source.length, diskBytes: statSync(file).size,
    sha256: sha256(source) }, null, 2));
} finally {
  await probe.dispose();
}
