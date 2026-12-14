import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { setTimeout as wait } from "node:timers/promises";

// Use a disposable Android emulator with the debug build already installed.
const serial = process.argv[2];
assert.match(serial, /^emulator-\d+$/);
const adb = join(process.env.LOCALAPPDATA, "Android/Sdk/platform-tools/adb.exe");
const run = (...args) => execFileSync(adb, ["-s", serial, ...args], { windowsHide: true, timeout: 30000 });
const shell = (...args) => run("shell", ...args).toString().trim();
const out = join(import.meta.dirname, "../app/build/layout");
mkdirSync(out, { recursive: true });
const original = ["size", "density"].map(k => shell("wm", k).match(/Override \w+: (\S+)/)?.[1] ?? "reset");
const font = shell("settings", "get", "system", "font_scale");
const pkg = "com.backup.mobile";
const save = name => writeFileSync(join(out, name + ".png"), run("exec-out", "screencap", "-p"));
async function screen(name) {
  await wait(650);
  const file = "/sdcard/backup-layout-" + process.pid + ".xml";
  shell("uiautomator", "dump", file);
  const xml = shell("cat", file);
  shell("rm", file);
  save(name);
  const nodes = [...xml.matchAll(/<node [^>]+>/g)].filter(([tag]) => tag.includes('package="' + pkg + '"')).map(([tag]) => {
    const label = tag.match(/ text="([^"]+)"/)?.[1] || tag.match(/content-desc="([^"]+)"/)?.[1];
    const bounds = tag.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/)?.slice(1).map(Number);
    return { label, bounds };
  }).filter(n => n.label && n.bounds);
  console.log(name, nodes.slice(0, 12).map(n => n.label.slice(0, 25)).join(" | "));
  assert.ok(nodes.length, name);
  return nodes;
}
function tap(nodes, label, long = false) {
  const node = nodes.find(n => n.label === label);
  assert.ok(node, label);
  const [x,y,r,b] = node.bounds;
  assert.ok(r > x && b > y);
  const point = [String(Math.floor((x+r)/2)), String(Math.floor((y+b)/2))];
  if (long) shell("input", "swipe", ...point, ...point, "750");
  else shell("input", "tap", ...point);
}
try {
  for (const [size, dpi, scale] of [["640x960",320,2],["1280x640",320,1.3],["1080x2340",440,1],["1920x1200",240,1]]) {
    const uploads = process.argv.includes("--uploads");
    if (uploads && size !== "1080x2340") continue;
    const viewerOnly = process.argv.includes("--viewer");
    if (viewerOnly && size !== "1280x640" && size !== "1920x1200") continue;
    shell("wm", "size", size);
    shell("wm", "density", String(dpi));
    shell("settings","put","system","font_scale",String(scale));
    shell("am", "start", "-S", "-W", "-n", pkg + "/.MainActivity");
    await wait(1300);
    const photos = await screen(size + "-photos");
    if (uploads) {
      async function modes(start, name) {
        tap(start, "Settings");
        await wait(850);
        shell("input","swipe","540","1720","540","1020","550");
        const nodes = await screen(name);
        for (const label of ["Battery saver (1)", "Balanced (2)", "Fast (4)", "High performance (6)", "Adaptive (1–6)"]) {
          assert.ok(nodes.some(n => n.label === label), label);
        }
        return nodes;
      }
      const first = await modes(photos, "uploads-default");
      assert.ok(first.some(n => n.label.startsWith("Up to 2 files")));
      tap(first, "High performance (6)");
      await wait(800);
      shell("am", "start", "-S", "-W", "-n", pkg + "/.MainActivity");
      await wait(1300);
      const reopened = await modes(await screen("uploads-relaunch"), "uploads-saved");
      assert.ok(reopened.some(n => n.label.startsWith("Up to 6 files")));
      tap(reopened, "Adaptive (1–6)");
      const adaptive = await screen("uploads-adaptive");
      assert.ok(adaptive.some(n => n.label.startsWith("Uses 1 file")));
      tap(adaptive, "Balanced (2)");
      assert.ok((await screen("uploads-restored")).some(n => n.label.startsWith("Up to 2 files")));
      continue;
    }
    if (size === "640x960") {
      shell("input", "swipe", "320", "690", "320", "175", "175");
      const bottom = await screen(size + "-scroll");
      assert.ok(bottom.some(n => n.label === "Load samples"));
    }
    if (size === "1280x640" || size === "1920x1200") {
      tap(photos, "Load samples");
      let grid = await screen(size + "-grid");
      const tile = () => grid.find(n => /^(Photo|Video) .+, /.test(n.label));
      if (!tile()) {
        shell("input","swipe","600","530","600","155","300");
        grid = await screen(size + "-tiles");
      }
      assert.ok(tile(), "Sample photo");
      tap(grid, tile().label);
      const viewer = await screen(size + "-viewer");
      assert.ok(viewer.some(n => n.label === "Back up now"));
      tap(viewer, "Close viewer");
      if (viewerOnly) continue;
      await wait(450);
      tap(grid, tile().label, true);
      const selected = await screen(size + "-selection");
      assert.ok(selected.some(n => n.label.startsWith("Back up")));
      tap(selected, "Cancel selection");
      await wait(450);
    }
    tap(photos, "History");
    const history = await screen(size + "-history");
    assert.ok(history.some(n => /queue is clear|queued|Completed|Upload History/i.test(n.label)));
    tap(history, "Settings");
    const settings = await screen(size + "-settings");
    assert.ok(settings.some(n => n.label === "Backup preferences"));
    if (size === "1080x2340") {
      shell("input","swipe","540","1920","540","320","180");
      const pairing = await screen(size + "-pairing");
      tap(pairing, "Enter pairing link instead");
      const dialog = await screen(size + "-dialog");
      tap(dialog, "Cancel");
    }
  }
} finally {
  shell("wm","size",original[0]);
  shell("wm","density",original[1]);
  if (font === "null") shell("settings","delete","system","font_scale");
  else shell("settings","put","system","font_scale",font);
}
