package ai.antigem.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class StudioSheetTest {
    @Test fun releaseSettlesAtNearestStop() {
        assertEquals(.08f, studioAnchor(.15f, 0f), .001f)
        assertEquals(.36f, studioAnchor(.34f, 0f), .001f)
        assertEquals(.68f, studioAnchor(.60f, 0f), .001f)
    }

    @Test fun fastVerticalReleasesRespectDirectionAndBounds() {
        assertEquals(.08f, studioAnchor(.36f, 2f), .001f)
        assertEquals(.68f, studioAnchor(.36f, -2f), .001f)
        assertEquals(.36f, studioAnchor(.08f, -30f), .001f)
    }
}
