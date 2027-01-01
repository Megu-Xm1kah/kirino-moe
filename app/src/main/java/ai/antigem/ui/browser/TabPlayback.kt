package ai.antigem.ui.browser

/** Only the bounded capture owns playback. Preserve stop and pause requests for release. */
internal class TabPlayback {
    var paused = false
    var stopped = false
    var capturing = false
    val shouldPause get() = (stopped || paused) && !capturing
}
