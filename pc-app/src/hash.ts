import { createHash } from "node:crypto";
import { closeSync, fstatSync, openSync, readSync } from "node:fs";
import { parentPort, workerData } from "node:worker_threads";
import { version } from "./volume.js";

// Read a single opened file to EOF. A concurrent replacement or size change
// invalidates the result even if the path still exists when the pass ends.
const { file, expected } = workerData;
const fd = openSync(file, "r");
try {
  const before = fstatSync(fd, { bigint: true });
  if (!before.isFile() || version(before) !== expected) throw Error("File changed");
  const hash = createHash("sha256");
  const buffer = Buffer.allocUnsafe(1024 * 1024);
  let length = 0;
  for (;;) {
    const count = readSync(fd, buffer);
    if (!count) break;
    hash.update(buffer.subarray(0, count));
    length += count;
  }
  if (BigInt(length) !== before.size || version(fstatSync(fd, { bigint: true })) !== expected) {
    throw Error("File changed during verification");
  }
  parentPort!.postMessage({ byte_length: length, sha256: hash.digest("hex") });
} finally {
  closeSync(fd);
}
