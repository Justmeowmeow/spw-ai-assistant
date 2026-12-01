import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 校验 `.spmod` 字节码与 SPW 宿主 Compose ABI 及精简 JRE 模块的兼容性。
 * 用法：java scripts/VerifyComposeAbi.java <spmod路径> <SPW宿主归档路径>
 */
public class VerifyComposeAbi {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("Usage: java scripts/VerifyComposeAbi.java <spmod-path> <spw-host-archive-path>");
            System.exit(2);
        }

        Path spmod = Path.of(args[0]);
        Path spwHostArchive = Path.of(args[1]);

        Map<String, Set<String>> spwMethods = new HashMap<>();
        try (ZipFile zf = new ZipFile(spwHostArchive.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || !name.startsWith("androidx/compose/")) continue;
                ClassModel cm = ClassFile.of().parse(zf.getInputStream(entry).readAllBytes());
                String owner = cm.thisClass().asInternalName();
                Set<String> methods = spwMethods.computeIfAbsent(owner, k -> new HashSet<>());
                for (MethodModel mm : cm.methods()) {
                    methods.add(mm.methodName().stringValue() + mm.methodType().stringValue());
                }
            }
        }

        if (spwMethods.isEmpty()) {
            System.err.println("ERROR: No androidx/compose classes found in " + spwHostArchive);
            System.exit(2);
        }

        int missing = 0;
        int forbidden = 0;

        try (ZipFile zf = new ZipFile(spmod.toFile())) {
            Enumeration<? extends ZipEntry> entries = zf.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class") || !name.startsWith("classes/com/spw/ai/assistant/")) continue;
                ClassModel cm = ClassFile.of().parse(zf.getInputStream(entry).readAllBytes());
                String caller = cm.thisClass().asInternalName();

                for (MethodModel mm : cm.methods()) {
                    if (mm.code().isEmpty()) continue;
                    for (CodeElement ce : mm.code().get()) {
                        if (!(ce instanceof InvokeInstruction ii)) continue;
                        String owner = ii.owner().asInternalName();

                        if (owner.startsWith("com/sun/net/httpserver/")) {
                            System.out.println("FORBIDDEN JRE API (not in SPW jlink): " + owner + " (called from " + caller + ")");
                            forbidden++;
                            continue;
                        }

                        if (!owner.startsWith("androidx/compose/")) continue;
                        String sig = ii.name().stringValue() + ii.type().stringValue();
                        Set<String> hostSet = spwMethods.get(owner);
                        if (hostSet == null) {
                            System.out.println("MISSING CLASS: " + owner + " (called from " + caller + ")");
                            missing++;
                        } else if (!hostSet.contains(sig)) {
                            if (!sig.startsWith("toString(") && !sig.startsWith("equals(") && !sig.startsWith("hashCode(")) {
                                System.out.println("MISSING METHOD: " + owner + "." + sig + " (called from " + caller + ")");
                                missing++;
                            }
                        }
                    }
                }
            }
        }

        System.out.println("INDEXED HOST COMPOSE CLASSES: " + spwMethods.size());
        System.out.println("TOTAL FORBIDDEN JRE CALLS: " + forbidden);
        System.out.println("TOTAL MISSING: " + missing);

        if (missing > 0 || forbidden > 0) {
            System.exit(1);
        }
    }
}
