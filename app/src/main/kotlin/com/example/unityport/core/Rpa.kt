package com.example.unityport.core

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.nio.channels.Channels
import java.util.zip.InflaterInputStream

/**
 * Lector de archivos .rpa de Ren'Py (RPA-3.0, RPA-2.0 y RPA-1.0).
 * Ren'Py para Android ignora los .rpa que están dentro del APK (solo lee archivos sueltos de
 * assets/x-game), así que al crear el APK se descomprime su contenido y se copia como archivos
 * sueltos. El índice del .rpa es un pickle de Python con {nombre: [(offset, tamaño[, inicio])]}.
 */
object Rpa {
    /** Parte de un archivo: [len] bytes desde [offset], precedidos por [start]. */
    class Part(val offset: Long, val len: Long, val start: ByteArray)

    class Entry(val name: String, val parts: List<Part>)

    /** Devuelve las entradas del .rpa, o null si el archivo no es un RPA reconocible. */
    fun read(file: File): List<Entry>? = try {
        RandomAccessFile(file, "r").use { raf ->
            val size = raf.length()
            if (size < 8) return null
            val head = ByteArray(minOf(size, 64L).toInt())
            raf.readFully(head)
            val text = String(head, Charsets.ISO_8859_1)
            when {
                text.startsWith("RPA-3.0 ") -> {
                    val m = Regex("^RPA-3\\.0 +([0-9a-fA-F]+) +([0-9a-fA-F]+)").find(text)
                        ?: return null
                    val indexOffset = java.lang.Long.parseUnsignedLong(m.groupValues[1], 16)
                    val key = java.lang.Long.parseUnsignedLong(m.groupValues[2], 16)
                    val index = readIndex(raf, indexOffset) as? Map<*, *> ?: return null
                    parse(index, key)
                }
                text.startsWith("RPA-2.0 ") -> {
                    val m = Regex("^RPA-2\\.0 +([0-9a-fA-F]+)").find(text) ?: return null
                    val indexOffset = java.lang.Long.parseUnsignedLong(m.groupValues[1], 16)
                    val index = readIndex(raf, indexOffset) as? Map<*, *> ?: return null
                    parse(index, null)
                }
                head[0] == 0x78.toByte() -> {
                    val index = readIndex(raf, 0) as? Map<*, *> ?: return null
                    parse(index, null)
                }
                else -> null
            }
        }
    } catch (e: Exception) {
        null
    }

    private fun parse(index: Map<*, *>, key: Long?): List<Entry> {
        val out = ArrayList<Entry>()
        for ((k, v) in index) {
            val name = k as? String ?: continue
            val tuples = v as? List<*> ?: continue
            val parts = ArrayList<Part>()
            for (t in tuples) {
                val tup = t as? List<*> ?: continue
                if (tup.size < 2) continue
                var offset = num(tup[0]) ?: continue
                var len = num(tup[1]) ?: continue
                if (key != null) {
                    offset = offset xor key
                    len = len xor key
                }
                val start = if (key != null && tup.size >= 3) bytes(tup[2]) else ByteArray(0)
                if (offset < 0 || len < 0) continue
                parts += Part(offset, len, start)
            }
            if (parts.isNotEmpty()) out += Entry(name, parts)
        }
        return out
    }

    private fun num(v: Any?): Long? = (v as? Number)?.toLong()

    private fun bytes(v: Any?): ByteArray = when (v) {
        is ByteArray -> v
        is String -> v.toByteArray(Charsets.ISO_8859_1)
        else -> ByteArray(0)
    }

    /** Lee el índice (zlib + pickle) que empieza en [offset]. */
    private fun readIndex(raf: RandomAccessFile, offset: Long): Any? {
        raf.seek(offset)
        val raw = BufferedInputStream(Channels.newInputStream(raf.channel), 1 shl 16)
        InflaterInputStream(raw).use { z -> return Pickle(z).read() }
    }

    /** Abre un flujo con el contenido completo de una entrada (una o varias partes). */
    fun open(file: File, parts: List<Part>): InputStream {
        if (parts.size == 1) return openPart(file, parts[0])
        val streams = parts.map { openPart(file, it) }
        val e = object : java.util.Enumeration<InputStream> {
            private var i = 0
            override fun hasMoreElements() = i < streams.size
            override fun nextElement(): InputStream = streams[i++]
        }
        return java.io.SequenceInputStream(e)
    }

