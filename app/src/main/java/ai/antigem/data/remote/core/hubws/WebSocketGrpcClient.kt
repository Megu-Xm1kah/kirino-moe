package ai.antigem.data.remote.core.hubws

import com.squareup.wire.GrpcCall
import com.squareup.wire.GrpcClient
import com.squareup.wire.GrpcClientStreamingCall
import com.squareup.wire.GrpcException
import com.squareup.wire.GrpcMethod
import com.squareup.wire.GrpcServerStreamingCall
import com.squareup.wire.GrpcStatus
import com.squareup.wire.GrpcStreamingCall
import com.squareup.wire.MessageSink
import com.squareup.wire.MessageSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okio.Timeout
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A Wire [GrpcClient] over the hub's WebSocket ([HubWebSocket]): the generated LanguageServerService client works on
 * it unchanged, with the same GrpcException statuses as over gRPC (so executeSafely / asFlowSafely and AgyRpcError
 * behave the same).
 */
internal class WebSocketGrpcClient(val socket: HubWebSocket) : GrpcClient() {
    override fun <S : Any, R : Any> newCall(method: GrpcMethod<S, R>): GrpcCall<S, R> = WsUnaryCall(socket, method)
    override fun <S : Any, R : Any> newStreamingCall(method: GrpcMethod<S, R>): GrpcStreamingCall<S, R> = WsStreamingCall(socket, method)

    // the generated client (rpcCallStyle = suspending) only uses the two above
    override fun <S : Any, R : Any> newClientStreamingCall(method: GrpcMethod<S, R>): GrpcClientStreamingCall<S, R> =
        throw UnsupportedOperationException("client-streaming calls are not possible over the hub's WebSocket")
    override fun <S : Any, R : Any> newServerStreamingCall(method: GrpcMethod<S, R>): GrpcServerStreamingCall<S, R> =
        throw UnsupportedOperationException("use newStreamingCall")
}

/** The timeout of a call in ms, or null when none is set (the default). */
internal fun Timeout.millisOrNull(): Long? {
    val fromTimeout = timeoutNanos().takeIf { it > 0 }?.let { TimeUnit.NANOSECONDS.toMillis(it).coerceAtLeast(1) }
    val fromDeadline = if (hasDeadline()) TimeUnit.NANOSECONDS.toMillis(deadlineNanoTime() - System.nanoTime()).coerceAtLeast(1) else null
    return listOfNotNull(fromTimeout, fromDeadline).minOrNull()
}

internal fun Timeout.copyTo(other: Timeout) {
    other.timeout(timeoutNanos(), TimeUnit.NANOSECONDS)
    if (hasDeadline()) other.deadlineNanoTime(deadlineNanoTime()) else other.clearDeadline()
}

/** Replies that may queue for a slow stream reader before the call fails instead of growing memory without bound. */
private const val RESPONSE_BUFFER = 128

private fun error(socket: HubWebSocket, statusCode: Int, code: String?, message: String?): GrpcException =
    GrpcException(HubWebSocket.statusOf(statusCode, code), message ?: "HTTP $statusCode", null, socket.url)

/** A failed dial (UpgradeFailedException and other IOExceptions) as the GrpcException the callers expect. */
private fun asGrpc(socket: HubWebSocket, e: Throwable): IOException = when (e) {
    is GrpcException -> e
    is IOException -> GrpcException(GrpcStatus.UNAVAILABLE, e.message, null, socket.url)
    else -> GrpcException(GrpcStatus.UNKNOWN, e.message ?: e.javaClass.simpleName, null, socket.url)
}

