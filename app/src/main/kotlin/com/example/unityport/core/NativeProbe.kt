package com.example.unityport.core
object NativeProbe {
    init { System.loadLibrary("unityprobe") }
    external fun parseSerializedHeader(head: ByteArray): String?
}
