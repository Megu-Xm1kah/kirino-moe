package ai.antigem.data.agent.agy

/** ACP has no Cascade hub endpoints. Keep legacy actions dormant until a transport supports them. */
internal object AgyHubFeatures {
    val available: Boolean get() = false
    fun reason(feature: String) = "$feature is unavailable through AGY ACP. It requires the Cascade hub."
}
