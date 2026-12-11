package ai.antigem.ui.chat

import android.app.Application
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

object ChatViewModelHolder : ViewModelStoreOwner {
    private val globalStore = ViewModelStore()
    override val viewModelStore: ViewModelStore get() = globalStore

    @Volatile
    private var instance: ChatViewModel? = null

    fun get(application: Application): ChatViewModel {
        return instance ?: synchronized(this) {
            instance ?: ViewModelProvider(
                this,
                ViewModelProvider.AndroidViewModelFactory.getInstance(application)
            )[ChatViewModel::class.java].also { instance = it }
        }
    }

    /** The chat view model if the app already made it in this process (null: the app's screen has not run yet). */
    fun peek(): ChatViewModel? = instance

    // ---- the floating chat window: its own store, so its backends, chat, drafts and input are separate

    private val floatingStore = ViewModelStore()
    private val floatingOwner = object : ViewModelStoreOwner {
        override val viewModelStore: ViewModelStore get() = floatingStore
    }

    @Volatile
    private var floating: ChatViewModel? = null

    /** The floating window's view model, made on first use. It is not the main window's. */
    fun getFloating(application: Application): ChatViewModel {
        return floating ?: synchronized(this) {
            floating ?: ViewModelProvider(
                floatingOwner,
                ViewModelProvider.AndroidViewModelFactory.getInstance(application)
            )[ChatViewModel::class.java].also { floating = it }
        }
    }

    fun peekFloating(): ChatViewModel? = floating
}
