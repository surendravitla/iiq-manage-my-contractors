import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/**
 * Checks that every IdentityIQ / JAX-RS class, method and field a plugin uses exists in your
 * IdentityIQ installation, before you install the plugin. Nothing is changed or started.
 *
 * Usage (JDK 11 or later):
 *   java VerifyIiq.java <plugin ZIP or JAR> <path to identityiq/WEB-INF/lib>
 *
 * Exit code 0 = everything found. Exit code 1 = something is missing (listed).
 */
public class VerifyIiq {
    static final String[] PREFIXES = { "sailpoint/", "javax/ws/rs/" };

    public static void main(String[] args) throws Exception {
        if (args.length != 2) {
            System.out.println("Usage: java VerifyIiq.java <plugin.zip|plugin.jar> <identityiq/WEB-INF/lib>");
            System.exit(2);
        }
        Map<String, byte[]> classes = pluginClasses(Paths.get(args[0]));
        if (classes.isEmpty()) { System.out.println("No plugin classes found in " + args[0]); System.exit(2); }
        List<URL> urls = new ArrayList<>();
        File[] jars = new File(args[1]).listFiles((d, n) -> n.endsWith(".jar"));
        if (jars == null || jars.length == 0) { System.out.println("No JAR files in " + args[1]); System.exit(2); }
        for (File f : jars) urls.add(f.toURI().toURL());
        // Plugin classes are loaded too, so inherited calls (e.g. getSettingString) are checked in their IdentityIQ base class.
        Path tmp = Files.createTempDirectory("verifyiiq");
        Set<String> own = new HashSet<>();
        for (Map.Entry<String, byte[]> e : classes.entrySet()) {
            Path f = tmp.resolve(e.getKey());
            Files.createDirectories(f.getParent());
            Files.write(f, e.getValue());
            own.add(e.getKey().substring(0, e.getKey().length() - 6));
        }
        urls.add(0, tmp.toUri().toURL());
        URLClassLoader iiq = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getSystemClassLoader());
        ownClasses = own;

        Set<String> refs = new TreeSet<>();
        for (byte[] b : classes.values()) refs.addAll(references(b));
        int ok = 0;
        List<String> missing = new ArrayList<>();
        for (String ref : refs) {
            String problem = check(ref, iiq);
            if (problem == null) ok++; else missing.add(problem);
        }
        System.out.println("Checked " + refs.size() + " IdentityIQ references from " + classes.size() + " plugin classes against " + jars.length + " JARs.");
        if (missing.isEmpty()) {
            System.out.println("OK: everything the plugin uses exists in this IdentityIQ installation.");
            System.exit(0);
        }
        System.out.println("MISSING (" + missing.size() + "):");
        for (String m : missing) System.out.println("  - " + m);
        System.exit(1);
    }

    /** Reads classes from a plugin JAR, or from lib/*.jar inside a plugin ZIP. */
    static Map<String, byte[]> pluginClasses(Path p) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream z = new ZipInputStream(Files.newInputStream(p))) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                byte[] data = z.readAllBytes();
                if (e.getName().endsWith(".class")) out.put(e.getName(), data);
                else if (e.getName().endsWith(".jar")) {
                    try (ZipInputStream inner = new ZipInputStream(new ByteArrayInputStream(data))) {
                        ZipEntry ie;
                        while ((ie = inner.getNextEntry()) != null) if (ie.getName().endsWith(".class")) out.put(ie.getName(), inner.readAllBytes());
                    }
                }
            }
        }
        return out;
    }

    static Set<String> ownClasses = new HashSet<>();

    static boolean wanted(String owner) {
        for (String p : PREFIXES) if (owner.startsWith(p)) return true;
        return ownClasses.contains(owner) && !owner.contains("$");
    }

    /** Parses the class constant pool. Returns entries like "C owner", "M owner name desc", "F owner name desc". */
    static Set<String> references(byte[] b) throws IOException {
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
                case 9: case 10: case 11: refs[i] = new int[]{tag, in.readUnsignedShort(), in.readUnsignedShort()}; break;
                case 12: refs[i] = new int[]{12, in.readUnsignedShort(), in.readUnsignedShort()}; break;
                case 15: in.readUnsignedByte(); in.readUnsignedShort(); break;
                case 17: case 18: in.readUnsignedShort(); in.readUnsignedShort(); break;
                default: throw new IOException("Unknown constant pool tag " + tag);
            }
        }
        Set<String> out = new TreeSet<>();
        for (int i = 1; i < n; i++) {
            if (refs[i] == null) continue;
            if (refs[i][0] == 7) {
                String name = (String) pool[refs[i][1]];
                if (wanted(name) && !ownClasses.contains(name)) out.add("C " + name);
            } else if (refs[i][0] == 9 || refs[i][0] == 10 || refs[i][0] == 11) {
                String owner = (String) pool[refs[refs[i][1]][1]];
                if (!wanted(owner)) continue;
                int[] nt = refs[refs[i][2]];
                out.add((refs[i][0] == 9 ? "F " : "M ") + owner + " " + pool[nt[1]] + " " + pool[nt[2]]);
            }
        }
        return out;
    }

    static String check(String ref, ClassLoader cl) {
        String[] p = ref.split(" ");
        String owner = p[1].replace('/', '.');
        Class<?> c;
        try { c = Class.forName(owner, false, cl); }
        catch (Throwable t) { return "class " + owner; }
        if (p[0].equals("C")) return null;
        String name = p[2], desc = p[3];
        try {
            for (Class<?> k : hierarchy(c)) {
                if (p[0].equals("F")) {
                    for (Field f : k.getDeclaredFields()) if (f.getName().equals(name) && descriptor(f.getType()).equals(desc)) return null;
                } else if (name.equals("<init>")) {
                    if (k != c) continue;
                    for (Constructor<?> m : k.getDeclaredConstructors()) if (desc.equals(descriptor(m.getParameterTypes(), void.class))) return null;
                } else {
                    for (Method m : k.getDeclaredMethods()) if (m.getName().equals(name) && desc.equals(descriptor(m.getParameterTypes(), m.getReturnType()))) return null;
                }
            }
        } catch (Throwable t) {
            return owner + "." + name + desc + " (could not inspect: " + t + ")";
        }
        return (p[0].equals("F") ? "field " : "method ") + owner + "." + name + desc;
    }

    static List<Class<?>> hierarchy(Class<?> c) {
        List<Class<?>> out = new ArrayList<>();
        Deque<Class<?>> todo = new ArrayDeque<>();
        todo.add(c);
        while (!todo.isEmpty()) {
            Class<?> k = todo.poll();
            if (out.contains(k)) continue;
            out.add(k);
            if (k.getSuperclass() != null) todo.add(k.getSuperclass());
            todo.addAll(Arrays.asList(k.getInterfaces()));
        }
        return out;
    }

    static String descriptor(Class<?>[] params, Class<?> ret) {
        StringBuilder s = new StringBuilder("(");
        for (Class<?> p : params) s.append(descriptor(p));
        return s.append(')').append(descriptor(ret)).toString();
    }

    static String descriptor(Class<?> t) {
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
