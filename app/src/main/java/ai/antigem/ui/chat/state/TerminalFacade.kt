package ai.antigem.ui.chat.state

import ai.antigem.data.preferences.AuthPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Terminal, SSH and local-tools preferences: what the terminal drawer, the chat header's
 * terminal shortcut and Settings → Terminal read, and the setters they write through.
 */
class TerminalFacade(private val prefs: AuthPreferences, private val scope: CoroutineScope) {
    val terminalFontSize = prefs.terminalFontSize
    val terminalCursorStyle = prefs.terminalCursorStyle
    val terminalBufferSize = prefs.terminalBufferSize
    val terminalTheme = prefs.terminalTheme

    val useSshTerminal = prefs.useSshTerminal
    val termuxSshHost = prefs.termuxSshHost
    val termuxSshPort = prefs.termuxSshPort
    val termuxSshUser = prefs.termuxSshUser
    val termuxSshPass = prefs.termuxSshPass
    val isLocalToolsEnabled = prefs.isLocalToolsEnabled
    val isLocalToolsInstalled = prefs.isLocalToolsInstalled

    fun saveTerminalPreferences(fontSize: Int, cursorStyle: String, bufferSize: Int, theme: String) {
        scope.launch {
            prefs.saveTerminalPreferences(fontSize, cursorStyle, bufferSize, theme)
        }
    }

    fun setUseSshTerminal(enabled: Boolean) {
        scope.launch {
            prefs.setUseSshTerminal(enabled)
            if (enabled) {
                prefs.setTerminalToolEnabled(true)
            }
        }
    }

    fun saveSshSettings(host: String, port: Int, user: String, pass: String) {
        scope.launch {
            prefs.saveSshSettings(host, port, user, pass)
        }
    }

    fun setLocalToolsEnabled(enabled: Boolean) {
        scope.launch {
            prefs.setLocalToolsEnabled(enabled)
            if (enabled) {
                prefs.setTerminalToolEnabled(true)
            }
        }
    }
}
