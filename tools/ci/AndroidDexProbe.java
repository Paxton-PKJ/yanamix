// Experiment only. Compare class content independently of the multidex partition
// and binary layout. Never load or execute code from the APK.
import com.android.tools.smali.baksmali.Adaptors.ClassDefinition;
import com.android.tools.smali.baksmali.BaksmaliOptions;
import com.android.tools.smali.baksmali.formatter.BaksmaliWriter;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

class AndroidDexProbe {
    static String digest(ClassDef cls, boolean debug) throws Exception {
        var opts = new BaksmaliOptions();
        opts.debugInfo = debug;
        var definition = new ClassDefinition(opts, cls);
        var text = new StringWriter();
        try (var out = new BaksmaliWriter(text)) {
            definition.writeTo(out);
        }
        if (definition.hadValidationErrors()) throw new IOException("Invalid class " + cls.getType());
        byte[] bytes = text.toString().replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    public static void main(String[] args) throws Exception {
        try (var out = Files.newBufferedWriter(Path.of("build/reports/dex-classes.tsv"))) {
            for (int i = 0; i < args.length; i += 2) {
                var seen = new HashSet<String>();
                try (var apk = new ZipFile(args[i + 1])) {
                    for (var entry : Collections.list(apk.entries())) {
                        if (!entry.getName().matches("classes[0-9]*\\.dex")) continue;
                        try (var in = apk.getInputStream(entry)) {
                            var dex = new DexBackedDexFile(null, in.readAllBytes());
                            for (var cls : dex.getClasses()) {
                                if (!seen.add(cls.getType())) throw new IOException("Duplicate " + cls.getType());
                                out.write(String.join("\t", args[i], entry.getName(), cls.getType(),
                                        digest(cls, true), digest(cls, false)) + "\n");
                            }
                        }
                    }
                }
                if (seen.isEmpty()) throw new IOException("No classes for " + args[i]);
                System.out.println(args[i] + " classes compared: " + seen.size());
            }
        }
    }
}
