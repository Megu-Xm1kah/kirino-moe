package ai.antigem.data.box

/**
 * One machine the app can talk to: an InstaBox sandbox and the dsh-bridge running on it.
 *
 * [id] is a stable slug ("kirino-lab") used to key stored settings and the encrypted key blob;
 * [name] is what the UI shows. [instaboxMachine] is the sandbox's InstaBox machine name,
 * [dshUrl]/[dshToken] are the remote dsh-bridge address and its bearer token (both blank = not set up).
 */
data class Box(
    val id: String,
    val name: String,
    val instaboxMachine: String,
    val dshUrl: String,
    val dshToken: String,
)
