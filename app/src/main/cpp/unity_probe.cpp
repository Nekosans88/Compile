// Lee la cabecera de un SerializedFile de Unity (globalgamemanagers, level0, resources.assets...)
// y devuelve "formatVersion|unityVersion|buildTarget".
#include <jni.h>
#include <string>
#include <cstdint>
#include <cstring>

static uint32_t be32(const uint8_t* p){ return (uint32_t)p[0]<<24|(uint32_t)p[1]<<16|(uint32_t)p[2]<<8|p[3]; }

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_unityport_core_NativeProbe_parseSerializedHeader(JNIEnv* env, jobject, jbyteArray head) {
    jsize n = env->GetArrayLength(head);
    if (n < 48) return nullptr;
    std::string buf(n, 0);
    env->GetByteArrayRegion(head, 0, n, reinterpret_cast<jbyte*>(&buf[0]));
    const uint8_t* d = reinterpret_cast<const uint8_t*>(buf.data());

    // Cabecera siempre en big-endian: metadataSize(4), fileSize(4), version(4), dataOffset(4), endian(1)...
    uint32_t version = be32(d + 8);
    if (version < 9 || version > 100) return nullptr; // Unity 5.0 en adelante
    // Desde la versión 9 el byte de endianness está en la posición 16 (igual en la versión 22+).
    bool bigEndian = d[16] != 0;
    // Versión 22+ (Unity 2020.1+): cabecera de 48 bytes. Versiones 9-21: 20 bytes.
    // La cadena de versión de Unity es lo primero de los metadatos.
    size_t s = version >= 22 ? 48 : 20;
    while (s < (size_t)n && !(d[s] >= '0' && d[s] <= '9')) s++;
    size_t e = s; while (e < (size_t)n && d[e] != 0) e++;
    if (e >= (size_t)n) return nullptr;
    std::string unityVer(reinterpret_cast<const char*>(d + s), e - s);
    int32_t target = -1;
    if (e + 5 <= (size_t)n) {
        if (bigEndian) target = (int32_t)be32(d + e + 1);
        else memcpy(&target, d + e + 1, 4);
    }
    std::string out = std::to_string(version) + "|" + unityVer + "|" + std::to_string(target);
    return env->NewStringUTF(out.c_str());
}