private class WsUnaryCall<S : Any, R : Any>(
    private val socket: HubWebSocket,
    override val method: GrpcMethod<S, R>,
) : GrpcCall<S, R> {
    override val timeout: Timeout = Timeout()
    override var requestMetadata: Map<String, String> = mapOf()
    override var responseMetadata: Map<String, String>? = null
        private set

    private val executed = AtomicBoolean(false)
    @Volatile private var canceled = false
    @Volatile private var onCancel: (() -> Unit)? = null

    override fun cancel() {
        canceled = true
        onCancel?.invoke()
    }

    override fun isCanceled(): Boolean = canceled
    override fun isExecuted(): Boolean = executed.get()

    /** One reply frame (or the end of the call) waiting for its decode off the socket's reader thread. */
    private sealed interface Incoming {
        class Data(val text: String, val start: Int, val end: Int) : Incoming
        class End(val statusCode: Int, val errorCode: String?, val errorMessage: String?) : Incoming
        class Closed(val error: GrpcException) : Incoming
    }

    override suspend fun execute(request: S): R {
        check(executed.compareAndSet(false, true)) { "already executed" }
        if (canceled) throw IOException("Canceled")
        val timeoutMs = timeout.millisOrNull()
        return withContext(Dispatchers.IO) {
            val conn = try { socket.connection() } catch (e: Throwable) { if (e is kotlinx.coroutines.CancellationException) throw e; throw asGrpc(socket, e) }
            val id = socket.newStreamId()
            val startedAt = socket.inspectorStart(id, method.path, stream = false)
            // The reply waits here for its decode: the socket's reader thread only hands frames over (decoding a
            // 30 MB frame there blocked every other call multiplexed on the same socket).
            val incoming = Channel<Incoming>(2)
            // this call's own decode, in order, off the reader thread
            val decodeDispatcher = Dispatchers.Default.limitedParallelism(1)
            conn.calls[id] = object : HubWebSocket.CallSink {
                override fun onData(text: String, start: Int, end: Int) {
                    // never wait on the reader thread: an overflow fails the call loudly instead of dropping the reply
                    if (incoming.trySend(Incoming.Data(text, start, end)).isFailure) {
                        socket.inspectorEnd(id, startedAt, 0, GrpcStatus.RESOURCE_EXHAUSTED, "the reply is too big for its decode queue")
                        incoming.close(GrpcException(GrpcStatus.RESOURCE_EXHAUSTED, "the reply is too big for its decode queue", null, socket.url))
                    }
                }

                override fun onEnd(statusCode: Int, errorCode: String?, errorMessage: String?) {
                    runBlocking { runCatching { incoming.send(Incoming.End(statusCode, errorCode, errorMessage)) } }
                }

                override fun onSocketClosed(error: GrpcException) {
                    runBlocking { runCatching { incoming.send(Incoming.Closed(error)) } }
                }
            }
            onCancel = {
                if (conn.calls.remove(id) != null) conn.send(socket.cancelFrame(id))
                // unblocks the wait: the call is over
                incoming.close()
            }
            val frame = socket.startFrame(id, method.path, false, HubProtoJson.encode(method.requestAdapter, request), requestMetadata, timeoutMs)
            socket.sendStart(conn, frame)?.let {
                conn.calls.remove(id)
                incoming.close()
                socket.inspectorEnd(id, startedAt, 0, it.grpcStatus, it.grpcMessage)
                throw it
            }
            if (canceled) onCancel?.invoke()
            var decoded: R? = null
            var decodeError: Throwable? = null
            suspend fun awaitReply(): R {
                while (true) {
                    when (val item = incoming.receive()) {
                        is Incoming.Data -> withContext(decodeDispatcher) {
                            try {
                                decoded = HubProtoJson.decode(method.responseAdapter, item.text, item.start, item.end)
                            } catch (e: Throwable) {
                                decodeError = e
                            }
                        }

                        is Incoming.End -> {
                            val status = HubWebSocket.statusOf(item.statusCode, item.errorCode)
                            when {
                                status != GrpcStatus.OK -> {
                                    socket.inspectorEnd(id, startedAt, item.statusCode, status, item.errorMessage ?: "HTTP ${item.statusCode}")
                                    throw error(socket, item.statusCode, item.errorCode, item.errorMessage)
                                }
                                decodeError != null -> {
                                    socket.inspectorEnd(id, startedAt, item.statusCode, GrpcStatus.INTERNAL, decodeError?.message)
                                    throw GrpcException(GrpcStatus.INTERNAL, "unreadable reply from the hub: ${decodeError?.message}", null, socket.url)
                                }
                                else -> {
                                    socket.inspectorEnd(id, startedAt, item.statusCode, GrpcStatus.OK, null)
                                    responseMetadata = emptyMap()
                                    // no data frame = the default message (the hub sends {} for an empty reply)
                                    return decoded ?: method.responseAdapter.decode(okio.ByteString.EMPTY)
                                }
                            }
                        }

                        is Incoming.Closed -> {
                            socket.inspectorEnd(id, startedAt, 0, item.error.grpcStatus, item.error.grpcMessage)
                            throw item.error
                        }
                    }
                }
            }
            try {
                if (timeoutMs != null) withTimeout(timeoutMs) { awaitReply() } else awaitReply()
            } catch (e: TimeoutCancellationException) {
                // like the web UI: the hub is told to stop the call
                if (conn.calls.remove(id) != null) conn.send(socket.cancelFrame(id))
                throw GrpcException(GrpcStatus.DEADLINE_EXCEEDED, "the call took longer than ${timeoutMs}ms", null, socket.url)
            } catch (e: kotlinx.coroutines.CancellationException) {
                if (conn.calls.remove(id) != null) conn.send(socket.cancelFrame(id))
                throw e
            } catch (e: ClosedReceiveChannelException) {
                // the queue was closed under the wait: the call was cancelled
                throw IOException("Canceled")
            } finally {
                conn.calls.remove(id)
                incoming.close()
            }
        }
    }

    override fun executeBlocking(request: S): R = runBlocking { execute(request) }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    override fun enqueue(request: S, callback: GrpcCall.Callback<S, R>) {
        GlobalScope.launch(Dispatchers.IO) {
            try {
                callback.onSuccess(this@WsUnaryCall, execute(request))
            } catch (e: IOException) {
                callback.onFailure(this@WsUnaryCall, e)
            } catch (e: kotlinx.coroutines.CancellationException) {
                callback.onFailure(this@WsUnaryCall, IOException("Canceled", e))
            }
        }
    }

    override fun clone(): GrpcCall<S, R> = WsUnaryCall(socket, method).also {
        timeout.copyTo(it.timeout)
        it.requestMetadata += requestMetadata
    }
}

