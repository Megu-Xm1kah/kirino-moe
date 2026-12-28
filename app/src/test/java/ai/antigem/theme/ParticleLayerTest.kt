package ai.antigem.theme

import org.junit.Assert.*
import org.junit.Test

class ParticleLayerTest {
    @Test fun oldStylesRemainEmpty() {
        assertTrue(SurfaceStyle().bounded().isEmpty())
        assertNull(SurfaceStyle(ambient = "rain").bounded().layers)
        assertEquals("rain", SurfaceStyle(ambient = "rain").bounded().ambient)
    }

    @Test fun inheritedRecipeCanBeReplacedOrTurnedOff() {
        val global = SurfaceStyle(ambient = "procedural", layers = ParticleLayer.defaults)
        val local = listOf(ParticleLayer(shape = "ring"))
        assertEquals(global.layers, global.mergeWith(SurfaceStyle(ambientSpeed = .5f)).layers)
        assertEquals(local, global.mergeWith(SurfaceStyle(layers = local)).layers)
        assertEquals("none", global.mergeWith(SurfaceStyle(ambient = "none")).ambient)
        assertFalse(SurfaceStyle(layers = local).isEmpty())
    }

    @Test fun particlesStayWithinFrameBudget() {
        val layer = ParticleLayer(count = 40, tint = "#123456", angle = 90f)
        assertEquals(40, layer.particles(2.5f))
        assertEquals(12, layer.particles(.3f))
        assertEquals(0xff123456.toInt(), layer.argb)
        assertEquals(0f, layer.dx, .00001f)
        assertEquals(1f, layer.dy, .00001f)
    }
}
