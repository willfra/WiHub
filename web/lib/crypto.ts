import crypto from "crypto";

export function sha256Hex(value: string): string {
  return crypto.createHash("sha256").update(value, "utf8").digest("hex");
}

export function randomTokenHex(bytes = 32): string {
  return crypto.randomBytes(bytes).toString("hex");
}

export function generateOtp6(): string {
  return String(crypto.randomInt(100000, 1000000));
}

/**
 * Generates a human-friendly TV pairing code like "WIH-4829" using unambiguous digits.
 */
export function generateUserPairingCode(): string {
  const num = crypto.randomInt(1000, 10000);
  return `WIH-${num}`;
}

export function normalizeUserCode(raw: string): string {
  const digits = raw.toUpperCase().replace(/[^A-Z0-9]/g, "");
  if (digits.startsWith("WIH") && digits.length === 7) {
    return `WIH-${digits.slice(3)}`;
  }
  if (/^\d{4}$/.test(digits)) {
    return `WIH-${digits}`;
  }
  return raw.trim().toUpperCase();
}

export function timingSafeEqualHex(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  return crypto.timingSafeEqual(Buffer.from(a, "utf8"), Buffer.from(b, "utf8"));
}

export function hashPassword(password: string): string {
  const salt = crypto.randomBytes(16).toString("hex");
  const derived = crypto.scryptSync(password, salt, 64).toString("hex");
  return `scrypt$${salt}$${derived}`;
}

export function verifyPassword(password: string, stored: string | null | undefined): boolean {
  if (!stored || !stored.startsWith("scrypt$")) return false;
  const parts = stored.split("$");
  if (parts.length !== 3) return false;
  const [, salt, expectedHex] = parts;
  if (!salt || !expectedHex) return false;
  try {
    const derived = crypto.scryptSync(password, salt, 64).toString("hex");
    return timingSafeEqualHex(derived, expectedHex);
  } catch {
    return false;
  }
}

export function base64UrlEncode(buf: Buffer | string): string {
  const b = typeof buf === "string" ? Buffer.from(buf, "utf8") : buf;
  return b.toString("base64").replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export function base64UrlDecode(str: string): Buffer {
  const padded = str.replace(/-/g, "+").replace(/_/g, "/") + "=".repeat((4 - (str.length % 4)) % 4);
  return Buffer.from(padded, "base64");
}

function getPrivateKeyPem(): string {
  const raw = process.env.WIHUB_LICENSE_PRIVATE_KEY_PEM;
  if (!raw) {
    throw new Error("WIHUB_LICENSE_PRIVATE_KEY_PEM não configurada.");
  }
  return raw.replace(/\\n/g, "\n").trim();
}

/**
 * Signs an arbitrary JSON license payload with ECDSA P-256 (SHA256withECDSA DER format),
 * directly verifiable in Android API 26+ (`java.security.Signature.getInstance("SHA256withECDSA")`)
 * with zero third-party crypto dependencies in the APK.
 */
export function signLicensePayload(payload: object, privateKeyPemOverride?: string): string {
  const payloadB64 = base64UrlEncode(JSON.stringify(payload));
  const pem = privateKeyPemOverride ?? getPrivateKeyPem();
  const signer = crypto.createSign("SHA256");
  signer.update(payloadB64, "utf8");
  signer.end();
  const derSignature = signer.sign(pem);
  const sigB64 = base64UrlEncode(derSignature);
  return `${payloadB64}.${sigB64}`;
}

export function verifyLicenseSignature(token: string, publicKeyDerB64: string): Record<string, unknown> | null {
  const parts = token.split(".");
  if (parts.length !== 2) return null;
  const [payloadB64, sigB64] = parts;
  if (!payloadB64 || !sigB64) return null;
  try {
    const pubKey = crypto.createPublicKey({
      key: Buffer.from(publicKeyDerB64, "base64"),
      format: "der",
      type: "spki",
    });
    const verifier = crypto.createVerify("SHA256");
    verifier.update(payloadB64, "utf8");
    verifier.end();
    const ok = verifier.verify(pubKey, base64UrlDecode(sigB64));
    if (!ok) return null;
    return JSON.parse(base64UrlDecode(payloadB64).toString("utf8")) as Record<string, unknown>;
  } catch {
    return null;
  }
}
