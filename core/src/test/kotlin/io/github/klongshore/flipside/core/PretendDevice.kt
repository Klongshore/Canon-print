package io.github.klongshore.flipside.core

import org.junit.Assume
import java.io.Closeable
import java.io.File
import java.util.concurrent.TimeUnit

/** Starts one of the Python stand-ins from tools/ and stops it afterwards. Skips the test without Python. */
class PretendDevice(script: String, vararg arguments: String, private val folder: File) : Closeable {
    private val log = File(folder, "$script.log")
    private val process: Process

    init {
        Assume.assumeTrue("python3 is needed", python("-c", "pass").first == 0)
        process = ProcessBuilder(listOf("python3", "-u", File(tools, script).path) + arguments).redirectErrorStream(true).redirectOutput(log).start()
        val until = System.currentTimeMillis() + 10_000
        while ("READY" !in log.readText()) {
            check(process.isAlive && System.currentTimeMillis() < until) { "$script didn't start: ${log.readText()}" }
            Thread.sleep(20)
        }
    }

    fun log(): String = log.readText()

    override fun close() {
        process.destroy()
        process.waitFor(5, TimeUnit.SECONDS)
    }

    companion object {
        val tools: File = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools") }.first { File(it, "pretend_printer.py").exists() }

        fun python(vararg arguments: String): Pair<Int, String> = try {
            val p = ProcessBuilder(listOf("python3") + arguments).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            p.waitFor() to text
        } catch (_: java.io.IOException) { -1 to "" }
    }
}
