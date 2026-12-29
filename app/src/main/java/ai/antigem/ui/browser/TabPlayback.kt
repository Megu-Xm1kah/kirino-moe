package ai.antigem.ui.browser

/** Capture temporarily overrides an ordinary pause. A lifecycle stop always wins. */
internal class TabPlayback {
    var paused = false
    var stopped = false
    var capturing = false
    val shouldPause get() = stopped || (paused && !capturing)
}
