// Run on an unpaired disposable emulator with video access. Supply a 30s MP4 test pattern.
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { writeFileSync } from "node:fs";
import { resolve, join } from "node:path";
import { randomUUID } from "node:crypto";
import { setTimeout as wait } from "node:timers/promises";

const serial = process.argv[2];
assert.match(serial, /^emulator-\d+$/);
const out = resolve(import.meta.dirname, "../app/build");
const adb = join(process.env.LOCALAPPDATA, "Android/Sdk/platform-tools/adb.exe");
const run = (...args) => execFileSync(adb, ["-s", serial, ...args], { windowsHide: true, timeout: 60000 });
const shell = (...args) => run("shell", ...args).toString().trim();
const pkg = "com.backup.mobile";
const id = randomUUID();
const clip = "/sdcard/Movies/ClouDroid-" + id + ".mp4";
const xml = "/sdcard/" + id + ".xml";
const scan = () => shell("am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file://" + clip);
function capture(name) {
  writeFileSync(join(out, "video-" + name + ".png"), run("exec-out","screencap","-p"));
}
function tree(name) {
  shell("uiautomator","dump",xml);
  const tags = [...shell("cat",xml).matchAll(/<node [^>]+>/g)].map(m => m[0])
    .filter(tag => tag.includes('package="' + pkg + '"'));
  const nodes = tags.map(tag => ({
    text: tag.match(/content-desc="([^"]+)"/)?.[1] || tag.match(/ text="([^"]+)"/)?.[1],
    rect: tag.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/)?.slice(1).map(Number),
  })).filter(n => n.text && n.rect);
  console.log(name, nodes.map(n => n.text.slice(0,22)).join(" | "));
  capture(name);
  return nodes;
}
function tap(nodes, label, fraction = 0.5) {
  const item = nodes.find(n => n.text === label || n.text.includes(label));
  assert.ok(item, label);
  const [x,y,r,b] = item.rect;
  shell("input","tap",String(Math.floor(x+(r-x)*fraction)),String(Math.floor((y+b)/2)));
}
const originalSize = shell("wm","size").match(/Override size: (\S+)/)?.[1] ?? "reset";
const times = nodes => nodes.filter(n => /^\d+:\d\d$/.test(n.text)).map(n => Number(n.text.split(":")[1]));
assert.match(run("install","-r","-t",join(out,"outputs/apk/debug/app-debug.apk")).toString(), /Success/);
assert.match(shell("dumpsys","package",pkg), /READ_MEDIA_VIDEO: granted=true/);
try {
  run("push",join(out,"ClouDroid-playback-test.mp4"),clip);
  scan();
  await wait(1200);
  shell("am","start","-S","-W","-n",pkg+"/.MainActivity");
  await wait(1200);
  let nodes = tree("gallery");
  if (!nodes.some(n => n.text.includes(id))) {
    shell("input","swipe","530","1700","530","400","350");
    await wait(750);
    nodes = tree("scroll");
  }
  tap(nodes,id);
  await wait(600);
  tap(tree("preview"),"Play video");
  await wait(500);
  const playing = tree("playing");
  tap(playing,"Pause");
  const paused = tree("paused");
  assert.ok(paused.some(n => n.text === "Play") && times(paused)[0] > 0);
  tap(paused,"Seek video",0.65);
  const sought = tree("seek");
  assert.ok(times(sought)[0] > 12);
  shell("wm","size","1520x800");
  await wait(1300);
  const rotated = tree("landscape");
  assert.ok(Math.abs(times(rotated)[0]-times(sought)[0]) < 2);
  tap(rotated,"Play");
  await wait(1500);
  shell("input","keyevent","KEYCODE_HOME");
  await wait(600);
  shell("am","start","-W","-n",pkg+"/.MainActivity");
  await wait(900);
  const resumed = tree("returned");
  assert.ok(resumed.some(n => n.text === "Play"));
  assert.ok(times(resumed)[0] > times(rotated)[0]);
  tap(resumed,"Seek video",0.94);
  tap(resumed,"Play");
  await wait(3500);
  tap(tree("ended"),"Replay");
  await wait(800);
  const replay = tree("replay");
  assert.ok(times(replay)[0] < 8);
  shell("input","keyevent","KEYCODE_BACK");
  assert.ok(tree("back").some(n => n.text === "Play video"));
} finally {
  shell("wm","size",originalSize);
  shell("rm","-f",clip,xml);
  scan();
}
