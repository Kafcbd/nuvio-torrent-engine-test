package dev.kafcbd.nuvio.torrenttest

import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File

/**
 * Build NuvioEngineConfig against both supported host ABIs.
 * Engine 0.1.6 predates storageMode/memoryStorageCapacityBytes; 0.1.9
 * adds those fields. Invoke the Kotlin synthetic default constructor so
 * omitted settings retain each host version's own defaults.
 */
private fun createEngineConfigCompat(dataDir: File, cacheDir: File): NuvioEngineConfig {
    val configClass = NuvioEngineConfig::class.java
    val constructor = configClass.declaredConstructors.singleOrNull { candidate ->
        val types = candidate.parameterTypes
        types.size in 13..15 &&
            types.lastOrNull()?.name == "kotlin.jvm.internal.DefaultConstructorMarker" &&
            types.getOrNull(types.size - 2) == Int::class.javaPrimitiveType
    } ?: throw NoSuchMethodException("Unsupported NuvioEngineConfig constructor ABI")

    constructor.isAccessible = true
    val types = constructor.parameterTypes
    val hasStorageMode = types[5].name == "com.nuvio.engine.NuvioStorageMode"

    val arguments: Array<Any?> = if (hasStorageMode) {
        require(types.size == 15) { "Unexpected NuvioEngineConfig storage-mode constructor" }
        val storageModeClass = Class.forName("com.nuvio.engine.NuvioStorageMode")
        val diskMode = storageModeClass.getField("Disk").get(null)
        arrayOf(
            dataDir,
            cacheDir,
            16L * 1024L * 1024L,
            512L * 1024L * 1024L,
            NuvioTorrentProfile.Fast,
            diskMode,
            256L * 1024L * 1024L,
            0,
            NuvioUploadMode.Disabled,
            0L,
            600_000,
            0,
            null,
            (1 shl 9) or (1 shl 11) or (1 shl 12),
            null
        )
    } else {
        require(types.size == 13 && types[5] == Int::class.javaPrimitiveType) {
            "Unexpected legacy NuvioEngineConfig constructor"
        }
        arrayOf(
            dataDir,
            cacheDir,
            16L * 1024L * 1024L,
            512L * 1024L * 1024L,
            NuvioTorrentProfile.Fast,
            0,
            NuvioUploadMode.Disabled,
            0L,
            600_000,
            0,
            null,
            (1 shl 7) or (1 shl 9) or (1 shl 10),
            null
        )
    }

    return constructor.newInstance(*arguments) as NuvioEngineConfig
}
