package dawr.core

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/** Like `map`, with a thread for each item, because each one can wait seconds for a tool. */
internal fun <T, R> List<T>.mapAtOnce(transform: (T) -> R): List<R> {
    if (size < 2) return map(transform)
    return Executors.newFixedThreadPool(size).use { pool ->
        val results = map { pool.submit(Callable { transform(it) }) }
        try {
            results.map { it.get() }
        } catch (stopped: InterruptedException) {
            pool.shutdownNow()
            throw stopped
        } catch (failure: ExecutionException) {
            throw failure.cause ?: failure
        }
    }
}
