import { spawn, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const ROOT_DIR = path.resolve(__dirname, '..');
const MOBILE_DIR = path.join(ROOT_DIR, 'mobile-app');
const PC_DIR = path.join(ROOT_DIR, 'pc-app');
const CONTRACTS_DIR = path.join(ROOT_DIR, 'contracts');

const APP_ID = 'com.backup.mobile';
const MAIN_ACTIVITY = `${APP_ID}/.MainActivity`;

function isWindows() {
  return process.platform === 'win32';
}

function getJavaMajorVersion(javaExe) {
  const res = spawnSync(javaExe, ['-version'], { encoding: 'utf8' });
  const text = `${res.stdout || ''}\n${res.stderr || ''}`;
  const match = text.match(/version\s+"(\d+)(?:\.(\d+))?/);
  if (!match) return null;
  const major = Number(match[1]);
  return major === 1 && match[2] ? Number(match[2]) : major;
}

function resolveJavaHome() {
  const exeName = isWindows() ? 'java.exe' : 'java';
  const candidates = [];

  if (process.env.JAVA_HOME) {
    candidates.push(process.env.JAVA_HOME);
  }

  const jdksDirs = [
    path.join(os.homedir(), '.jdks'),
    ...(isWindows()
      ? [
          'C:\\Program Files\\Java',
          'C:\\Program Files\\Eclipse Adoptium',
          'C:\\Program Files\\Microsoft',
        ]
      : ['/Library/Java/JavaVirtualMachines']),
  ];

  for (const base of jdksDirs) {
    if (!fs.existsSync(base)) continue;
    for (const entry of fs.readdirSync(base, { withFileTypes: true })) {
      if (!entry.isDirectory()) continue;
      if (entry.name.startsWith('.')) continue;
      candidates.push(path.join(base, entry.name));
      candidates.push(path.join(base, entry.name, 'Contents', 'Home'));
    }
  }

  let fallback = null;
  for (const dir of candidates) {
    const javaExe = path.join(dir, 'bin', exeName);
    if (!fs.existsSync(javaExe)) continue;
    const major = getJavaMajorVersion(javaExe);
    if (major === 17) return dir;
    if (!fallback && major && major >= 17 && major < 25) {
      fallback = dir;
    }
  }

  if (fallback) return fallback;

  throw new Error(
    'Could not find JDK 17 (required by Gradle 8.10.2 / AGP 8.7.3). ' +
      'Install JDK 17 or set JAVA_HOME to your JDK 17 directory.'
  );
}

function buildGradleEnv(extraEnv = {}) {
  const javaHome = resolveJavaHome();
  const sep = isWindows() ? ';' : ':';
  return {
    ...process.env,
    ...extraEnv,
    JAVA_HOME: javaHome,
    PATH: `${path.join(javaHome, 'bin')}${sep}${process.env.PATH || ''}`,
  };
}

function resolveAndroidSdkDir() {
  const localProps = path.join(MOBILE_DIR, 'local.properties');
  if (fs.existsSync(localProps)) {
    const content = fs.readFileSync(localProps, 'utf8');
    for (const line of content.split(/\r?\n/)) {
      const trimmed = line.trim();
      if (trimmed.startsWith('sdk.dir=')) {
        let sdk = trimmed.slice('sdk.dir='.length).trim();
        sdk = sdk.replace(/\\:/g, ':').replace(/\\\\/g, '\\');
        if (fs.existsSync(sdk)) return sdk;
      }
    }
  }

  const envSdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
  if (envSdk && fs.existsSync(envSdk)) return envSdk;

  const defaultSdk = isWindows()
    ? path.join(process.env.LOCALAPPDATA || path.join(os.homedir(), 'AppData', 'Local'), 'Android', 'Sdk')
    : path.join(os.homedir(), 'Android', 'Sdk');

  if (fs.existsSync(defaultSdk)) return defaultSdk;
  throw new Error('Could not locate Android SDK. Set ANDROID_HOME or configure mobile-app/local.properties.');
}

function resolveAdb(sdkDir) {
  const adb = path.join(sdkDir, 'platform-tools', isWindows() ? 'adb.exe' : 'adb');
  if (!fs.existsSync(adb)) {
    throw new Error(`adb not found at ${adb}`);
  }
  return adb;
}

function resolveEmulator(sdkDir) {
  const emulator = path.join(sdkDir, 'emulator', isWindows() ? 'emulator.exe' : 'emulator');
  if (!fs.existsSync(emulator)) {
    throw new Error(`Android emulator not found at ${emulator}`);
  }
  return emulator;
}

function runSyncOrExit(command, args, options = {}) {
  const res = spawnSync(command, args, {
    stdio: 'inherit',
    ...options,
  });
  if (res.error) {
    throw res.error;
  }
  if (res.status !== 0) {
    process.exit(res.status ?? 1);
  }
}

function runGradle(gradleArgs, serial = null) {
  const env = buildGradleEnv(serial ? { ANDROID_SERIAL: serial } : {});
  console.log(`[gradle] JAVA_HOME=${env.JAVA_HOME}`);
  if (serial) {
    console.log(`[gradle] ANDROID_SERIAL=${serial}`);
  }
  console.log(`[gradle] running: gradlew ${gradleArgs.join(' ')}`);

  if (isWindows()) {
    runSyncOrExit('cmd.exe', ['/c', 'gradlew.bat', ...gradleArgs], {
      cwd: MOBILE_DIR,
      env,
    });
  } else {
    runSyncOrExit('./gradlew', gradleArgs, {
      cwd: MOBILE_DIR,
      env,
    });
  }
}

function runNpm(cwd, npmArgs) {
  const npmCmd = isWindows() ? 'cmd.exe' : 'npm';
  const args = isWindows() ? ['/c', 'npm', ...npmArgs] : npmArgs;
  runSyncOrExit(npmCmd, args, { cwd });
}

function getAdbDevices(adb) {
  const res = spawnSync(adb, ['devices'], { encoding: 'utf8' });
  if (res.status !== 0) {
    throw new Error(res.stderr || 'Failed to run adb devices');
  }
  const devices = [];
  for (const line of res.stdout.split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('List of devices') || trimmed.startsWith('*')) continue;
    const parts = trimmed.split(/\s+/);
    if (parts.length >= 2) {
      devices.push({ serial: parts[0], state: parts[1] });
    }
  }
  return devices;
}

function listAvds(emulator) {
  const res = spawnSync(emulator, ['-list-avds'], { encoding: 'utf8' });
  if (res.status !== 0) return [];
  return res.stdout
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter(Boolean);
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function ensureDeviceOrStartEmulator(sdkDir, requestedAvd, usbOnly = false) {
  const adb = resolveAdb(sdkDir);
  let devices = getAdbDevices(adb);
  const candidates = usbOnly
    ? devices.filter((d) => !d.serial.startsWith('emulator-'))
    : devices;

  let online = candidates.find((d) => d.state === 'device');
  if (online) {
    return { adb, serial: online.serial };
  }

  const unauthorized = candidates.find((d) => d.state === 'unauthorized');
  if (unauthorized) {
    throw new Error(
      `Device ${unauthorized.serial} is unauthorized. Accept the USB debugging prompt on your device and retry.`
    );
  }

  if (usbOnly) {
    throw new Error(
      'No physical Android device detected over USB. ' +
        'Connect your phone with a USB data cable, enable Developer options -> USB debugging, and accept the RSA prompt.'
    );
  }

  const booting = devices.find((d) => d.state === 'offline');
  if (!booting) {
    const emulator = resolveEmulator(sdkDir);
    const avds = listAvds(emulator);
    if (avds.length === 0) {
      throw new Error(
        'No Android device connected and no AVD found. ' +
          'Connect a phone with USB debugging or create an emulator in Android Studio.'
      );
    }
    const avd = requestedAvd && avds.includes(requestedAvd) ? requestedAvd : avds[0];
    if (requestedAvd && avd !== requestedAvd) {
      console.warn(`[emulator] AVD "${requestedAvd}" not found; using "${avd}" instead.`);
    }
    console.log(`[emulator] Starting AVD "${avd}"...`);
    const child = spawn(emulator, ['-avd', avd], {
      detached: true,
      stdio: 'ignore',
    });
    child.unref();
  } else {
    console.log(`[emulator] Waiting for ${booting.serial} to finish booting...`);
  }

  const deadline = Date.now() + 180_000;
  let serial = null;

  while (Date.now() < deadline) {
    devices = getAdbDevices(adb);
    online = devices.find((d) => d.state === 'device');
    if (online) {
      serial = online.serial;
      const bootProp = spawnSync(adb, ['-s', serial, 'shell', 'getprop', 'sys.boot_completed'], {
        encoding: 'utf8',
      });
      if ((bootProp.stdout || '').trim() === '1') {
        console.log(`[emulator] ${serial} is ready.`);
        return { adb, serial };
      }
    }
    await sleep(2000);
  }

  throw new Error('Timed out waiting for Android device/emulator to boot.');
}

async function runAndroid(args) {
  let requestedAvd = null;
  let noLaunch = false;
  let usbOnly = false;
  for (let i = 0; i < args.length; i++) {
    if (args[i] === '--avd' && args[i + 1]) {
      requestedAvd = args[++i];
    } else if (args[i] === '--no-launch') {
      noLaunch = true;
    } else if (args[i] === '--usb') {
      usbOnly = true;
    }
  }

  const sdkDir = resolveAndroidSdkDir();
  const { adb, serial } = await ensureDeviceOrStartEmulator(sdkDir, requestedAvd, usbOnly);

  runGradle([':app:installDebug'], serial);

  if (!noLaunch) {
    console.log(`[android] Launching ${MAIN_ACTIVITY} on ${serial}...`);
    runSyncOrExit(adb, ['-s', serial, 'shell', 'am', 'start', '-n', MAIN_ACTIVITY]);
  }
}

function runDevices() {
  const sdkDir = resolveAndroidSdkDir();
  const adb = resolveAdb(sdkDir);
  runSyncOrExit(adb, ['devices', '-l']);
}

async function runEmulator(args) {
  const requestedAvd = args[0] && !args[0].startsWith('-') ? args[0] : null;
  const sdkDir = resolveAndroidSdkDir();
  const { serial } = await ensureDeviceOrStartEmulator(sdkDir, requestedAvd);
  console.log(`[emulator] Ready: ${serial}`);
}

function runPc(args) {
  const pkgPath = path.join(PC_DIR, 'package.json');
  if (!fs.existsSync(pkgPath)) {
    console.log('[pc-app] No pc-app/package.json found yet (the Windows Electron connector has not been scaffolded yet).');
    console.log('[pc-app] To run the Android app, use: npm start  (or npm run android)');
    process.exit(0);
  }
  const pkg = JSON.parse(fs.readFileSync(pkgPath, 'utf8'));
  const script = pkg.scripts?.dev ? 'dev' : pkg.scripts?.start ? 'start' : null;
  if (!script) {
    throw new Error('pc-app/package.json does not define a "dev" or "start" script.');
  }
  runNpm(PC_DIR, ['run', script, ...args]);
}

function runTests() {
  console.log('=== Contracts tests ===');
  runNpm(CONTRACTS_DIR, ['test']);
  console.log('\n=== Android unit tests ===');
  runGradle([':app:testDebugUnitTest']);
}

function runChecks() {
  console.log('=== Contracts typecheck ===');
  runNpm(CONTRACTS_DIR, ['run', 'typecheck']);
  console.log('\n=== Contracts tests ===');
  runNpm(CONTRACTS_DIR, ['test']);
  console.log('\n=== Android unit tests ===');
  runGradle([':app:testDebugUnitTest']);
  console.log('\n=== Android debug build ===');
  runGradle([':app:assembleDebug']);
}

const [, , command, ...rest] = process.argv;

try {
  switch (command) {
    case 'android':
      await runAndroid(rest);
      break;
    case 'devices':
      runDevices();
      break;
    case 'emulator':
      await runEmulator(rest);
      break;
    case 'gradle':
      if (rest.length === 0) {
        throw new Error('Usage: npm run gradle -- <gradle-tasks...>');
      }
      runGradle(rest);
      break;
    case 'pc':
      runPc(rest);
      break;
    case 'test':
      runTests();
      break;
    case 'check':
      runChecks();
      break;
    default:
      console.log('Available commands:');
      console.log('  npm start               Build, install, and launch Android app (auto-starts emulator if needed)');
      console.log('  npm run android         Same as npm start');
      console.log('  npm run android:usb     Build, install, and launch on a USB-connected phone');
      console.log('  npm run android:devices List connected Android devices/emulators via ADB');
      console.log('  npm run android:build   Assemble Android debug APK');
      console.log('  npm run android:test    Run Android unit tests');
      console.log('  npm run android:lint    Run Android lint');
      console.log('  npm run android:emulator Start Android emulator');
      console.log('  npm run contracts:test  Run contracts Vitest suite');
      console.log('  npm run contracts:typecheck Typecheck contracts');
      console.log('  npm test                Run contracts + Android unit tests');
      console.log('  npm run check           Run typecheck, tests, and Android debug build');
      console.log('  npm run pc              Run pc-app (once scaffolded)');
      if (command) {
        process.exit(1);
      }
  }
} catch (err) {
  console.error(`[error] ${err instanceof Error ? err.message : String(err)}`);
  process.exit(1);
}
