package ai.antigem.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class StudioSheetTest {
    @Test fun releaseSettlesAtNearestStop() {
        assertEquals(.10f, studioAnchor(.20f, 0f), .001f)
        assertEquals(.53f, studioAnchor(.47f, 0f), .001f)
        assertEquals(.79f, studioAnchor(.75f, 0f), .001f)
    }

    @Test fun fastVerticalReleasesRespectDirectionAndBounds() {
        assertEquals(.10f, studioAnchor(.53f, 2f), .001f)
        assertEquals(.79f, studioAnchor(.53f, -2f), .001f)
        assertEquals(.53f, studioAnchor(.10f, -30f), .001f)
    }
}
