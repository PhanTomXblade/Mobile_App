import { X509Certificate } from "node:crypto";
import { readFileSync, writeFileSync, existsSync } from "node:fs";
import { generate } from "selfsigned";

type KeyStore = {
  encryptString: (data: string) => Buffer;
  decryptString: (data: Buffer) => string;
};

// Windows protects the long-lived private key with the current user's DPAPI key.
export async function identity(file: string, vault: KeyStore) {
  let material: { cert: string; key: string };
  if (existsSync(file)) {
    material = JSON.parse(vault.decryptString(readFileSync(file)));
  } else {
    const notBeforeDate = new Date(Date.now() - 86_400_000);
    const expiry = new Date();
    expiry.setUTCFullYear(expiry.getUTCFullYear() + 10);
    const pem = await generate([{ name: "commonName", value: "Mobile Backup" }], {
      notBeforeDate,
      notAfterDate: expiry,
      extensions: [
        { name: "basicConstraints", cA: false },
        { name: "keyUsage", digitalSignature: true, keyEncipherment: true },
        { name: "extKeyUsage", serverAuth: true },
        { name: "subjectAltName", altNames: [{ type: 2, value: "mobile-backup.local" }, { type: 7, ip: "127.0.0.1" }] }
      ]
    });
    material = { cert: pem.cert, key: pem.private };
    writeFileSync(file, vault.encryptString(JSON.stringify(material)), { flag: "wx" });
  }
  const fingerprint = new X509Certificate(material.cert).fingerprint256.replaceAll(":", "").toLowerCase();
  return { tls: material, fingerprint };
}
