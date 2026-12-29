import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import jdk.internal.org.objectweb.asm.ClassReader;
import jdk.internal.org.objectweb.asm.ClassVisitor;
import jdk.internal.org.objectweb.asm.ClassWriter;
import jdk.internal.org.objectweb.asm.Label;
import jdk.internal.org.objectweb.asm.MethodVisitor;
import jdk.internal.org.objectweb.asm.Opcodes;

/** Test JVM only. Selected layer's real draw callback; never obtains/creates a GPU context. */
public final class AtlasGpuTestAgent {
    private record Target(Object layer, Consumer<Object> action) {}
    private static final AtomicReference<Target> target = new AtomicReference<>();
    private static volatile boolean transformed;
    public static void install(Object layer, Consumer<Object> action) {
        if (!transformed) throw new IllegalStateException("Actual SkiaLayer draw hook was not transformed");
        if (!target.compareAndSet(null, new Target(layer, action))) throw new IllegalStateException("Another test layer owns the hook");
    }
    public static void uninstall(Object layer) {
        Target value=target.get();
        if (value==null||value.layer()!=layer||!target.compareAndSet(value,null)) throw new IllegalStateException("Test layer hook ownership mismatch");
    }
    public static boolean dispatch(Object layer,Object canvas) {
        Target value=target.get();
        if (value==null||value.layer()!=layer)return false;
        value.action().accept(canvas);
        return true;
    }
    private static String sha(byte[] bytes) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    private static void note(String value) throws Exception {
        Path file=Path.of(System.getProperty("yanamix.atlas.gpuAgentOutput"));
        Files.createDirectories(file.getParent());Files.writeString(file,value);
    }
    public static void premain(String args, Instrumentation instrumentation) {
        for (Class<?> type:instrumentation.getAllLoadedClasses())
            if(type.getName().equals("org.jetbrains.skiko.SkiaLayer"))throw new IllegalStateException("SkiaLayer loaded before diagnostic premain");
        instrumentation.addTransformer(new ClassFileTransformer(){
            @Override public byte[] transform(ClassLoader loader,String name,Class<?> redef,ProtectionDomain domain,byte[] bytes) {
                if(!name.equals("org/jetbrains/skiko/SkiaLayer"))return null;
                try {
                    int[] matches={0};
                    ClassReader reader=new ClassReader(bytes);ClassWriter writer=new ClassWriter(reader,ClassWriter.COMPUTE_MAXS);
                    reader.accept(new ClassVisitor(Opcodes.ASM8,writer){
                        @Override public MethodVisitor visitMethod(int access,String method,String desc,String signature,String[] exceptions){
                            MethodVisitor original=super.visitMethod(access,method,desc,signature,exceptions);
                            if(!method.equals("draw$skiko")||!desc.equals("(Lorg/jetbrains/skia/Canvas;)V"))return original;
                            matches[0]++;
                            return new MethodVisitor(Opcodes.ASM8,original){
                                @Override public void visitCode(){
                                    super.visitCode();super.visitVarInsn(Opcodes.ALOAD,0);super.visitVarInsn(Opcodes.ALOAD,1);
                                    super.visitMethodInsn(Opcodes.INVOKESTATIC,"AtlasGpuTestAgent","dispatch","(Ljava/lang/Object;Ljava/lang/Object;)Z",false);
                                    Label normal=new Label();super.visitJumpInsn(Opcodes.IFEQ,normal);super.visitInsn(Opcodes.RETURN);
                                    super.visitLabel(normal);super.visitFrame(Opcodes.F_SAME,0,null,0,null);
                                }
                            };
                        }
                    },0);
                    if(matches[0]!=1)throw new IllegalStateException("Expected exactly one actual SkiaLayer.draw method: "+matches[0]);
                    byte[] result=writer.toByteArray();
                    note("target=org.jetbrains.skiko.SkiaLayer.draw$skiko(Canvas)\ninput_sha256="+sha(bytes)+"\noutput_sha256="+sha(result)+"\nmatched_methods=1\n");
                    transformed=true;return result;
                }catch(Throwable error){
                    try{note("transformation_failure="+error+"\n");}catch(Exception failure){error.addSuppressed(failure);}
                    throw new IllegalStateException("GPU probe transformation failed",error);
                }
            }
        });
    }
}
