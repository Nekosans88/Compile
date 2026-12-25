package com.example.unityport.core;

import java.nio.charset.StandardCharsets;

/** Cambia el nombre de paquete guardado dentro de resources.arsc (mismo tamaño de archivo). */
public final class ArscPatcher {
    private ArscPatcher() { }

    private static int u16(byte[] d, int o) { return (d[o] & 255) | ((d[o + 1] & 255) << 8); }
    private static int u32(byte[] d, int o) { return u16(d, o) | (u16(d, o + 2) << 16); }

    /** Devuelve cuántos paquetes se renombraron. */
    public static int renamePackage(byte[] arsc, String oldName, String newName) {
        if (newName.length() > 127) throw new IllegalArgumentException("Nombre de paquete demasiado largo");
        if (u16(arsc, 0) != 0x0002) throw new IllegalArgumentException("No es un resources.arsc");
        int p = u16(arsc, 2), end = Math.min(arsc.length, u32(arsc, 4)), changed = 0;
        while (p + 8 <= end) {
            int type = u16(arsc, p), size = u32(arsc, p + 4);
            if (size <= 0) break;
            if (type == 0x0200) {
                int nameAt = p + 12;
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 128; i++) {
                    int c = u16(arsc, nameAt + 2 * i);
                    if (c == 0) break;
                    sb.append((char) c);
                }
                if (sb.toString().equals(oldName)) {
                    byte[] nb = newName.getBytes(StandardCharsets.UTF_16LE);
                    for (int i = 0; i < 256; i++) arsc[nameAt + i] = i < nb.length ? nb[i] : 0;
                    changed++;
                }
            }
            p += size;
        }
        return changed;
    }
}
