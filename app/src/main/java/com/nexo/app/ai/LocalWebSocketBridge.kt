package com.nexo.app.ai

import android.util.Log
import io.netty.bootstrap.ServerBootstrap
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.SocketChannel
import io.netty.channel.socket.nio.NioServerSocketChannel
import io.netty.handler.codec.http.HttpObjectAggregator
import io.netty.handler.codec.http.HttpServerCodec
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler
import io.netty.handler.logging.LoggingHandler
import io.netty.handler.logging.LogLevel
import io.netty.util.concurrent.DefaultThreadFactory
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pure-Netty WebSocket bridge on `127.0.0.1:[port]` (default 8765).
 *
 * Uses only the existing `io.netty.handler.codec.http.websocketx` stack — no new
 * dependencies. External AI agents connect to `ws://127.0.0.1:[port]/ws` to:
 *   * receive JSON bot events (state/chat/decision) pushed via [broadcast]
 *   * send JSON action commands (say/walk_to/follow/look_at/jump/attack/interact/idle)
 *     which are delivered through [onAction]
 *
 * All Netty I/O runs off the Android main thread; start/stop are suspending.
 */
class LocalWebSocketBridge private constructor(
    private val port: Int,
    private val onAction: (String) -> Unit, // JSON action command received from a client
) {

    private val TAG = "Nexo.WsBridge"

    private var group: NioEventLoopGroup? = null
    private var workerGroup: NioEventLoopGroup? = null
    private var channel: io.netty.channel.Channel? = null

    /** Connected client handler contexts (broadcast targets). */
    private val sessions = CopyOnWriteArrayList<ChannelHandlerContext>()

    /** Start the WebSocket server. Suspending; binds on Dispatchers.IO. */
    suspend fun start() = withContext(Dispatchers.IO) {
        stop() // ensure no leftover
        group = NioEventLoopGroup(1, DefaultThreadFactory("nexo-ws-boss", true))
        val localWorkerGroup = NioEventLoopGroup(0, DefaultThreadFactory("nexo-ws-worker", true))
        workerGroup = localWorkerGroup
        try {
            val bootstrap = ServerBootstrap()
                .group(group, localWorkerGroup)
                .channel(NioServerSocketChannel::class.java)
                .childHandler(object : ChannelInitializer<SocketChannel>() {
                    override fun initChannel(ch: SocketChannel) {
                        val p = ch.pipeline()
                        p.addLast(LoggingHandler(LogLevel.INFO))
                        p.addLast(HttpServerCodec())
                        p.addLast(HttpObjectAggregator(65536))
                        p.addLast(WebSocketServerProtocolHandler("/ws", null, true, 65536))
                        p.addLast(WebSocketFrameHandler())
                    }
                })
            channel = bootstrap.bind(InetSocketAddress("127.0.0.1", port)).sync().channel()
            Log.i(TAG, "Local WebSocket bridge listening on ws://127.0.0.1:$port/ws")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start WebSocket bridge on port $port", e)
            try { localWorkerGroup.shutdownGracefully() } catch (_: Exception) {}
            group = null
            workerGroup = null
            throw e
        }
    }

    /** Stop the WebSocket server and close all client sessions. */
    suspend fun stop() = withContext(Dispatchers.IO) {
        sessions.forEach { ctx ->
            try { ctx.close() } catch (_: Exception) {}
        }
        sessions.clear()
        channel?.close()?.syncUninterruptibly()
        channel = null
        group?.shutdownGracefully()
        group = null
        workerGroup?.shutdownGracefully()
        workerGroup = null
        Log.i(TAG, "Local WebSocket bridge stopped")
    }

    /** Push a JSON event string to all connected WebSocket clients. Thread-safe. */
    fun broadcast(event: String) {
        val frame = TextWebSocketFrame(event)
        sessions.forEach { ctx ->
            if (ctx.channel().isOpen) {
                ctx.writeAndFlush(frame.retain())
            }
        }
        frame.release()
    }

    /** True if at least one client is connected. */
    fun hasClients(): Boolean = sessions.isNotEmpty()

    private inner class WebSocketFrameHandler :
        io.netty.channel.SimpleChannelInboundHandler<TextWebSocketFrame>() {

        override fun channelActive(ctx: ChannelHandlerContext) {
            sessions.add(ctx)
            Log.d(TAG, "WebSocket client connected: ${ctx.channel().remoteAddress()}")
        }

        override fun channelInactive(ctx: ChannelHandlerContext) {
            sessions.remove(ctx)
            Log.d(TAG, "WebSocket client disconnected: ${ctx.channel().remoteAddress()}")
        }

        override fun channelRead0(ctx: ChannelHandlerContext, msg: TextWebSocketFrame) {
            val text = msg.text()
            if (text.isNotBlank()) {
                Log.d(TAG, "WebSocket command: $text")
                onAction(text)
            }
        }

        override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
            Log.w(TAG, "WebSocket handler error", cause)
            ctx.close()
        }
    }

    companion object {
        /** Create a bridge on [port] (default 8765) that routes commands to [onAction]. */
        fun create(port: Int = 8765, onAction: (String) -> Unit): LocalWebSocketBridge =
            LocalWebSocketBridge(port, onAction)
    }
}
