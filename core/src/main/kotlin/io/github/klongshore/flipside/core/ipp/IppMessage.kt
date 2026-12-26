package io.github.klongshore.flipside.core.ipp

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/** The delimiter and value tags of RFC 8010 that this app writes or reads. */
object Tag {
    const val OPERATION = 0x01
    const val JOB = 0x02
    const val END = 0x03
    const val PRINTER = 0x04
    const val UNSUPPORTED = 0x05

    const val INTEGER = 0x21
    const val BOOLEAN = 0x22
    const val ENUM = 0x23
    const val OCTETS = 0x30
    const val DATE_TIME = 0x31
    const val RESOLUTION = 0x32
    const val RANGE = 0x33
    const val BEGIN_COLLECTION = 0x34
    const val TEXT_WITH_LANGUAGE = 0x35
    const val NAME_WITH_LANGUAGE = 0x36
    const val END_COLLECTION = 0x37
    const val TEXT = 0x41
    const val NAME = 0x42
    const val KEYWORD = 0x44
    const val URI = 0x45
    const val CHARSET = 0x47
    const val LANGUAGE = 0x48
    const val MIME_TYPE = 0x49
    const val MEMBER_NAME = 0x4a
}

object Operation {
    const val PRINT_JOB = 0x0002
    const val VALIDATE_JOB = 0x0004
    const val CANCEL_JOB = 0x0008
    const val GET_JOB_ATTRIBUTES = 0x0009
    const val GET_JOBS = 0x000a
    const val GET_PRINTER_ATTRIBUTES = 0x000b
}

data class Resolution(val x: Int, val y: Int, val perInch: Boolean = true)

/**
 * One attribute. Values are Int (integer, enum), Boolean, String, IntRange, [Resolution],
 * List<IppAttribute> (a collection) or ByteArray for anything this app doesn't interpret.
 */
data class IppAttribute(val name: String, val tag: Int, val values: List<Any>) {
    constructor(name: String, tag: Int, vararg values: Any) : this(name, tag, values.toList())

    val strings: List<String> get() = values.map { v ->
        when (v) {
            is IntRange -> if (v.first == v.last) "${v.first}" else "${v.first}-${v.last}"
            is Resolution -> "${v.x}x${v.y}" + if (v.perInch) "dpi" else "dpcm"
            is ByteArray -> v.joinToString("") { "%02x".format(it) }
            is List<*> -> v.joinToString(" ", "{", "}") { a -> (a as IppAttribute).let { "${it.name}=${it.strings.joinToString(",")}" } }
            else -> v.toString()
        }
    }
    val ints: List<Int> get() = values.filterIsInstance<Int>()

    companion object {
        fun collection(name: String, vararg members: IppAttribute) =
            IppAttribute(name, Tag.BEGIN_COLLECTION, listOf<Any>(members.toList()))
    }
}

data class IppGroup(val tag: Int, val attributes: List<IppAttribute>) {
    operator fun get(name: String): IppAttribute? = attributes.firstOrNull { it.name == name }
}

