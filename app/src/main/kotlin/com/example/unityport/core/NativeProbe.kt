package com.example.unityport.core
object NativeProbe {
    init { System.loadLibrary("unityprobe") }
    external fun parseSerializedHeader(head: ByteArray): String?
    external fun convertTextureToAstc(src: String, dst: String, block: Int, quality: Int): Int
}
