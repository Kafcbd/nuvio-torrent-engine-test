package dev.kafcbd.nuvio.torrenttest

import com.nuvio.engine.NuvioEngine
import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioStream
import java.io.File
import java.nio.file.Files
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PrepareStreamAbiTest {
    @Test
    fun prepareStreamDefaultBridgeMatchesSupportedHostAbi() {
        val bridges = NuvioEngine::class.java.declaredMethods.filter { method ->
            method.name == "prepareStream\$default" && Modifier.isStatic(method.modifiers)
        }

        assertEquals("Expected one prepareStream default bridge", 1, bridges.size)
        val parameters = bridges.single().parameterTypes
        assertTrue("Only Nuvio engine 0.1.6/0.1.7 and 0.1.9 bridge layouts are supported", parameters.size == 8 || parameters.size == 9)
        assertEquals(NuvioEngine::class.java, parameters[0])
        assertEquals(String::class.java, parameters[1])
        assertEquals(Integer::class.java, parameters[2])
        assertEquals(String::class.java, parameters[3])
        assertEquals(Long::class.javaPrimitiveType, parameters[4])
        if (parameters.size == 8) {
            assertEquals(Continuation::class.java, parameters[5])
            assertEquals(Int::class.javaPrimitiveType, parameters[6])
            assertEquals(Any::class.java, parameters[7])
        } else {
            assertEquals("com.nuvio.engine.NuvioStreamMode", parameters[5].name)
            assertEquals(Continuation::class.java, parameters[6])
            assertEquals(Int::class.javaPrimitiveType, parameters[7])
            assertEquals(Any::class.java, parameters[8])
        }

        System.getenv("EXPECTED_PREPARE_STREAM_BRIDGE_ARITY")?.toIntOrNull()?.let { expected ->
            assertEquals("Unexpected host engine ABI", expected, parameters.size)
        }
    }

    @Test
    fun prepareStreamDefaultBridgeInvocationUsesCompatibleArgumentLayout() {
        val bridge = NuvioEngine::class.java.declaredMethods.single {
            it.name == "prepareStream\$default" && Modifier.isStatic(it.modifiers)
        }
        val continuation = object : Continuation<NuvioStream> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<NuvioStream>) = Unit
        }
        val arguments: Array<Any?> = if (bridge.parameterCount == 8) {
            arrayOf(null, "abi-probe", 0, "probe.mkv", 0L, continuation, 1 shl 3, null)
        } else {
            arrayOf(null, "abi-probe", 0, "probe.mkv", 0L, null, continuation, (1 shl 3) or (1 shl 4), null)
        }

        try {
            bridge.invoke(null, *arguments)
            fail("A null engine receiver must fail before native work begins")
        } catch (error: InvocationTargetException) {
            assertTrue(
                "Expected receiver failure, got ${error.targetException}",
                error.targetException is NullPointerException
            )
        }
    }

    @Test
    fun engineConfigFactoryMatchesSupportedHostAbi() {
        val temp = Files.createTempDirectory("nuvio-engine-config-test").toFile()
        val dataDir = File(temp, "data").apply { mkdirs() }
        val cacheDir = File(temp, "cache").apply { mkdirs() }
        try {
            val owner = Class.forName("dev.kafcbd.nuvio.torrenttest.EngineConfigCompatKt")
            val factory = owner.getDeclaredMethod(
                "createEngineConfigCompat",
                File::class.java,
                File::class.java
            ).apply { isAccessible = true }
            val config = factory.invoke(null, dataDir, cacheDir)
            assertEquals(NuvioEngineConfig::class.java, config.javaClass)
            assertEquals(dataDir, config.javaClass.getMethod("getDataDirectory").invoke(config))
            assertEquals(cacheDir, config.javaClass.getMethod("getCacheDirectory").invoke(config))
            assertEquals(16L * 1024L * 1024L, config.javaClass.getMethod("getMemoryCacheCapacityBytes").invoke(config))
            assertEquals(512L * 1024L * 1024L, config.javaClass.getMethod("getDiskCacheCapacityBytes").invoke(config))
            assertEquals(600_000, config.javaClass.getMethod("getStreamInactivityTimeoutMilliseconds").invoke(config))

            val hasStorageMode = config.javaClass.methods.any { it.name == "getStorageMode" }
            val bridgeArity = NuvioEngine::class.java.declaredMethods.single {
                it.name == "prepareStream\$default" && Modifier.isStatic(it.modifiers)
            }.parameterCount
            assertEquals(bridgeArity == 9, hasStorageMode)
        } finally {
            temp.deleteRecursively()
        }
    }

}
