package com.example.unityport.core

import java.io.ByteArrayOutputStream

/**
 * Genera un AndroidManifest.xml binario (AXML) para juegos web, sin aapt2 ni resources.arsc.
 * Así el modo web funciona también en teléfonos de 32 bits, donde no hay binarios aapt2.
 */
object AxmlManifest {
    private const val NS = "http://schemas.android.com/apk/res/android"
    private val IDS = mapOf(
        "label" to 0x01010001, "name" to 0x01010003, "exported" to 0x01010010,
        "screenOrientation" to 0x0101001e, "configChanges" to 0x0101001f,
        "minSdkVersion" to 0x0101020c, "versionCode" to 0x0101021b, "versionName" to 0x0101021c,
        "targetSdkVersion" to 0x01010270, "allowBackup" to 0x01010280, "hardwareAccelerated" to 0x010102d3
    )

    private class A(val android: Boolean, val name: String, val type: Int, val str: String? = null, val num: Int = 0)
    private class N(val name: String, val attrs: List<A>, val kids: List<N> = emptyList())

    private class W {
        val o = ByteArrayOutputStream()
        val size get() = o.size()
        fun u8(v: Int) { o.write(v and 255) }
        fun u16(v: Int) { u8(v); u8(v shr 8) }
        fun u32(v: Int) { u16(v and 0xFFFF); u16(v ushr 16) }
        fun bytes(b: ByteArray) = o.write(b)
    }

    fun web(pkg: String, label: String): ByteArray {
        fun s(n: String, v: String) = A(true, n, 0x03, str = v)
        fun i(n: String, v: Int) = A(true, n, 0x10, num = v)
        fun h(n: String, v: Int) = A(true, n, 0x11, num = v)
        fun b(n: String, v: Boolean) = A(true, n, 0x12, num = if (v) -1 else 0)
        val root = N("manifest", listOf(A(false, "package", 0x03, str = pkg), i("versionCode", 1), s("versionName", "1.0")), listOf(
            N("uses-sdk", listOf(i("minSdkVersion", 24), i("targetSdkVersion", 34))),
            N("uses-permission", listOf(s("name", "android.permission.INTERNET"))),
            N("application", listOf(s("label", label), b("hardwareAccelerated", true), b("allowBackup", false)), listOf(
                N("activity", listOf(
                    s("name", "com.unityport.overlay.WebGameActivity"), b("exported", true),
                    h("screenOrientation", 6), h("configChanges", 0x1FF0)
                ), listOf(
                    N("intent-filter", emptyList(), listOf(
                        N("action", listOf(s("name", "android.intent.action.MAIN"))),
                        N("category", listOf(s("name", "android.intent.category.LAUNCHER")))
                    ))
                ))
            ))
        ))
        return encode(root)
    }

    private fun encode(root: N): ByteArray {
        // Los nombres de atributos con resource id van primero en la tabla de strings, ordenados por id.
        val used = LinkedHashSet<String>()
        fun collect(n: N) { n.attrs.filter { it.android }.forEach { used += it.name }; n.kids.forEach { collect(it) } }
        collect(root)
        val resNames = used.sortedBy { IDS.getValue(it) }
        val pool = ArrayList<String>(resNames)
        val idx = HashMap<String, Int>()
        resNames.forEachIndexed { i, s -> idx[s] = i }
        fun sid(s: String): Int = idx.getOrPut(s) { pool.add(s); pool.size - 1 }

        fun register(n: N) {
            sid(n.name)
            n.attrs.forEach { a -> sid(a.name); a.str?.let { sid(it) } }
            n.kids.forEach { register(it) }
        }
        sid("android"); sid(NS); register(root)

        var line = 1
        val body = W()
        fun ns(type: Int) { body.u16(type); body.u16(16); body.u32(24); body.u32(line++); body.u32(-1); body.u32(sid("android")); body.u32(sid(NS)) }
        fun emit(n: N) {
            val attrs = n.attrs.sortedWith(compareBy({ if (it.android) 1 else 0 }, { if (it.android) IDS.getValue(it.name) else 0 }))
            body.u16(0x0102); body.u16(16); body.u32(36 + 20 * attrs.size); body.u32(line++); body.u32(-1)
            body.u32(-1); body.u32(sid(n.name))
            body.u16(20); body.u16(20); body.u16(attrs.size); body.u16(0); body.u16(0); body.u16(0)
            attrs.forEach { a ->
                body.u32(if (a.android) sid(NS) else -1)
                body.u32(sid(a.name))
                body.u32(if (a.type == 0x03) sid(a.str!!) else -1)
                body.u16(8); body.u8(0); body.u8(a.type)
                body.u32(if (a.type == 0x03) sid(a.str!!) else a.num)
            }
            n.kids.forEach { emit(it) }
            body.u16(0x0103); body.u16(16); body.u32(24); body.u32(line++); body.u32(-1); body.u32(-1); body.u32(sid(n.name))
        }
        ns(0x0100); emit(root); ns(0x0101)

        // tabla de strings (UTF-16)
        val data = W()
        val offs = IntArray(pool.size)
        pool.forEachIndexed { i, s -> offs[i] = data.size; data.u16(s.length); s.forEach { data.u16(it.code) }; data.u16(0) }
        val stringsStart = 28 + 4 * pool.size
        val raw = stringsStart + data.size
        val pad = (4 - raw % 4) % 4
        val sp = W()
        sp.u16(0x0001); sp.u16(28); sp.u32(raw + pad); sp.u32(pool.size); sp.u32(0); sp.u32(0); sp.u32(stringsStart); sp.u32(0)
        offs.forEach { sp.u32(it) }
        sp.bytes(data.o.toByteArray()); repeat(pad) { sp.u8(0) }

        // mapa de resource ids de los atributos
        val rm = W()
        rm.u16(0x0180); rm.u16(8); rm.u32(8 + 4 * resNames.size)
        resNames.forEach { rm.u32(IDS.getValue(it)) }

        val out = W()
        val total = 8 + sp.size + rm.size + body.size
        out.u16(0x0003); out.u16(8); out.u32(total)
        out.bytes(sp.o.toByteArray()); out.bytes(rm.o.toByteArray()); out.bytes(body.o.toByteArray())
        return out.o.toByteArray()
    }
}
