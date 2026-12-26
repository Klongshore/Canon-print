package io.github.klongshore.flipside.core.ipp

import io.github.klongshore.flipside.core.net.HttpPost
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger

/** Where the printer is on the home network. [host] is an address or a name. */
data class PrinterAddress(val host: String, val port: Int = 631, val path: String = "/ipp/print", val bjnpOffset: Int = 0) {
    val uri get() = "ipp://${if (':' in host) "[$host]" else host}:$port$path"
}

/** The printer answered, but turned the request down. */
class IppException(val status: Int, val detail: String) : IOException("The printer answered %s%s".format(describe(status), if (detail.isBlank()) "" else ": $detail")) {
    val isBusy get() = status == 0x0507 || status == 0x0506 || status == 0x0502
    val isBadAttribute get() = status == 0x040b || status == 0x0400 || status == 0x040e
    val isNotFound get() = status == 0x0406 || status == 0x0407

    companion object {
        fun describe(status: Int) = when (status) {
            0x0400 -> "that it doesn't understand the request"
            0x0403 -> "that this isn't allowed"
            0x0404 -> "that this isn't possible now"
            0x0406 -> "that it can't find that job"
            0x040a -> "that it can't print this format"
            0x040b -> "that it doesn't have one of the chosen settings"
            0x0500 -> "that something went wrong inside it"
            0x0502 -> "that it isn't available"
            0x0504 -> "that it has a fault"
            0x0506 -> "that it isn't taking jobs"
            0x0507 -> "that it's busy"
            else -> "with code %04x".format(status)
        }
    }
}

/** Talks to one printer. Every call opens its own connection, because old printers drop idle ones. */
open class IppClient(val address: PrinterAddress, private val user: String = "Flipside Print") {
    private val ids = AtomicInteger(1)

    @Volatile private var transfer: HttpPost? = null

    private fun operationGroup(vararg more: IppAttribute) = IppGroup(Tag.OPERATION, listOf(
        IppAttribute("attributes-charset", Tag.CHARSET, "utf-8"),
        IppAttribute("attributes-natural-language", Tag.LANGUAGE, "en-us"),
        IppAttribute("printer-uri", Tag.URI, address.uri),
    ) + more)

    private fun call(operation: Int, groups: List<IppGroup>, document: ((OutputStream) -> Unit)? = null): IppMessage {
        val request = IppMessage(operation, ids.getAndIncrement(), groups)
        val http = HttpPost(address.host, address.port)
        if (document != null) transfer = http
        val answer = try {
            IppMessage.decode(http.send(address.path, "application/ipp", request.encode(),
                goOnAfter = { early -> IppMessage.decode(early.inputStream()).isSuccess }, document = document))
        } finally {
            if (document != null) transfer = null
        }
        if (!answer.isSuccess) {
            val message = answer.group(Tag.OPERATION)?.get("status-message")?.strings?.firstOrNull().orEmpty()
            val refused = answer.group(Tag.UNSUPPORTED)?.attributes?.joinToString { it.name }.orEmpty()
            throw IppException(answer.code, listOf(message, refused).filter { it.isNotBlank() }.joinToString(", "))
        }
        return answer
    }

    open fun printerInfo(): PrinterInfo = PrinterInfo(
        call(Operation.GET_PRINTER_ATTRIBUTES, listOf(operationGroup(
            IppAttribute("requesting-user-name", Tag.NAME, user),
            IppAttribute("requested-attributes", Tag.KEYWORD, "all"),
        ))),
    )

    /** Sends one job and returns once the printer has taken all of it. */
    open fun print(ticket: JobTicket, document: (OutputStream) -> Unit): JobStatus {
        val answer = call(Operation.PRINT_JOB, listOf(
            operationGroup(
                IppAttribute("requesting-user-name", Tag.NAME, user),
                IppAttribute("job-name", Tag.NAME, ticket.name.take(80)),
                IppAttribute("document-format", Tag.MIME_TYPE, ticket.format),
            ),
            IppGroup(Tag.JOB, ticket.attributes),
        ), document)
        return jobStatus(answer) ?: JobStatus(0, JobState.UNKNOWN)
    }

    open fun job(id: Int): JobStatus = jobStatus(call(Operation.GET_JOB_ATTRIBUTES, listOf(operationGroup(
        IppAttribute("job-id", Tag.INTEGER, id),
        IppAttribute("requesting-user-name", Tag.NAME, user),
        IppAttribute("requested-attributes", Tag.KEYWORD, "job-id", "job-state", "job-state-reasons", "job-media-sheets-completed"),
    )))) ?: JobStatus(id, JobState.UNKNOWN)

    open fun cancel(id: Int) {
        call(Operation.CANCEL_JOB, listOf(operationGroup(
            IppAttribute("job-id", Tag.INTEGER, id),
            IppAttribute("requesting-user-name", Tag.NAME, user),
        )))
    }

    /** Breaks off a job that is still being sent. */
    open fun stopSending() { transfer?.close() }

    private fun jobStatus(answer: IppMessage): JobStatus? {
        val job = answer.group(Tag.JOB) ?: return null
        return JobStatus(
            id = job["job-id"]?.ints?.firstOrNull() ?: 0,
            state = JobState.of(job["job-state"]?.ints?.firstOrNull()),
            reasons = job["job-state-reasons"]?.strings.orEmpty().filter { it != "none" },
            sheetsDone = job["job-media-sheets-completed"]?.ints?.firstOrNull(),
        )
    }
}
