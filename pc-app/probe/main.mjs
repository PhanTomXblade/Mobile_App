import { app, safeStorage } from "electron";
import { DatabaseSync } from "node:sqlite";
import { createServer } from "node:https";
import { join } from "node:path";
import { writeFileSync, mkdirSync, existsSync } from "node:fs";
import { setTimeout as delay } from "node:timers/promises";
import { Storage } from "../build/pc-app/src/storage.js";
import { connector } from "../build/pc-app/src/server.js";
import { Pairing } from "../build/pc-app/src/pairing.js";
import { identity } from "../build/pc-app/src/identity.js";
import { Server } from "@tus/server";
import { FileStore } from "@tus/file-store";
import { generate } from "selfsigned";

const run = process.argv.find(arg => /^--run=[a-f0-9-]{36}$/.test(arg));
if (!run || !app.isPackaged) app.exit(2);
const root = join(app.getPath("temp"), "backup-probe-" + run.slice(6));
app.setPath("userData", root);
app.on("window-all-closed", () => {});

async function exercise(starts) {
  const media = join(root, "media");
  mkdirSync(media, { recursive: true });
  const { tls, fingerprint } = await identity(join(root, "identity"), safeStorage);
  while (!existsSync(join(root, "Local State"))) {
    await delay(100);
  }
  const pairing = new Pairing(join(root, "phones.db"), async () => true);
  const storage = new Storage(media, join(root, "backup.db"), {
    checkpoint: point => {
      if (process.argv.includes("--fault=" + point)) process.reallyExit(83);
    }
  });
  const server = connector(tls, storage, pairing, () => false);
  const host = "127.0.0.1";
  server.listen(process.argv.includes("--android") ? 49484 : 0, host, () => {
    const port = server.address().port;
    const link = pairing.invite(host, port, fingerprint);
    writeFileSync(join(root, "ready-" + starts), JSON.stringify({ port, cert: tls.cert, link }));
  });
  setTimeout(() => app.quit(), 600000).unref();
}

async function start() {
  const db = new DatabaseSync(join(root, "probe.sqlite"));
  db.exec("CREATE TABLE IF NOT EXISTS starts (n INTEGER PRIMARY KEY)");
  const starts = Number(db.prepare("INSERT INTO starts DEFAULT VALUES").run().lastInsertRowid);
  if (process.argv.includes("--connector")) return exercise(starts);
  const tls = await generate([{ name: "commonName", value: "localhost" }], {
    extensions: [{ name: "subjectAltName", altNames: [{ type: 7, ip: "127.0.0.1" }] }]
  });
  const tus = new Server({
    path: "/uploads", relativeLocation: true, maxSize: 8 * 1024 * 1024,
    datastore: new FileStore({ directory: join(root, "files") })
  });
  const server = createServer({ cert: tls.cert, key: tls.private }, (req, res) => {
    if (req.headers.authorization !== "Bearer " + run.slice(6)) {
      res.writeHead(401).end();
      return;
    }
    void tus.handle(req, res);
  });
  server.listen(0, "127.0.0.1", () => {
    writeFileSync(join(root, "ready-" + starts), JSON.stringify({
      port: server.address().port, cert: tls.cert, electron: process.versions.electron,
      node: process.versions.node, sqlite: db.prepare("SELECT sqlite_version() AS v").get().v,
      starts, rss: process.memoryUsage().rss
    }));
  });
  setTimeout(() => app.quit(), 120000).unref();
}

app.whenReady().then(start).catch(err => {
  writeFileSync(join(root, "error"), String(err));
  app.exit(1);
});
