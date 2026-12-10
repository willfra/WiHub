package com.wihub.tv.billing

/**
 * Central configuration for the WiHub Account & Support Portal API and ECDSA P-256 license verification.
 *
 * Only the SPKI DER public key lives in the APK — never private keys or payment tokens.
 * To point a local debug/test TV build at a LAN Next.js instance without rebuilding, place the base URL
 * (e.g. `http://192.168.100.10:3000`) inside `<filesDir>/wihub_api_url.txt`.
 */
object BillingConfig {
    /**
     * Production base URL of the WiHub web portal (`web/` deployed on Vercel or custom domain).
     * Update this constant when deploying the portal to its final public domain.
     */
    const val DEFAULT_API_BASE_URL = "https://wihub.vercel.app"

    /**
     * ECDSA P-256 (SPKI X.509 DER, Base64) public key paired with `WIHUB_LICENSE_PRIVATE_KEY_PEM`
     * on the server. Used for offline-safe cryptographic verification of signed licenses (`ES256`).
     */
    const val LICENSE_PUBLIC_KEY_DER_B64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEzoW4Y6Cp+2dHrTf5nksf2YjpSLYUB8TDwizYee6rpnzBC6ZyS0zMf12Xn7v7EIRJhKx633MhwjdS8F9WqmByCg=="
}