    private fun openPart(file: File, p: Part): InputStream {
        val fis = FileInputStream(file)
        fis.channel.position(p.offset)
        val body: InputStream = Limited(fis, p.len)
        return if (p.start.isEmpty()) body else java.io.SequenceInputStream(java.io.ByteArrayInputStream(p.start), body)
    }

    /** Flujo de solo lectura limitado a [limit] bytes del flujo base. */
    private class Limited(private val base: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left <= 0) return -1
            val b = base.read()
            if (b >= 0) left--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = base.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }

        override fun close() = base.close()
    }

    /** Lector mínimo de pickle de Python (dict, list, tuple, str, bytes, int, bool, None). */
    private class Pickle(private val inp: InputStream) {
        private data class Global(val module: String, val name: String)

        private val stack = ArrayList<Any?>()
        private val marks = ArrayList<Int>()
        private val memo = HashMap<Int, Any?>()

        fun read(): Any? {
            while (true) {
                val op = inp.read()
                if (op < 0) throw EOFException()
                when (op) {
                    0x2e -> return pop() // STOP
                    0x80 -> skip(1) // PROTO
                    0x95 -> skip(8) // FRAME
                    0x28 -> marks += stack.size // MARK
                    0x7d -> stack.add(LinkedHashMap<Any?, Any?>()) // EMPTY_DICT
                    0x5d -> stack.add(ArrayList<Any?>()) // EMPTY_LIST
                    0x29 -> stack.add(ArrayList<Any?>()) // EMPTY_TUPLE
                    0x58 -> stack.add(str(u32(), "UTF-8")) // BINUNICODE
                    0x8c -> stack.add(str(u8(), "UTF-8")) // SHORT_BINUNICODE
                    0x8d -> stack.add(str(u64(), "UTF-8")) // BINUNICODE8
                    0x54 -> stack.add(str(u32(), "ISO-8859-1")) // BINSTRING
                    0x55 -> stack.add(str(u8(), "ISO-8859-1")) // SHORT_BINSTRING
                    0x42 -> stack.add(raw(u32())) // BINBYTES
                    0x43 -> stack.add(raw(u8())) // SHORT_BINBYTES
                    0x8e -> stack.add(raw(u64())) // BINBYTES8
                    0x96 -> stack.add(raw(u64())) // BYTEARRAY8
                    0x4a -> stack.add(u32().toLong()) // BININT
                    0x4b -> stack.add(u8().toLong()) // BININT1
                    0x4d -> stack.add(u16().toLong()) // BININT2
                    0x49 -> stack.add(intText(line())) // INT
                    0x4c -> stack.add(line().trimEnd('L').toLong()) // LONG
                    0x8a -> stack.add(longLE(u8())) // LONG1
                    0x8b -> stack.add(longLE(u32())) // LONG4
                    0x4e -> stack.add(null) // NONE
                    0x88 -> stack.add(true) // NEWTRUE
                    0x89 -> stack.add(false) // NEWFALSE
                    0x85 -> stack.add(tuple(1)) // TUPLE1
                    0x86 -> stack.add(tuple(2)) // TUPLE2
                    0x87 -> stack.add(tuple(3)) // TUPLE3
                    0x74 -> stack.add(popMark()) // TUPLE
                    0x30 -> pop() // POP
                    0x31 -> popMark() // POP_MARK
                    0x32 -> stack.add(stack.lastOrNull()) // DUP
                    0x61 -> { // APPEND
                        val v = pop()
                        (stack.lastOrNull() as? ArrayList<Any?>)?.add(v)
                    }
                    0x65 -> { // APPENDS
                        val items = popMark()
                        (stack.lastOrNull() as? ArrayList<Any?>)?.addAll(items)
                    }
                    0x73 -> { // SETITEM
                        val v = pop()
                        val k = pop()
                        val d = stack.lastOrNull() as? MutableMap<Any?, Any?> ?: continue
                        d[k] = v
                    }
                    0x75 -> { // SETITEMS
                        val items = popMark()
                        val d = stack.lastOrNull() as? MutableMap<Any?, Any?> ?: continue
                        var i = 0
                        while (i + 1 < items.size) {
                            d[items[i]] = items[i + 1]
                            i += 2
                        }
                    }
                    0x94 -> memo[memo.size] = stack.lastOrNull() // MEMOIZE
                    0x71 -> memo[u8()] = stack.lastOrNull() // BINPUT
                    0x72 -> memo[u32()] = stack.lastOrNull() // LONG_BINPUT
                    0x70 -> memo[line().toInt()] = stack.lastOrNull() // PUT
                    0x68 -> stack.add(memo[u8()]) // BINGET
                    0x6a -> stack.add(memo[u32()]) // LONG_BINGET
                    0x67 -> stack.add(memo[line().toInt()]) // GET
                    0x63 -> stack.add(Global(line(), line())) // GLOBAL
                    0x93 -> { // STACK_GLOBAL
                        val name = pop() as? String ?: throw EOFException()
                        val module = pop() as? String ?: throw EOFException()
                        stack.add(Global(module, name))
                    }
                    0x52 -> { // REDUCE
                        val args = pop()
                        val fn = pop() as? Global
                        val list = (args as? List<*>) ?: listOf(args)
                        stack.add(reduce(fn, list))
                    }
                    else -> throw IllegalStateException("pickle: opcode $op no soportado")
                }
            }
        }

        private fun reduce(fn: Global?, args: List<*>): Any? {
            if (fn != null && fn.name == "encode" && (fn.module == "_codecs" || fn.module == "codecs")) {
                val s = args.getOrNull(0)
                val enc = args.getOrNull(1) as? String ?: "latin1"
                return when (s) {
                    is String -> s.toByteArray(if (enc.equals("latin1", true) || enc.equals("latin-1", true)) Charsets.ISO_8859_1 else Charsets.UTF_8)
                    is ByteArray -> s
                    else -> ByteArray(0)
                }
            }
            if (fn != null && (fn.name == "bytes" || fn.name == "bytearray") &&
                (fn.module == "__builtin__" || fn.module == "builtins")
            ) {
                val a = args.getOrNull(0)
                return when (a) {
                    null -> ByteArray(0)
                    is ByteArray -> a
                    is String -> a.toByteArray(Charsets.ISO_8859_1)
                    is List<*> -> ByteArray(a.size) { ((a[it] as? Number)?.toInt() ?: 0).toByte() }
                    else -> ByteArray(0)
                }
            }
            throw IllegalStateException("pickle: objeto ${fn?.module}.${fn?.name} no soportado")
        }

        private fun pop(): Any? {
            if (stack.isEmpty()) throw EOFException()
            return stack.removeAt(stack.size - 1)
        }

        private fun popMark(): ArrayList<Any?> {
            if (marks.isEmpty()) throw EOFException()
            val m = marks.removeAt(marks.size - 1)
            val rv = ArrayList<Any?>(stack.subList(m, stack.size))
            stack.subList(m, stack.size).clear()
            return rv
        }

        private fun tuple(n: Int): ArrayList<Any?> {
            val rv = ArrayList<Any?>(n)
            repeat(n) { rv.add(null) }
            for (i in n - 1 downTo 0) rv[i] = pop()
            return rv
        }

        private fun intText(s: String): Any = when (s) {
            "00" -> false
            "01" -> true
            else -> s.toLong()
        }

        private fun u8(): Int {
            val b = inp.read()
            if (b < 0) throw EOFException()
            return b
        }

        private fun u16(): Int = u8() or (u8() shl 8)

        private fun u32(): Int = u8() or (u8() shl 8) or (u8() shl 16) or (u8() shl 24)

        private fun u64(): Long = (u32().toLong() and 0xffffffffL) or ((u32().toLong() and 0xffffffffL) shl 32)

        private fun skip(n: Int) {
            repeat(n) { u8() }
        }

        private fun size(n: Long): Int {
            if (n < 0 || n > 256L * 1024 * 1024) throw EOFException()
            return n.toInt()
        }

        private fun raw(n: Int): ByteArray {
            val b = ByteArray(size(n.toLong() and 0xffffffffL))
            var off = 0
            while (off < b.size) {
                val r = inp.read(b, off, b.size - off)
                if (r < 0) throw EOFException()
                off += r
            }
            return b
        }

        private fun raw(n: Long): ByteArray = raw(size(n))

        private fun str(n: Int, charset: String): String = String(raw(n), java.nio.charset.Charset.forName(charset))

        private fun str(n: Long, charset: String): String = str(size(n), charset)

        private fun longLE(n: Int): Long {
            val len = size(n.toLong())
            if (len == 0) return 0
            if (len > 64) throw EOFException()
            val b = ByteArray(len)
            var off = 0
            while (off < len) {
                val r = inp.read(b, off, len - off)
                if (r < 0) throw EOFException()
                off += r
            }
            b.reverse()
            return BigInteger(b).toLong()
        }

        private fun line(): String {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = inp.read()
                if (b < 0) throw EOFException()
                if (b == '\n'.code) return out.toString("ISO-8859-1")
                out.write(b)
                if (out.size() > 4096) throw EOFException()
            }
        }
    }
}
