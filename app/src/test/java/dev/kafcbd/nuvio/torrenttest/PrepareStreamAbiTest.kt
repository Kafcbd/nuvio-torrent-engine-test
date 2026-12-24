package dev.kafcbd.nuvio.torrenttest

import com.nuvio.engine.NuvioEngine
import java.lang.reflect.Modifier
import kotlin.coroutines.Continuation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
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
}
