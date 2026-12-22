package dawr.core

import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.WRITE

/** Holds a file lock from its own process until it is stopped. */
fun main(args: Array<String>) {
    FileChannel.open(Path.of(args.single()), CREATE, WRITE).use { file ->
        file.lock()
        println("locked")
        Thread.sleep(30_000)
    }
}
