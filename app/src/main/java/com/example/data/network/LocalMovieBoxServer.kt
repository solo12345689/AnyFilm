package com.example.data.network

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Lightweight local HTTP server dedicated to Google Cast / DLNA stream proxying (`/cast-proxy`).
 * Started on demand when casting to TV and stopped when casting ends.
 */
class LocalMovieBoxServer(private val context: Context, private val port: Int = 3000) {
    companion object {
        @Volatile
        private var instance: LocalMovieBoxServer? = null

        fun getInstance(context: Context, port: Int = 3000): LocalMovieBoxServer {
            return instance ?: synchronized(this) {
                instance ?: LocalMovieBoxServer(context.applicationContext, port).also { instance = it }
            }
        }
    }

    private var serverSocket: ServerSocket? = null
    private var scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile
    private var isRunning = false

    // Dedicated high-throughput OkHttpClient for video casting proxy with NO read/write timeout (continuous playback)
    private val castOkHttpClient = OkHttpClient.Builder()
        .dns(AppDohDns)
        .connectionPool(AppDohDns.registerConnectionPool(okhttp3.ConnectionPool(32, 5, TimeUnit.MINUTES)))
        .dispatcher(okhttp3.Dispatcher().apply {
            maxRequests = 128
            maxRequestsPerHost = 32
        })
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(0, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val castProxy = LocalCastProxy(castOkHttpClient)

    fun start() {
        if (isRunning) return
        isRunning = true
        if (!scope.isActive) {
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        }

        scope.launch {
            try {
                serverSocket = ServerSocket().apply {
                    reuseAddress = true
                    bind(java.net.InetSocketAddress(port))
                }
                Log.i("LocalMovieBoxServer", "Cast proxy server started on port $port")

                while (isActive && isRunning) {
                    val socket = serverSocket?.accept() ?: break
                    socket.tcpNoDelay = true
                    socket.sendBufferSize = 64 * 1024
                    socket.receiveBufferSize = 64 * 1024
                    launch {
                        handleClient(socket)
                    }
                }
            } catch (e: Exception) {
                if (isRunning) {
                    Log.e("LocalMovieBoxServer", "Error in cast proxy socket loop", e)
                }
            }
        }
    }

    fun stop() {
        isRunning = false
        try {
            serverSocket?.close()
            serverSocket = null
        } catch (_: Exception) {}
        scope.cancel()
    }

    fun preBootstrapRegionToken(targetRegion: String) {
        MovieBoxLocalRouter.getInstance(context).preBootstrapRegionToken(targetRegion)
    }

    fun clearCache() {
        MovieBoxLocalRouter.getInstance(context).clearCache()
    }

    private suspend fun handleClient(socket: Socket) {
        withContext(Dispatchers.IO) {
            try {
                val reader = BufferedReader(InputStreamReader(socket.inputStream))
                val line = reader.readLine() ?: return@withContext
                val parts = line.split(" ")
                if (parts.size < 2) return@withContext

                val method = parts[0]
                val pathAndQuery = parts[1]
                val headersMap = mutableMapOf<String, String>()
                var lineHeader = reader.readLine()
                while (lineHeader != null && lineHeader.isNotEmpty()) {
                    val colonIdx = lineHeader.indexOf(':')
                    if (colonIdx != -1) {
                        headersMap[lineHeader.substring(0, colonIdx).trim().lowercase()] =
                            lineHeader.substring(colonIdx + 1).trim()
                    }
                    lineHeader = reader.readLine()
                }

                val questionMarkIndex = pathAndQuery.indexOf('?')
                val path = if (questionMarkIndex != -1) pathAndQuery.substring(0, questionMarkIndex) else pathAndQuery
                val query = if (questionMarkIndex != -1) pathAndQuery.substring(questionMarkIndex + 1) else ""

                if (path == "/cast-proxy") {
                    castProxy.handleCastProxy(socket, method, query, headersMap)
                    return@withContext
                }

                castProxy.sendResponse(socket, 404, "{\"error\": \"Cast proxy only\"}")
            } catch (e: Exception) {
                Log.e("LocalMovieBoxServer", "Error handling cast proxy client", e)
                try {
                    castProxy.sendResponse(socket, 500, "{\"code\": 500, \"msg\": \"Internal Server Error\"}")
                } catch (_: Exception) {}
            } finally {
                try {
                    socket.close()
                } catch (_: Exception) {}
            }
        }
    }
}