/** An IPP request or response without its document data. [code] is the operation or the status. */
data class IppMessage(
    val code: Int,
    val requestId: Int,
    val groups: List<IppGroup>,
    val versionMajor: Int = 1,
    val versionMinor: Int = 1,
) {
    fun group(tag: Int): IppGroup? = groups.firstOrNull { it.tag == tag }
    val isSuccess: Boolean get() = code < 0x0100

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        out.writeByte(versionMajor)
        out.writeByte(versionMinor)
        out.writeShort(code)
        out.writeInt(requestId)
        for (group in groups) {
            out.writeByte(group.tag)
            group.attributes.forEach { writeAttribute(out, it) }
        }
        out.writeByte(Tag.END)
        return bytes.toByteArray()
    }

    private fun writeAttribute(out: DataOutputStream, attribute: IppAttribute) {
        attribute.values.forEachIndexed { i, value ->
            writeValue(out, attribute.tag, if (i == 0) attribute.name else "", value)
        }
    }

    private fun writeValue(out: DataOutputStream, tag: Int, name: String, value: Any) {
        out.writeByte(tag)
        val nameBytes = name.toByteArray()
        out.writeShort(nameBytes.size)
        out.write(nameBytes)
        when (value) {
            is Int -> { out.writeShort(4); out.writeInt(value) }
            is Boolean -> { out.writeShort(1); out.writeByte(if (value) 1 else 0) }
            is IntRange -> { out.writeShort(8); out.writeInt(value.first); out.writeInt(value.last) }
            is Resolution -> { out.writeShort(9); out.writeInt(value.x); out.writeInt(value.y); out.writeByte(if (value.perInch) 3 else 4) }
            is ByteArray -> { out.writeShort(value.size); out.write(value) }
            is List<*> -> {
                out.writeShort(0)
                for (member in value) {
                    member as IppAttribute
                    writeValue(out, Tag.MEMBER_NAME, "", member.name)
                    member.values.forEach { writeValue(out, member.tag, "", it) }
                }
                out.writeByte(Tag.END_COLLECTION)
                out.writeShort(0)
                out.writeShort(0)
            }
            else -> { val b = value.toString().toByteArray(); out.writeShort(b.size); out.write(b) }
        }
    }

    companion object {
        /** Reads one message and leaves [input] at the first byte of document data, if there is any. */
        fun decode(input: InputStream): IppMessage {
            val data = DataInputStream(input)
            val major = data.readUnsignedByte()
            val minor = data.readUnsignedByte()
            val code = data.readUnsignedShort()
            val requestId = data.readInt()
            val groups = mutableListOf<IppGroup>()
            var tag = data.readUnsignedByte()
            while (tag != Tag.END) {
                if (tag >= 0x10) throw IOException("IPP value outside a group")
                val attributes = mutableListOf<IppAttribute>()
                val groupTag = tag
                tag = readAttributes(data, attributes)
                groups += IppGroup(groupTag, attributes)
            }
            return IppMessage(code, requestId, groups, major, minor)
        }

        /** Fills [into] until the next group or the end, and returns that delimiter. */
        private fun readAttributes(data: DataInputStream, into: MutableList<IppAttribute>): Int {
            while (true) {
                val tag = data.readUnsignedByte()
                if (tag < 0x10) return tag
                val name = String(readSized(data))
                val value = readValue(data, tag)
                if (name.isEmpty() && into.isNotEmpty()) {
                    val last = into.removeAt(into.size - 1)
                    into += last.copy(values = last.values + value)
                } else {
                    into += IppAttribute(name, tag, listOf(value))
                }
            }
        }

        private fun readSized(data: DataInputStream): ByteArray {
            val bytes = ByteArray(data.readUnsignedShort())
            data.readFully(bytes)
            return bytes
        }

        private fun readValue(data: DataInputStream, tag: Int): Any {
            val raw = readSized(data)
            fun int(at: Int) = ((raw[at].toInt() and 255) shl 24) or ((raw[at + 1].toInt() and 255) shl 16) or
                ((raw[at + 2].toInt() and 255) shl 8) or (raw[at + 3].toInt() and 255)
            return when {
                tag == Tag.BEGIN_COLLECTION -> readCollection(data)
                (tag == Tag.INTEGER || tag == Tag.ENUM) && raw.size == 4 -> int(0)
                tag == Tag.BOOLEAN && raw.size == 1 -> raw[0].toInt() != 0
                tag == Tag.RANGE && raw.size == 8 -> int(0)..int(4)
                tag == Tag.RESOLUTION && raw.size == 9 -> Resolution(int(0), int(4), raw[8].toInt() != 4)
                tag == Tag.TEXT_WITH_LANGUAGE || tag == Tag.NAME_WITH_LANGUAGE -> withoutLanguage(raw)
                tag in 0x40..0x4f -> String(raw)
                else -> raw
            }
        }

        private fun withoutLanguage(raw: ByteArray): String {
            val input = DataInputStream(raw.inputStream())
            return try { readSized(input); String(readSized(input)) } catch (_: EOFException) { "" }
        }

        private fun readCollection(data: DataInputStream): List<IppAttribute> {
            val members = mutableListOf<IppAttribute>()
            var pending: String? = null
            while (true) {
                val tag = data.readUnsignedByte()
                if (tag < 0x10) throw IOException("IPP collection was not closed")
                readSized(data) // names inside a collection are always empty
                val value = readValue(data, tag)
                val name = pending
                when {
                    tag == Tag.END_COLLECTION -> return members
                    tag == Tag.MEMBER_NAME -> pending = value as String
                    name != null -> { members += IppAttribute(name, tag, listOf(value)); pending = null }
                    members.isNotEmpty() -> {
                        val last = members.removeAt(members.size - 1)
                        members += last.copy(values = last.values + value)
                    }
                }
            }
        }
    }
}
