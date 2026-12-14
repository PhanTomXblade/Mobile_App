import { execFileSync } from "node:child_process";
import { lstatSync, realpathSync, type BigIntStats } from "node:fs";
import path from "node:path";

export class StorageError extends Error {
  constructor(public readonly status: number, message: string) {
    super(message);
  }
}

export function identity(stat: BigIntStats) {
  return [stat.dev, stat.ino, stat.birthtimeNs].join(":");
}

export function version(stat: BigIntStats) {
  return [identity(stat), stat.size, stat.mtimeNs].join(":");
}

export function inspect(file: string) {
  return lstatSync(file, { bigint: true, throwIfNoEntry: false });
}

export function directoryId(directory: string) {
  const stat = inspect(directory);
  if (!stat?.isDirectory() || !stat.ino ||
      path.relative(directory, realpathSync.native(directory)) !== "") {
    throw new StorageError(503, "Backup folder is unavailable or redirected");
  }
  return identity(stat);
}

// DriveInfo distinguishes local NTFS volumes from mapped network drives.
// Create a new staging directory with its private ACL in one operation.
// All paths go through the environment, never through script interpolation.
const checkVolume = [
  "$ErrorActionPreference = 'Stop'",
  "$drive = [IO.DriveInfo]::new($env:BACKUP_DRIVE)",
  "if ($drive.DriveType -notin 'Fixed','Removable' -or $drive.DriveFormat -ne 'NTFS') { exit 2 }",
  "$owner = [Security.Principal.WindowsIdentity]::GetCurrent().User",
  "if ($env:BACKUP_CREATE -eq 'yes') {",
  "  $acl = [Security.AccessControl.DirectorySecurity]::new()",
  "  $acl.SetAccessRuleProtection($true, $false)",
  "  $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(",
  "    $owner,'FullControl','ContainerInherit,ObjectInherit','None','Allow'))",
  "  [void][IO.Directory]::CreateDirectory($env:BACKUP_STAGE, $acl)",
  "  [IO.File]::SetAttributes($env:BACKUP_STAGE, 'Hidden')",
  "}",
  "$actual = [IO.Directory]::GetAccessControl($env:BACKUP_STAGE)",
  "if (!$actual.AreAccessRulesProtected) { exit 3 }",
  "foreach ($rule in $actual.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier])) {",
  "  if ($rule.AccessControlType -eq 'Allow' -and $rule.IdentityReference -ne $owner) { exit 3 }",
  "}",
].join("\n");

export function validateVolume(stage: string, create: boolean) {
  const drive = path.parse(stage).root;
  if (process.platform !== "win32" || !/^[A-Za-z]:\\$/.test(drive)) {
    throw new StorageError(400, "Choose a local NTFS folder");
  }
  const shell = path.join(process.env.SystemRoot!, "System32/WindowsPowerShell/v1.0/powershell.exe");
  try {
    execFileSync(shell, ["-NoProfile", "-NonInteractive", "-Command", checkVolume], {
      windowsHide: true,
      timeout: 15_000,
      stdio: "ignore",
      env: {
        ...process.env,
        BACKUP_DRIVE: drive,
        BACKUP_STAGE: stage,
        BACKUP_CREATE: create ? "yes" : "no",
      },
    });
  } catch {
    throw new StorageError(503, "Choose a writable local NTFS folder with private staging");
  }
}
