import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { randomUUID } from "node:crypto";
import { once } from "node:events";
import { existsSync, mkdirSync, readFileSync, realpathSync, rmSync } from "node:fs";
import { Agent, request } from "node:https";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as delay } from "node:timers/promises";

const temp = realpathSync.native(tmpdir());
const defaultExe = join(process.env.LOCALAPPDATA, "Programs", "mobile-backup-probe", "Mobile Backup Probe.exe");

export class Probe {
  run = randomUUID();
  root = join(temp, "backup-probe-" + this.run);
  starts = 0;
  agent = new Agent({ keepAlive: true, maxSockets: 1 });

  constructor(executable = defaultExe) {
    this.executable = executable;
    mkdirSync(this.root);
  }

  async start(...args) {
    this.child = spawn(this.executable, ["--run=" + this.run, ...args], {
      windowsHide: true, stdio: "ignore",
      env: { ...process.env, TEMP: temp, TMP: temp }
    });
    await once(this.child, "spawn");
    const ready = join(this.root, "ready-" + ++this.starts);
    const failure = join(this.root, "error");
    for (let i = 0; i < 200; i++) {
      if (existsSync(failure)) throw Error(readFileSync(failure, "utf8"));
      if (existsSync(ready)) {
        const text = readFileSync(ready, "utf8");
        if (text) {
          this.server = JSON.parse(text);
          return this.server;
        }
      }
      if (this.child.exitCode !== null) throw Error("Probe exited " + this.child.exitCode);
      await delay(100);
    }
    throw Error("Probe startup timeout");
  }

  async waitForExit() {
    if (this.child.exitCode === null) {
      await once(this.child, "exit", { signal: AbortSignal.timeout(15000) });
    }
    return this.child.exitCode;
  }

  async interrupt() {
    this.agent.destroy();
    if (this.child?.pid && this.child.exitCode === null && !this.child.killed) {
      this.child.kill();
      await this.waitForExit();
    }
  }

  async dispose() {
    await this.interrupt();
    // Only remove the temporary run directory this instance created.
    assert.equal(realpathSync.native(this.root), join(temp, "backup-probe-" + this.run));
    rmSync(this.root, { recursive: true, maxRetries: 8 });
  }

  send(method, path, headers, data) {
    return new Promise((resolve, reject) => {
      const req = request({
        host: "127.0.0.1", port: this.server.port, ca: this.server.cert, method, path, agent: this.agent,
        headers: { "Tus-Resumable": "1.0.0", Authorization: "Bearer " + this.run, ...headers }
      }, res => {
        const chunks = [];
        res.on("data", chunk => chunks.push(chunk));
        res.once("error", reject);
        res.once("end", () => resolve({
          statusCode: res.statusCode, headers: res.headers, body: Buffer.concat(chunks).toString("utf8")
        }));
      });
      req.once("error", reject);
      req.setTimeout(15000, () => req.destroy(Error("Timeout")));
      req.end(data);
    });
  }
}