private class WsStreamingCall<S : Any, R : Any>(
    private val socket: HubWebSocket,
    override val method: GrpcMethod<S, R>,
) : GrpcStreamingCall<S, R> {
    override val timeout: Timeout = Timeout().apply { clearTimeout(); clearDeadline() }
    override var requestMetadata: Map<String, String> = mapOf()
    override var responseMetadata: Map<String, String>? = null
        private set

    private val executed = AtomicBoolean(false)
    @Volatile private var canceled = false
    @Volatile private var job: Job? = null
    @Volatile private var stop: (() -> Unit)? = null

    override fun cancel() {
        canceled = true
        stop?.invoke()
        job?.cancel()
    }

    override fun isCanceled(): Boolean = canceled
    override fun isExecuted(): Boolean = executed.get()

    @Deprecated("Provide a scope, preferably not GlobalScope", replaceWith = ReplaceWith("executeIn(GlobalScope)", "kotlinx.coroutines.GlobalScope"))
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    override fun execute(): Pair<SendChannel<S>, ReceiveChannel<R>> = executeIn(GlobalScope)

    /** One reply waiting for its decode off the socket's reader thread, or the end of the stream. */
    private sealed interface Incoming {
        class Data(val text: String, val start: Int, val end: Int) : Incoming
        class End(val statusCode: Int, val errorCode: String?, val errorMessage: String?) : Incoming
        class Closed(val error: GrpcException) : Incoming
    }

    override fun executeIn(scope: CoroutineScope): Pair<SendChannel<S>, ReceiveChannel<R>> {
        check(executed.compareAndSet(false, true)) { "already executed" }
        val requests = Channel<S>(1)
        // the socket's reader thread must never wait on a slow reader: the replies queue here, up to RESPONSE_BUFFER
        val responses = Channel<R>(RESPONSE_BUFFER)
        // frames wait here for their decode: the reader thread only hands them over (decoding a 30 MB frame
        // there blocked every other call multiplexed on the same socket)
        val incoming = Channel<Incoming>(2)
        val decodeDispatcher = Dispatchers.Default.limitedParallelism(1)
        val timeoutMs = timeout.millisOrNull()
        var decodeJob: Job? = null

        job = scope.launch(Dispatchers.IO) {
            // the one request message the WebSocket carries per call (asFlowSafely sends one and closes)
            val first = requests.receiveCatching().getOrNull()
            if (canceled) { responses.close(IOException("Canceled")); return@launch }
            val conn = try { socket.connection() } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                responses.close(asGrpc(socket, e)); return@launch
            }
            val id = socket.newStreamId()
            val ended = AtomicBoolean(false)
            val startedAt = socket.inspectorStart(id, method.path, stream = true)
            var timer: Job? = null
            fun finish(error: Throwable?, statusCode: Int = 200, status: GrpcStatus = GrpcStatus.OK) {
                if (!ended.compareAndSet(false, true)) return
                timer?.cancel()
                decodeJob?.cancel()
                incoming.close()
                socket.inspectorEnd(id, startedAt, statusCode, status, error?.message)
                responses.close(error)
            }
            fun failTooSlow() {
                if (conn.calls.remove(id) != null) conn.send(socket.cancelFrame(id))
                finish(GrpcException(GrpcStatus.RESOURCE_EXHAUSTED,
                    "the stream's reader is too slow ($RESPONSE_BUFFER replies waiting)", null, socket.url), 0, GrpcStatus.RESOURCE_EXHAUSTED)
            }
            conn.calls[id] = object : HubWebSocket.CallSink {
                override fun onData(text: String, start: Int, end: Int) {
                    if (ended.get()) return
                    // never wait on the reader thread: a full decode queue fails the call, like a full response buffer
                    if (incoming.trySend(Incoming.Data(text, start, end)).isFailure) failTooSlow()
                }

                override fun onEnd(statusCode: Int, errorCode: String?, errorMessage: String?) {
                    if (ended.get()) return
                    // never dropped: the stream is ending, so waiting for the decoder to drain is fine
                    runBlocking { runCatching { incoming.send(Incoming.End(statusCode, errorCode, errorMessage)) } }
                }

                override fun onSocketClosed(error: GrpcException) {
                    if (ended.get()) return
                    runBlocking { runCatching { incoming.send(Incoming.Closed(error)) } }
                }
            }
            // decodes the frames in order, off the reader thread, one call at a time
            val decoder = scope.launch(decodeDispatcher) {
                for (item in incoming) {
                    if (ended.get()) return@launch
                    when (item) {
                        is Incoming.Data -> try {
                            val message = HubProtoJson.decode(method.responseAdapter, item.text, item.start, item.end)
                            // a reader that stopped reading fails the call instead of buffering the whole stream in memory
                            if (responses.trySend(message).isFailure) { failTooSlow(); return@launch }
                        } catch (e: Throwable) {
                            if (conn.calls.remove(id) != null) conn.send(socket.cancelFrame(id))
                            finish(GrpcException(GrpcStatus.INTERNAL, "unreadable reply from the hub: ${e.message}", null, socket.url), 200, GrpcStatus.INTERNAL)
                            return@launch
                        }

                        is Incoming.End -> {
                            val status = HubWebSocket.statusOf(item.statusCode, item.errorCode)
                            responseMetadata = emptyMap()
                            finish(if (status == GrpcStatus.OK) null else error(socket, item.statusCode, item.errorCode, item.errorMessage), item.statusCode, status)
                            return@launch
                        }

                        is Incoming.Closed -> { finish(item.error, 0, item.error.grpcStatus); return@launch }
                    }
                }
            }
            decodeJob = decoder
            // whatever ends the decoder (finish, or the caller's cancelled scope) also closes the queue: that is
            // what unblocks a reader thread waiting in onEnd/onSocketClosed after the outer job completed
            decoder.invokeOnCompletion { incoming.close() }
            stop = {
                // the reader stopped listening (or the call was cancelled): the hub is told to stop sending
                if (conn.calls.remove(id) != null) conn.send(socket.cancelFrame(id))
                finish(IOException("Canceled"), 499, GrpcStatus.CANCELLED)
            }
            val payload = if (first != null) HubProtoJson.encode(method.requestAdapter, first) else "{}"
            val frame = socket.startFrame(id, method.path, true, payload, requestMetadata, timeoutMs)
            socket.sendStart(conn, frame)?.let { conn.calls.remove(id); finish(it, 0, it.grpcStatus); return@launch }
            // cancelled, or the reader stopped listening, while the call was being set up
            if (canceled || responses.isClosedForSend) { stop?.invoke(); return@launch }
            if (timeoutMs != null) {
                timer = launch {
                    delay(timeoutMs)
                    if (conn.calls.remove(id) != null) conn.send(socket.cancelFrame(id))
                    finish(GrpcException(GrpcStatus.DEADLINE_EXCEEDED, "the stream took longer than ${timeoutMs}ms", null, socket.url), 0, GrpcStatus.DEADLINE_EXCEEDED)
                }
            }
            // a second request message can't be carried: the call fails rather than silently dropping it
            val extra = requests.receiveCatching().getOrNull()
            if (extra != null) {
                if (conn.calls.remove(id) != null) conn.send(socket.cancelFrame(id))
                finish(GrpcException(GrpcStatus.UNIMPLEMENTED, "the hub's WebSocket carries one request message per call", null, socket.url), 0, GrpcStatus.UNIMPLEMENTED)
            }
        }
        // cancelled (before or after the call was set up): the hub is told to stop, the reader is not left waiting
        job?.invokeOnCompletion { cause ->
            if (cause != null) {
                stop?.invoke()
                responses.close(IOException("stream stopped: ${cause.message}", cause))
            }
        }
        responses.invokeOnClose {
            // closed by the reader (asFlowSafely cancels it when done): stop the call on the hub
            stop?.invoke()
            job?.let { j -> if (!j.isCompleted) GlobalScopeHolder.launchCleanup { j.cancel() } }
        }
        return requests to responses
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    override fun executeBlocking(): Pair<MessageSink<S>, MessageSource<R>> {
        val (send, receive) = executeIn(GlobalScope)
        val sink = object : MessageSink<S> {
            override fun write(message: S) { runBlocking { send.send(message) } }
            override fun cancel() { this@WsStreamingCall.cancel() }
            override fun close() { send.close() }
        }
        val source = object : MessageSource<R> {
            override fun read(): R? = runBlocking {
                val r = receive.receiveCatching()
                r.exceptionOrNull()?.let { throw if (it is IOException) it else IOException(it) }
                r.getOrNull()
            }
            override fun close() { receive.cancel() }
        }
        return sink to source
    }

    override fun clone(): GrpcStreamingCall<S, R> = WsStreamingCall(socket, method).also {
        timeout.copyTo(it.timeout)
        it.requestMetadata += requestMetadata
    }
}

/** Cancels off the closing thread (invokeOnClose may run while the channel's lock is held). */
private object GlobalScopeHolder {
    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    fun launchCleanup(block: () -> Unit) {
        GlobalScope.launch(Dispatchers.IO + NonCancellable) { block() }
    }
}
