// Lee la cabecera de un SerializedFile de Unity (globalgamemanagers, level0, resources.assets...)
// y devuelve "formatVersion|unityVersion|buildTarget".
#include <jni.h>
#include <string>
#include <cstdint>
#include <cstring>

static uint32_t be32(const uint8_t* p){ return (uint32_t)p[0]<<24|p[1]<<16|p[2]<<8|p[3]; }

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_unityport_core_NativeProbe_parseSerializedHeader(JNIEnv* env, jobject, jbyteArray head) {
    jsize n = env->GetArrayLength(head);
    if (n < 32) return nullptr;
    std::string buf(n, 0);
    env->GetByteArrayRegion(head, 0, n, reinterpret_cast<jbyte*>(&buf[0]));
    const uint8_t* d = reinterpret_cast<const uint8_t*>(buf.data());

    uint32_t version = be32(d + 8);          // metadataSize, fileSize, version (big endian)
    if (version < 7 || version > 100) return nullptr;
    size_t off = 16;                          // + dataOffset
    bool bigEndian = true;
    if (version >= 9) { bigEndian = d[off] != 0; off += 4; }
    if (version >= 22) { off = 20 + 4 + 8 + 8 + 8; /* metaSize,fileSize,dataOff,unk + endian */
        bigEndian = d[20] != 0; off = 20 + 4 + 4 + 8 + 8 + 8 - 4; }
    // Para v22+ la disposición exacta: ver UnityFS docs; aquí buscamos la cadena de versión de forma robusta.
    size_t s = off; 
    while (s < (size_t)n && !(d[s] >= '0' && d[s] <= '9')) s++;
    size_t e = s; while (e < (size_t)n && d[e] != 0) e++;
    if (e >= (size_t)n) return nullptr;
    std::string unityVer(reinterpret_cast<const char*>(d + s), e - s);
    int32_t target = -1;
    if (e + 5 <= (size_t)n) { memcpy(&target, d + e + 1, 4); if (bigEndian) target = (int32_t)be32(d + e + 1); }
    std::string out = std::to_string(version) + "|" + unityVer + "|" + std::to_string(target);
    return env->NewStringUTF(out.c_str());
}

// Esqueleto para conversión de texturas (DXT/BC -> RGBA -> ASTC 6x6). Integrar astcenc aquí.
extern "C" JNIEXPORT jint JNICALL
Java_com_example_unityport_core_NativeProbe_convertTextureToAstc(JNIEnv*, jobject, jstring, jstring, jint, jint) {
    return -1; // TODO: decodificar BCn -> RGBA8, astcenc_compress_image (bloque 6x6 o 8x8 según calidad)
}
