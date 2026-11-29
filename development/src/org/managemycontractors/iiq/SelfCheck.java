package org.managemycontractors.iiq;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;

/**
 * Checks, inside the running IdentityIQ, that every IdentityIQ class, method and field this plugin's
 * compiled code refers to really exists with the same signature. Results are shown to the user as a
 * settings problem, so an incompatible IdentityIQ version is reported clearly instead of failing later.
 */
final class SelfCheck {
    private static volatile List<String> cached;

    private SelfCheck() {}

    static List<String> problems(Class<?> anchor, String... classNames) {
        List<String> c = cached;
        if (c != null) return c;
        List<String> out = new ArrayList<>();
        try {
            ClassLoader cl = anchor.getClassLoader();
            Set<String> own = new HashSet<>();
            for (String n : classNames) own.add(n.replace('.', '/'));
            Set<String> refs = new TreeSet<>();
            for (String n : classNames) {
                byte[] bytes = read(cl, n.replace('.', '/') + ".class");
                if (bytes != null) refs.addAll(references(bytes, own));
            }
            for (String r : refs) {
                String p = check(r, cl);
                if (p != null) out.add("IdentityIQ API mismatch: " + p);
            }
        } catch (Throwable t) {
            out.add("The plugin self-check could not run: " + t);
        }
        cached = Collections.unmodifiableList(out);
        return cached;
    }

    private static byte[] read(ClassLoader cl, String path) throws Exception {
        try (InputStream in = cl.getResourceAsStream(path)) {
            if (in == null) return null;
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int k;
            while ((k = in.read(buf)) > 0) bo.write(buf, 0, k);
            return bo.toByteArray();
        }
    }

    private static boolean wanted(String owner, Set<String> own) {
        return owner.startsWith("sailpoint/") || owner.startsWith("javax/ws/rs/") || own.contains(owner);
    }

    private static Set<String> references(byte[] b, Set<String> own) throws Exception {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(b));
        in.readInt(); in.readUnsignedShort(); in.readUnsignedShort();
        int n = in.readUnsignedShort();
        Object[] pool = new Object[n];
        int[][] refs = new int[n][];
        for (int i = 1; i < n; i++) {
            int tag = in.readUnsignedByte();
            switch (tag) {
                case 1: pool[i] = in.readUTF(); break;
                case 3: case 4: in.readInt(); break;
                case 5: case 6: in.readLong(); i++; break;
                case 7: refs[i] = new int[]{7, in.readUnsignedShort()}; break;
                case 8: case 16: case 19: case 20: in.readUnsignedShort(); break;
                case 9: case 10: case 11: case 12: refs[i] = new int[]{tag, in.readUnsignedShort(), in.readUnsignedShort()}; break;
                case 15: in.readUnsignedByte(); in.readUnsignedShort(); break;
                case 17: case 18: in.readUnsignedShort(); in.readUnsignedShort(); break;
                default: throw new IllegalStateException("unknown constant pool tag " + tag);
            }
        }
        Set<String> out = new TreeSet<>();
        for (int i = 1; i < n; i++) {
            if (refs[i] == null) continue;
            if (refs[i][0] == 7) {
                String name = (String) pool[refs[i][1]];
                if (wanted(name, own) && !own.contains(name)) out.add("C " + name);
            } else if (refs[i][0] == 9 || refs[i][0] == 10 || refs[i][0] == 11) {
                String owner = (String) pool[refs[refs[i][1]][1]];
                if (!wanted(owner, own)) continue;
                int[] nt = refs[refs[i][2]];
                out.add((refs[i][0] == 9 ? "F " : "M ") + owner + " " + pool[nt[1]] + " " + pool[nt[2]]);
            }
        }
        return out;
    }

    private static String check(String ref, ClassLoader cl) {
        String[] p = ref.split(" ");
        String owner = p[1].replace('/', '.');
        Class<?> c;
        try { c = Class.forName(owner, false, cl); } catch (Throwable t) { return "class " + owner + " not found"; }
        if (p[0].equals("C")) return null;
        String name = p[2], desc = p[3];
        try {
            List<Class<?>> todo = new ArrayList<>();
            todo.add(c);
            for (int i = 0; i < todo.size(); i++) {
                Class<?> k = todo.get(i);
                if (p[0].equals("F")) {
                    for (Field f : k.getDeclaredFields()) if (f.getName().equals(name) && d(f.getType()).equals(desc)) return null;
                } else if (name.equals("<init>")) {
                    if (k == c) for (Constructor<?> m : k.getDeclaredConstructors()) if (desc.equals(d(m.getParameterTypes(), void.class))) return null;
                } else {
                    for (Method m : k.getDeclaredMethods()) if (m.getName().equals(name) && desc.equals(d(m.getParameterTypes(), m.getReturnType()))) return null;
                }
                if (k.getSuperclass() != null && !todo.contains(k.getSuperclass())) todo.add(k.getSuperclass());
                for (Class<?> x : k.getInterfaces()) if (!todo.contains(x)) todo.add(x);
            }
        } catch (Throwable t) {
            return owner + "." + name + " could not be inspected (" + t + ")";
        }
        return owner.substring(owner.lastIndexOf('.') + 1) + "." + name + " " + readable(desc) + " not found";
    }

    private static String readable(String desc) {
        return desc.replace("Ljava/lang/", "").replace("Ljava/util/", "").replaceAll("Lsailpoint/[a-z/]+/", "").replace(";", ",").replace(",)", ")");
    }

    private static String d(Class<?>[] params, Class<?> ret) {
        StringBuilder s = new StringBuilder("(");
        for (Class<?> x : params) s.append(d(x));
        return s.append(')').append(d(ret)).toString();
    }

    private static String d(Class<?> t) {
        if (t.isArray()) return t.getName().replace('.', '/');
        if (t == void.class) return "V";
        if (t == boolean.class) return "Z";
        if (t == byte.class) return "B";
        if (t == char.class) return "C";
        if (t == short.class) return "S";
        if (t == int.class) return "I";
        if (t == long.class) return "J";
        if (t == float.class) return "F";
        if (t == double.class) return "D";
        return "L" + t.getName().replace('.', '/') + ";";
    }
}
