package dawr.cli

import dawr.core.ProcessRef
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Calls [stopCommand] when this process ends early, by a signal or a failure. */
internal class StopWithUs(private val stopCommand: (ProcessRef) -> Unit) : AutoCloseable {
    private var process: ProcessRef? = null
    private var stopping = false
    private val done = CountDownLatch(1)
    private val hook = Thread(::stop)

    val isStopping @Synchronized get() = stopping

    init {
        Runtime.getRuntime().addShutdownHook(hook)
    }

    /** A signal waits until [begin] has returned. After a signal nothing starts, and this never returns. */
    fun start(begin: () -> ProcessRef): ProcessRef {
        synchronized(this) {
            if (!stopping) return begin().also { process = it }
        }
        while (true) Thread.sleep(Long.MAX_VALUE)
    }

    /** The command has ended. */
    @Synchronized
    fun finished() {
        process = null
    }

    /** After a signal the main thread still has time to note the end in the ledger. */
    fun stop() {
        val running = synchronized(this) {
            stopping = true
            process
        }
        running?.let {
            stopCommand(it)
            done.await(3, TimeUnit.SECONDS)
        }
    }

    override fun close() {
        synchronized(this) { process }?.let(stopCommand)
        done.countDown()
        try {
            Runtime.getRuntime().removeShutdownHook(hook)
        } catch (_: IllegalStateException) {
            // The hook is running.
        }
    }
}
