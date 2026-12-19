package com.example.download

/**
 * Shared pure-JVM test doubles for the download engines (no MockWebServer dependency).
 *
 * [FakeFetcher] is a route-table [HttpFetcher]: each URL maps to a [FakeRoute] that
 * serves a fixed response, a scripted sequence of responses/throwables, or always
 * throws. Every request is recorded (URL + Range header) so tests can assert on
 * resume behavior.
 */
class FakeFetcher(private vararg val routes: Pair<String, FakeRoute>) : HttpFetcher {

    /** Every URL requested, in order. */
    val requests = mutableListOf<String>()

    /** The Range header sent with each request (null when no Range was set). */
    val rangeRequests = mutableListOf<String?>()

    val totalRequests: Int get() = requests.size

    fun requestCount(url: String): Int = requests.count { it == url }

    /** Convenience for HLS tests: no Range headers are expected there. */
    val lastRangeHeader: String?
        get() = rangeRequests.lastOrNull()

    override fun get(url: String, headers: Map<String, String>): HttpResponse {
        requests.add(url)
        rangeRequests.add(headers["Range"])
        val route = routes.firstOrNull { it.first == url }?.second
            ?: throw HttpNetworkException("No fake route for $url")
        return route.next()
    }
}

/** Scripted response behavior for one URL. */
class FakeRoute private constructor(private val script: List<Any>) {

    private var index = 0

    @Synchronized
    fun next(): HttpResponse {
        val item = script[minOf(index, script.size - 1)]
        if (index < script.size - 1) index++
        return when (item) {
            is HttpResponse -> item
            is Throwable -> throw item
            else -> throw IllegalStateException("Bad fake route item: $item")
        }
    }

    companion object {
        /** Always answer with this response. */
        fun once(code: Int, body: ByteArray): FakeRoute =
            FakeRoute(listOf(HttpResponse(code, emptyMap(), body)))

        /** Always answer with this full response object. */
        fun once(response: HttpResponse): FakeRoute =
            FakeRoute(listOf(response))

        /** Serve each item in order (HttpResponse or Throwable), repeating the last. */
        fun script(vararg items: Any): FakeRoute = FakeRoute(items.toList())

        /** Always throw this error. */
        fun alwaysThrow(error: Throwable): FakeRoute =
            FakeRoute(listOf(error))
    }
}

/** Test sleeper that records every backoff/park duration instead of sleeping. */
class RecordingSleeper : (Long) -> Unit {
    val sleeps = mutableListOf<Long>()
    override fun invoke(ms: Long) {
        sleeps.add(ms)
    }
}
