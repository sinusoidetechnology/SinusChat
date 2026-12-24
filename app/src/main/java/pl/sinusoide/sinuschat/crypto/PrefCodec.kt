package pl.sinusoide.sinuschat.crypto

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

object PrefCodec {

    private const val VERSION = 1
    private const val T_STRING = 1
    private const val T_INT = 2
    private const val T_LONG = 3
    private const val T_FLOAT = 4
    private const val T_BOOL = 5
    private const val T_SET = 6

    fun encode(values: Map<String, Any?>): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        val kept = values.filterValues { supported(it) }
        out.writeByte(VERSION)
        out.writeInt(kept.size)
        for ((k, v) in kept) {
            text(out, k)
            when (v) {
                is String -> { out.writeByte(T_STRING); text(out, v) }
                is Int -> { out.writeByte(T_INT); out.writeInt(v) }
                is Long -> { out.writeByte(T_LONG); out.writeLong(v) }
                is Float -> { out.writeByte(T_FLOAT); out.writeFloat(v) }
                is Boolean -> { out.writeByte(T_BOOL); out.writeBoolean(v) }
                is Set<*> -> {
                    out.writeByte(T_SET)
                    out.writeInt(v.size)
                    for (s in v) text(out, s as String)
                }
            }
        }
        out.flush()
        val size = bytes.size()
        val pad = padded(size) - size
        if (pad > 0) bytes.write(ByteArray(pad))
        return bytes.toByteArray()
    }

    fun decode(raw: ByteArray): HashMap<String, Any> {
        val inp = DataInputStream(ByteArrayInputStream(raw))
        if (inp.readUnsignedByte() != VERSION) throw IOException("Nieznana wersja ustawień")
        val count = inp.readInt()
        if (count < 0 || count > raw.size) throw IOException("Uszkodzone ustawienia")
        val out = HashMap<String, Any>()
        repeat(count) {
            val k = text(inp, raw.size)
            out[k] = when (inp.readUnsignedByte()) {
                T_STRING -> text(inp, raw.size)
                T_INT -> inp.readInt()
                T_LONG -> inp.readLong()
                T_FLOAT -> inp.readFloat()
                T_BOOL -> inp.readBoolean()
                T_SET -> {
                    val n = inp.readInt()
                    if (n < 0 || n > raw.size) throw IOException("Uszkodzone ustawienia")
                    HashSet<String>().apply { repeat(n) { add(text(inp, raw.size)) } }
                }
                else -> throw IOException("Nieznany typ ustawienia")
            }
        }
        return out
    }

    fun padded(size: Int): Int {
        val step = when {
            size <= 16 * 1024 -> 1024
            size <= 256 * 1024 -> 8 * 1024
            else -> 64 * 1024
        }
        return (size + step - 1) / step * step
    }

    private fun supported(v: Any?): Boolean = when (v) {
        is String, is Int, is Long, is Float, is Boolean -> true
        is Set<*> -> v.all { it is String }
        else -> false
    }

    private fun text(out: DataOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        out.writeInt(b.size)
        out.write(b)
    }

    private fun text(inp: DataInputStream, limit: Int): String {
        val n = inp.readInt()
        if (n < 0 || n > limit) throw IOException("Uszkodzone ustawienia")
        val b = ByteArray(n)
        inp.readFully(b)
        return String(b, Charsets.UTF_8)
    }
}
