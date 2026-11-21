package com.example.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import android.util.Base64
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.net.Socket
import java.security.MessageDigest

object SecurityGuard {

    private const val DEFAULT_SEED: Byte = 0x5A

    /**
     * In-memory XOR string de-obfuscation.
     * Prevents literal strings (endpoints, tokens, keys) from appearing in the DEX string pool.
     */
    fun decrypt(encoded: String, seed: Byte = DEFAULT_SEED): String {
        return try {
            val decodedBytes = Base64.decode(encoded, Base64.NO_WRAP)
            val result = ByteArray(decodedBytes.size)
            for (i in decodedBytes.indices) {
                result[i] = (decodedBytes[i].toInt() xor seed.toInt() xor ((i * 7) and 0xFF)).toByte()
            }
            String(result, Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    fun encrypt(plain: String, seed: Byte = DEFAULT_SEED): String {
        val inputBytes = plain.toByteArray(Charsets.UTF_8)
        val result = ByteArray(inputBytes.size)
        for (i in inputBytes.indices) {
            result[i] = (inputBytes[i].toInt() xor seed.toInt() xor ((i * 7) and 0xFF)).toByte()
        }
        return Base64.encodeToString(result, Base64.NO_WRAP)
    }

    /**
     * Anti-Frida & dynamic instrumentation detection.
     * Detects Frida default server port, named pipes, and suspicious loaded libraries.
     */
    fun isFridaOrHookDetected(): Boolean {
        // Check 1: Default Frida server port
        try {
            Socket("127.0.0.1", 27042).use {
                return true
            }
        } catch (_: Exception) {}

        // Check 2: Frida process status
        try {
            val statusFile = File("/proc/self/status")
            if (statusFile.exists()) {
                val content = statusFile.readText()
                if (content.contains("frida-server", ignoreCase = true) ||
                    content.contains("gum-js-loop", ignoreCase = true) ||
                    content.contains("gmain", ignoreCase = true)) {
                    return true
                }
            }
        } catch (_: Exception) {}

        // Check 3: Process memory maps for hooking frameworks (Frida, Xposed, Substrate)
        try {
            val mapsFile = File("/proc/self/maps")
            if (mapsFile.exists()) {
                BufferedReader(FileReader(mapsFile)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        val lower = line?.lowercase() ?: ""
                        if (lower.contains("frida") || lower.contains("xposed") || lower.contains("substrate") || lower.contains("gadget")) {
                            return true
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // Check 4: Xposed bridge class
        try {
            Class.forName("de.robv.android.xposed.XposedBridge")
            return true
        } catch (_: ClassNotFoundException) {}

        return false
    }

    /**
     * Anti-Debugger detection.
     */
    fun isDebuggerActive(): Boolean {
        return Debug.isDebuggerConnected() || Debug.waitingForDebugger()
    }

    /**
     * Signature hash calculation.
     */
    fun getAppSignatureHashes(context: Context): List<String> {
        val hashes = mutableListOf<String>()
        try {
            val packageManager = context.packageManager
            val packageName = context.packageName
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val packageInfo = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = packageInfo.signingInfo ?: return emptyList()
                val signatures = if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
                for (sig in signatures) {
                    hashes.add(sha256Hex(sig.toByteArray()))
                }
            } else {
                @Suppress("DEPRECATION")
                val packageInfo = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                val signatures = packageInfo.signatures ?: return emptyList()
                for (sig in signatures) {
                    hashes.add(sha256Hex(sig.toByteArray()))
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("SecurityGuard", "Signature fetch error: ${e.message}")
        }
        return hashes
    }

    private fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hash = digest.digest(data)
        return hash.joinToString("") { "%02x".format(it) }
    }
}
