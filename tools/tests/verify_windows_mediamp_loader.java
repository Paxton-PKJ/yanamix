import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.win32.StdCallLibrary;
import java.net.JarURLConnection;
import java.nio.file.Path;
import org.openani.mediamp.mpv.MPVHandle;

class LoaderProbe {
    interface Kernel extends StdCallLibrary {
        Pointer GetModuleHandleW(WString name);
        int GetModuleFileNameW(Pointer module, char[] path, int size);
    }

    public static void main(String[] args) throws Exception {
        var manifest = MPVHandle.class.getClassLoader().getResource("mpv-natives-windows-x64.txt");
        var jar = (JarURLConnection) manifest.openConnection();
        System.out.println("runtime=" + Path.of(jar.getJarFileURL().toURI()));
        Kernel kernel = Native.load("kernel32", Kernel.class);
        for (String dll : args) {
            if (kernel.GetModuleHandleW(new WString(dll)) != null) {
                throw new IllegalStateException("Already loaded: " + dll);
            }
        }
        Path custom = Path.of("custom").toAbsolutePath();
        if (custom.toFile().exists()) {
            MPVHandle.Companion.setRuntimeLibraryDirectory(custom.toString(), false);
        }
        try (MPVHandle handle = new MPVHandle(new Object())) {
            System.out.println("pid=" + ProcessHandle.current().pid());
            for (String dll : args) {
                Pointer module = kernel.GetModuleHandleW(new WString(dll));
                if (module == null) throw new IllegalStateException("Missing module: " + dll);
                char[] path = new char[32768]; // Windows extended-length path, in WCHARs
                int size = kernel.GetModuleFileNameW(module, path, path.length);
                if (size == 0 || size == path.length) throw new IllegalStateException(dll);
                System.out.println(dll + "=" + new String(path, 0, size));
            }
            try {
                MPVHandle.Companion.setRuntimeLibraryDirectory("other", false);
                throw new AssertionError("Unexpected runtime switch");
            } catch (IllegalStateException expected) {
                if (!expected.getMessage().contains("cannot be reconfigured")) throw expected;
                System.out.println(expected.getMessage());
            }
        }
    }
}
