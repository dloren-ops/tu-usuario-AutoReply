package com.autoreply.bot.license

/**
 * Clave PUBLICA (ECDSA P-256, punto sin comprimir 0x04||X||Y) usada para
 * VERIFICAR codigos de activacion. No es sensible: con esto no se pueden
 * firmar codigos nuevos, solo comprobar si uno ya firmado es valido. Por
 * eso puede vivir tranquila en `main` (se compila en ambas variantes,
 * "client" y "owner").
 *
 * Generada junto a su clave privada con `tools/generate_keypair.py`. Si
 * alguna vez rotas el par de claves, actualiza esto Y
 * `app/src/owner/.../license/LicensePrivateKey.kt` Y `tools/owner_private_key.pem`
 * a la vez, o los codigos viejos y nuevos dejaran de coincidir entre si.
 */
internal object LicensePublicKey {
    const val HEX = "04655c7b20bfcc6e80edecad373ac4fecf4581d7f202f013cc76ff6f404d152928b97b4e374f3d10064e0a6a1d5fda33e9bf10e0489e4b391a9feed5481301a2ed"

    val bytes: ByteArray by lazy {
        ByteArray(HEX.length / 2) { i -> HEX.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }
}
