package com.example.unityport.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Editor mínimo de AndroidManifest.xml binario (AXML). Conserva la tabla de recursos y las referencias del
 * original, y permite cambiar el package, renombrar autoridades/permisos, fijar la etiqueta y reemplazar
 * la actividad de arranque. Se usa para convertir el APK de un motor (por ejemplo Ren'Py) en el APK de un juego.
 */
public final class AxmlEditor {
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private static final int T_STRING = 0x03, T_BOOL = 0x12;

    static final class Attr { int ns, name, raw, type, data; }
    static final class Node {
        int type, line, comment = -1;
        int ns = -1, name = -1;          // elementos
        int prefix = -1, uri = -1;       // espacios de nombres
        List<Attr> attrs = new ArrayList<>();
    }

    private boolean utf8;
    private final List<String> strings = new ArrayList<>();
    private int[] resIds = new int[0];
    private final List<Node> nodes = new ArrayList<>();

    private AxmlEditor() { }

    // ---------------------------------------------------------------- lectura
    private static int u16(byte[] d, int o) { return (d[o] & 255) | ((d[o + 1] & 255) << 8); }
    private static int u32(byte[] d, int o) { return u16(d, o) | (u16(d, o + 2) << 16); }

    public static AxmlEditor parse(byte[] d) {
        if (u16(d, 0) != 0x0003) throw new IllegalArgumentException("No es un AXML");
        AxmlEditor ed = new AxmlEditor();
        int p = u16(d, 2);
        int end = Math.min(d.length, u32(d, 4));
        while (p < end) {
            int type = u16(d, p), size = u32(d, p + 4);
            switch (type) {
                case 0x0001: ed.readPool(d, p); break;
                case 0x0180: {
                    int n = (size - 8) / 4;
                    ed.resIds = new int[n];
                    for (int i = 0; i < n; i++) ed.resIds[i] = u32(d, p + 8 + 4 * i);
                    break;
                }
                case 0x0100: case 0x0101: {
                    Node n = new Node();
                    n.type = type; n.line = u32(d, p + 8); n.comment = u32(d, p + 12);
                    n.prefix = u32(d, p + 16); n.uri = u32(d, p + 20);
                    ed.nodes.add(n); break;
                }
                case 0x0102: {
                    Node n = new Node();
                    n.type = type; n.line = u32(d, p + 8); n.comment = u32(d, p + 12);
                    n.ns = u32(d, p + 16); n.name = u32(d, p + 20);
                    int attrStart = u16(d, p + 24), attrSize = u16(d, p + 26), count = u16(d, p + 28);
                    if (attrSize != 20) throw new IllegalArgumentException("attrSize " + attrSize);
                    for (int i = 0; i < count; i++) {
                        int a = p + 16 + attrStart + i * 20;
                        Attr at = new Attr();
                        at.ns = u32(d, a); at.name = u32(d, a + 4); at.raw = u32(d, a + 8);
                        at.type = d[a + 15] & 255; at.data = u32(d, a + 16);
                        n.attrs.add(at);
                    }
                    ed.nodes.add(n); break;
                }
                case 0x0103: {
                    Node n = new Node();
                    n.type = type; n.line = u32(d, p + 8); n.comment = u32(d, p + 12);
                    n.ns = u32(d, p + 16); n.name = u32(d, p + 20);
                    ed.nodes.add(n); break;
                }
                default: throw new IllegalArgumentException("Chunk no soportado 0x" + Integer.toHexString(type));
            }
            p += size;
        }
        return ed;
    }

    private void readPool(byte[] d, int p) {
        int count = u32(d, p + 8), styles = u32(d, p + 12), flags = u32(d, p + 16), start = u32(d, p + 20);
        if (styles != 0) throw new IllegalArgumentException("Estilos en el pool no soportados");
        utf8 = (flags & 0x100) != 0;
        for (int i = 0; i < count; i++) {
            int o = p + start + u32(d, p + 28 + 4 * i);
            if (utf8) {
                int l = d[o++] & 255; if ((l & 0x80) != 0) o++;
                int b = d[o++] & 255; if ((b & 0x80) != 0) { b = ((b & 0x7f) << 8) | (d[o++] & 255); }
                strings.add(new String(d, o, b, StandardCharsets.UTF_8));
            } else {
                int l = u16(d, o); o += 2;
                if ((l & 0x8000) != 0) { l = ((l & 0x7fff) << 16) | u16(d, o); o += 2; }
                strings.add(new String(d, o, l * 2, StandardCharsets.UTF_16LE));
            }
        }
    }

    // ---------------------------------------------------------------- escritura
    private static final class W {
        final ByteArrayOutputStream o = new ByteArrayOutputStream();
        void u8(int v) { o.write(v & 255); }
        void u16(int v) { u8(v); u8(v >> 8); }
        void u32(int v) { u16(v & 0xFFFF); u16(v >>> 16); }
        void bytes(byte[] b) { o.write(b, 0, b.length); }
        int size() { return o.size(); }
    }

    public byte[] toBytes() {
        W data = new W();
        int[] offs = new int[strings.size()];
        for (int i = 0; i < strings.size(); i++) {
            offs[i] = data.size();
            String s = strings.get(i);
            if (utf8) {
                byte[] b = s.getBytes(StandardCharsets.UTF_8);
                writeLen8(data, s.length()); writeLen8(data, b.length);
                data.bytes(b); data.u8(0);
            } else {
                if (s.length() > 0x7fff) {
                    data.u16(0x8000 | (s.length() >>> 16)); data.u16(s.length() & 0xFFFF);
                } else data.u16(s.length());
                data.bytes(s.getBytes(StandardCharsets.UTF_16LE)); data.u16(0);
            }
        }
        int stringsStart = 28 + 4 * strings.size();
        int raw = stringsStart + data.size();
        int pad = (4 - raw % 4) % 4;
        W pool = new W();
        pool.u16(0x0001); pool.u16(28); pool.u32(raw + pad); pool.u32(strings.size()); pool.u32(0);
        pool.u32(utf8 ? 0x100 : 0); pool.u32(stringsStart); pool.u32(0);
        for (int off : offs) pool.u32(off);
        pool.bytes(data.o.toByteArray());
        for (int i = 0; i < pad; i++) pool.u8(0);

        W map = new W();
        map.u16(0x0180); map.u16(8); map.u32(8 + 4 * resIds.length);
        for (int id : resIds) map.u32(id);

        W body = new W();
        for (Node n : nodes) {
            switch (n.type) {
                case 0x0100: case 0x0101:
                    body.u16(n.type); body.u16(16); body.u32(24); body.u32(n.line); body.u32(n.comment);
                    body.u32(n.prefix); body.u32(n.uri); break;
                case 0x0102:
                    body.u16(0x0102); body.u16(16); body.u32(36 + 20 * n.attrs.size()); body.u32(n.line); body.u32(n.comment);
                    body.u32(n.ns); body.u32(n.name);
                    body.u16(20); body.u16(20); body.u16(n.attrs.size()); body.u16(0); body.u16(0); body.u16(0);
                    for (Attr a : n.attrs) {
                        body.u32(a.ns); body.u32(a.name); body.u32(a.raw);
                        body.u16(8); body.u8(0); body.u8(a.type); body.u32(a.data);
                    }
                    break;
                default:
                    body.u16(0x0103); body.u16(16); body.u32(24); body.u32(n.line); body.u32(n.comment);
                    body.u32(n.ns); body.u32(n.name);
            }
        }
        W out = new W();
        out.u16(0x0003); out.u16(8); out.u32(8 + pool.size() + map.size() + body.size());
        out.bytes(pool.o.toByteArray()); out.bytes(map.o.toByteArray()); out.bytes(body.o.toByteArray());
        return out.o.toByteArray();
    }

    private static void writeLen8(W w, int len) {
        if (len > 0x7f) { w.u8(0x80 | (len >> 8)); w.u8(len & 255); } else w.u8(len);
    }

    // ---------------------------------------------------------------- utilidades
    public String str(int i) { return i < 0 ? null : strings.get(i); }

    private int addString(String s) {
        int i = strings.indexOf(s);
        if (i >= 0 && i >= resIds.length) return i;       // no reutilizar nombres con resource id
        strings.add(s);
        return strings.size() - 1;
    }

    private int androidUri() {
        for (Node n : nodes) if (n.type == 0x0100 && ANDROID_NS.equals(str(n.uri))) return n.uri;
        throw new IllegalStateException("Sin espacio de nombres android");
    }

    /** Índice del nombre de atributo android:<name> (los que tienen resource id están al inicio del pool), o -1. */
    private int attrNameOrNull(String name, int resId) {
        for (int i = 0; i < resIds.length; i++) if (resIds[i] == resId && name.equals(strings.get(i))) return i;
        return -1;
    }

    private Attr find(Node el, String name, boolean android) {
        for (Attr a : el.attrs) {
            if (!name.equals(str(a.name))) continue;
            if (android == (a.ns != -1)) return a;
        }
        return null;
    }

    private String attrString(Node el, String name, boolean android) {
        Attr a = find(el, name, android);
        return a == null || a.type != T_STRING ? null : str(a.raw);
    }

    private void setString(Attr a, String value) {
        int i = addString(value);
        a.raw = i; a.type = T_STRING; a.data = i;
    }

    private List<Integer> elements(String name) {
        List<Integer> r = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++)
            if (nodes.get(i).type == 0x0102 && name.equals(str(nodes.get(i).name))) r.add(i);
        return r;
    }

    private int endOf(int start) {
        int depth = 0;
        for (int i = start; i < nodes.size(); i++) {
            int t = nodes.get(i).type;
            if (t == 0x0102) depth++; else if (t == 0x0103 && --depth == 0) return i;
        }
        throw new IllegalStateException("Elemento sin cerrar");
    }

    // ---------------------------------------------------------------- ediciones
    public String getPackage() {
        return attrString(nodes.get(elements("manifest").get(0)), "package", false);
    }

    public void setPackage(String pkg) {
        Node m = nodes.get(elements("manifest").get(0));
        setString(find(m, "package", false), pkg);
    }

    /** Nombres de clase (activity, service, receiver, provider...) que NO se deben renombrar. */
    private Set<String> classNames() {
        Set<String> keep = new HashSet<>();
        for (String el : new String[]{"application", "activity", "activity-alias", "service", "receiver", "provider"})
            for (int i : elements(el)) {
                String n = attrString(nodes.get(i), "name", true);
                if (n != null) keep.add(n);
            }
        return keep;
    }

    /** Autoridades, permisos y acciones propias: oldPkg(.x) pasa a newPkg(.x). Las clases se conservan. */
    public int renamePackageStrings(String oldPkg, String newPkg) {
        Set<String> keep = classNames();
        int n = 0;
        for (int i = 0; i < strings.size(); i++) {
            String s = strings.get(i);
            if (keep.contains(s)) continue;
            if (s.equals(oldPkg) || s.startsWith(oldPkg + ".")) {
                strings.set(i, newPkg + s.substring(oldPkg.length()));
                n++;
            }
        }
        return n;
    }

    public void setApplicationLabel(String label) {
        Node app = nodes.get(elements("application").get(0));
        Attr a = find(app, "label", true);
        if (a == null) {
            int n = attrNameOrNull("label", 0x01010001);
            if (n < 0) return; // el manifiesto no declara android:label: se deja como está
            a = new Attr(); a.ns = androidUri(); a.name = n;
            app.attrs.add(a);
        }
        setString(a, label);
    }

    /** Recurso de icono de <application> (-1 si no hay). */
    public int getApplicationIconId() {
        Node app = nodes.get(elements("application").get(0));
        Attr a = find(app, "icon", true);
        return a == null || a.type != 0x01 ? -1 : a.data;
    }

    /** Fija android:icon al recurso dado y quita android:roundIcon. false si el manifiesto no declara el atributo. */
    public boolean setApplicationIcon(int resId) {
        Node app = nodes.get(elements("application").get(0));
        Attr a = find(app, "icon", true);
        if (a == null) {
            int n = attrNameOrNull("icon", 0x01010002);
            if (n < 0) n = ensureAttrName("icon", 0x01010002);
            a = new Attr(); a.ns = androidUri(); a.name = n;
            app.attrs.add(a);
        }
        a.raw = -1; a.type = 0x01; a.data = resId;
        removeRoundIcon();
        removeActivityIcons();
        return true;
    }

    /** Asegura que el nombre de atributo con su resource id exista en el pool (amplía resIds si hace falta). */
    private int ensureAttrName(String name, int resId) {
        int idx = attrNameOrNull(name, resId);
        if (idx >= 0) return idx;
        strings.add(name);
        int newIdx = strings.size() - 1;
        int[] newArr = new int[resIds.length + 1];
        System.arraycopy(resIds, 0, newArr, 0, resIds.length);
        newArr[resIds.length] = resId;
        resIds = newArr;
        return newIdx;
    }

    /** Quita android:icon/roundIcon de actividades: usan el icono de la aplicación. */
    public void removeActivityIcons() {
        for (String el : new String[]{"activity", "activity-alias"}) {
            for (int i : elements(el)) {
                Node n = nodes.get(i);
                java.util.Iterator<Attr> it = n.attrs.iterator();
                while (it.hasNext()) {
                    Attr a = it.next();
                    if (a.ns == -1) continue;
                    String name = str(a.name);
                    if ("icon".equals(name) || "roundIcon".equals(name)) it.remove();
                }
            }
        }
    }

    /** Quita android:roundIcon de <application>. */
    public void removeRoundIcon() {
        Node app = nodes.get(elements("application").get(0));
        java.util.Iterator<Attr> it = app.attrs.iterator();
        while (it.hasNext()) {
            Attr a = it.next();
            if (a.ns != -1 && "roundIcon".equals(str(a.name))) it.remove();
        }
    }

    /** Quita android:icon y android:roundIcon de <application> y de las actividades. */
    public void removeApplicationIcon() {
        Node app = nodes.get(elements("application").get(0));
        java.util.Iterator<Attr> it = app.attrs.iterator();
        while (it.hasNext()) {
            Attr a = it.next();
            if (a.ns == -1) continue;
            String name = str(a.name);
            if ("icon".equals(name) || "roundIcon".equals(name)) it.remove();
        }
        removeActivityIcons();
    }

    /** Cambia la etiqueta de la actividad que tiene el intent-filter LAUNCHER (título en "recientes"). */
    public void setLauncherLabel(String label) {
        for (int start : elements("activity")) {
            int end = endOf(start);
            boolean launcher = false;
            for (int k = start; k <= end; k++) {
                Node c = nodes.get(k);
                if (c.type == 0x0102 && "category".equals(str(c.name))) {
                    String v = attrString(c, "name", true);
                    if (v != null && v.endsWith("LAUNCHER")) launcher = true;
                }
            }
            if (!launcher) continue;
            Node act = nodes.get(start);
            Attr a = find(act, "label", true);
            if (a == null) {
                int n = attrNameOrNull("label", 0x01010001);
                if (n < 0) return;
                a = new Attr(); a.ns = androidUri(); a.name = n;
                act.attrs.add(a);
            }
            setString(a, label);
            return;
        }
    }

    /** ¿El android:name declarado (absoluto o relativo al paquete) corresponde a la clase full? */
    private static boolean sameClass(String declared, String pkg, String full) {
        if (declared == null) return false;
        if (declared.equals(full)) return true;
        if (declared.startsWith(".")) return full.endsWith(declared);
        if (declared.indexOf('.') < 0) return full.equals(pkg + "." + declared) || full.endsWith("." + declared);
        return false;
    }

    /** Quita de la actividad dada los intent-filter que contengan una categoría LAUNCHER. */
    public int removeLauncherFilters(String activityClass) {
        int removed = 0;
        List<Integer> acts = elements("activity");
        for (int a = acts.size() - 1; a >= 0; a--) {
            int start = acts.get(a);
            if (!sameClass(attrString(nodes.get(start), "name", true), getPackage(), activityClass)) continue;
            int end = endOf(start);
            for (int i = end - 1; i > start; i--) {
                Node n = nodes.get(i);
                if (n.type != 0x0102 || !"intent-filter".equals(str(n.name))) continue;
                int fEnd = endOf(i);
                boolean launcher = false;
                for (int k = i; k <= fEnd; k++) {
                    Node c = nodes.get(k);
                    if (c.type == 0x0102 && "category".equals(str(c.name))) {
                        String v = attrString(c, "name", true);
                        if (v != null && v.endsWith("LAUNCHER")) launcher = true;
                    }
                }
                if (launcher) { for (int k = fEnd; k >= i; k--) nodes.remove(k); removed++; }
            }
        }
        return removed;
    }

    private Node element(String name, int lineBase) {
        Node n = new Node();
        n.type = 0x0102; n.line = lineBase; n.ns = -1; n.name = addString(name);
        return n;
    }
    private Node endOfElement(Node start) {
        Node e = new Node();
        e.type = 0x0103; e.line = start.line; e.ns = -1; e.name = start.name;
        return e;
    }
    private Attr stringAttr(int nameIdx, String value) {
        Attr a = new Attr(); a.ns = androidUri(); a.name = nameIdx;
        setString(a, value); return a;
    }
    private Attr boolAttr(int nameIdx, boolean value) {
        Attr a = new Attr(); a.ns = androidUri(); a.name = nameIdx;
        a.raw = -1; a.type = T_BOOL; a.data = value ? -1 : 0; return a;
    }

    private Node copyNode(Node n) {
        Node c = new Node();
        c.type = n.type; c.line = n.line; c.comment = n.comment; c.ns = n.ns; c.name = n.name;
        c.prefix = n.prefix; c.uri = n.uri;
        for (Attr a : n.attrs) {
            Attr b = new Attr();
            b.ns = a.ns; b.name = a.name; b.raw = a.raw; b.type = a.type; b.data = a.data;
            c.attrs.add(b);
        }
        return c;
    }

    /**
     * Duplica la actividad srcClass (mismos atributos: proceso, orientación, cambios de configuración,
     * metadatos) con la clase newClass, sin intent-filter y sin exportar. Devuelve false si no existe.
     * Se usa para envolver la actividad del motor mkxp-z y añadirle el HUD de rendimiento.
     */
    public boolean duplicateActivity(String srcClass, String newClass) {
        String pkg = getPackage();
        for (int start : elements("activity")) {
            Node src = nodes.get(start);
            if (!sameClass(attrString(src, "name", true), pkg, srcClass)) continue;
            Attr srcName = find(src, "name", true);
            if (srcName == null) return false;
            int end = endOf(start);
            // Copia profunda del bloque <activity>...</activity>, sin sus <intent-filter>.
            List<Node> copy = new ArrayList<>();
            for (int i = start; i <= end; i++) {
                Node n = nodes.get(i);
                if (n.type == 0x0102 && "intent-filter".equals(str(n.name))) {
                    int depth = 0;
                    while (i <= end) {
                        Node c = nodes.get(i);
                        if (c.type == 0x0102) depth++; else if (c.type == 0x0103 && --depth == 0) break;
                        i++;
                    }
                    continue;
                }
                copy.add(copyNode(n));
            }
            if (copy.isEmpty()) return false;
            Node act = copy.get(0);
            Attr nm = find(act, "name", true);
            if (nm == null) return false;
            setString(nm, newClass);
            Attr ex = find(act, "exported", true);
            if (ex != null) { ex.raw = -1; ex.type = T_BOOL; ex.data = 0; }
            nodes.addAll(end + 1, copy);
            return true;
        }
        return false;
    }

    /**
     * Añade, al principio de <application>, una actividad exportada con MAIN/LAUNCHER.
     * Si el manifiesto original no declara android:exported (targetSdk antiguo), se omite ese atributo.
     */
    public void addLauncherActivity(String className, String label) {
        int app = elements("application").get(0);
        int line = nodes.get(app).line;
        int nameId = attrNameOrNull("name", 0x01010003);
        if (nameId < 0) throw new IllegalStateException("El manifiesto no declara android:name");
        int labelId = attrNameOrNull("label", 0x01010001);
        int exportedId = attrNameOrNull("exported", 0x01010010);
        Node act = element("activity", line);
        if (labelId >= 0) act.attrs.add(stringAttr(labelId, label));
        act.attrs.add(stringAttr(nameId, className));
        if (exportedId >= 0) act.attrs.add(boolAttr(exportedId, true));
        Node filter = element("intent-filter", line);
        Node action = element("action", line);
        action.attrs.add(stringAttr(nameId, "android.intent.action.MAIN"));
        Node cat = element("category", line);
        cat.attrs.add(stringAttr(nameId, "android.intent.category.LAUNCHER"));
        List<Node> block = new ArrayList<>();
        block.add(act); block.add(filter); block.add(action); block.add(endOfElement(action));
        block.add(cat); block.add(endOfElement(cat)); block.add(endOfElement(filter)); block.add(endOfElement(act));
        nodes.addAll(app + 1, block);
    }
}
