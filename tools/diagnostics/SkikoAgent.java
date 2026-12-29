package yanamix.diagnostics;

import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.awt.Component;
import java.awt.Window;
import java.util.concurrent.CancellationException;
import javax.swing.SwingUtilities;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.ProtectionDomain;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import jdk.jfr.Event;
import jdk.jfr.FlightRecorder;
import jdk.jfr.Name;
import jdk.internal.org.objectweb.asm.*;
import jdk.internal.org.objectweb.asm.commons.AdviceAdapter;

/** Opt-in bytecode boundary probes for the resolved Skiko AWT implementation.
 * No library JAR is rewritten. Only synchronous methods are instrumented; a
 * coroutine's suspension is NOT reported as a single render duration.
 */
public final class SkikoAgent {
    private static final String SELF = "yanamix/diagnostics/SkikoAgent";
    private static final String SPAN = "Lyanamix/diagnostics/SkikoAgent$Span;";
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private static final Map<Object, Long> RECEIVERS = new WeakHashMap<>();
    private static final ThreadLocal<ArrayDeque<Long>> PARENTS = ThreadLocal.withInitial(ArrayDeque::new);
    private static Path receipt;
    private static final boolean TAIL_TRIGGER = Boolean.getBoolean("yanamix.atlas.tailTrigger");
    // Explicit diagnostic condition from the investigated 25–44ms holds, not an app SLO.
    private static final long TAIL_NANOS = 25_000_000L;
    private static final AtomicLong TAIL_ARMED = new AtomicLong();
    private static final AtomicBoolean TAIL_WRITTEN = new AtomicBoolean();
    private static volatile Thread tailWriter;
    private static final Map<String, Set<String>> TARGETS = Map.ofEntries(
        Map.entry("org/jetbrains/skiko/SkiaLayer", Set.of("needRender", "needRedraw", "renderImmediately", "update$skiko", "draw$skiko")),
        Map.entry("org/jetbrains/skiko/FrameDispatcher", Set.of("scheduleFrame", "cancel")),
        Map.entry("org/jetbrains/skiko/redrawer/AWTRedrawer", Set.of("update", "inDrawScope")),
        Map.entry("org/jetbrains/skiko/redrawer/Direct3DRedrawer", Set.of("needRender", "drawAndSwap", "swap")),
        Map.entry("org/jetbrains/skiko/context/Direct3DContextHandler", Set.of("flush")),
        Map.entry("org/jetbrains/skiko/redrawer/WindowsOpenGLRedrawer", Set.of("needRender", "draw", "swapBuffers")),
        Map.entry("org/jetbrains/skiko/redrawer/SoftwareRedrawer", Set.of("needRender", "draw")),
        Map.entry("org/jetbrains/skiko/redrawer/AbstractDirectSoftwareRedrawer", Set.of("needRender", "draw")),
        // Whole synchronous requests distinguish UI font work from worker work.
        // No per-glyph probes: they would change the contention being measured.
        Map.entry("org/jetbrains/skia/paragraph/Paragraph", Set.of("layout", "paint")),
        Map.entry("me/paxton/yanamix/danmaku/ui/IndependentWidthMeasurer", Set.of("measure")),
        Map.entry("me/paxton/yanamix/danmaku/ui/atlas/ParagraphCapture$Companion", Set.of("capture")),
        Map.entry("me/paxton/yanamix/danmaku/ui/atlas/GlyphAtlas$Companion", Set.of("build"))
    );
    private static final String JOB = "org/jetbrains/skiko/FrameDispatcher$job$1";
    private static final String CALLBACK = "org/jetbrains/skiko/redrawer/Direct3DRedrawer$frameDispatcher$1";

    @Name("yanamix.DispatcherStep")
    public static final class DispatcherStep extends Event {
        public long pointId, segmentId, ownerId, continuationId, layerId, syncInvocationId, observedNano;
        public String kind, step, sendResult;
        public int label, windowIdentityHash;
        public boolean pending, suspended, cancelled, showingKnown, showing;
    }

    private static long identity(Object value) {
        if (value == null) return 0;
        synchronized (RECEIVERS) {
            return RECEIVERS.computeIfAbsent(value, ignored -> SEQUENCE.incrementAndGet());
        }
    }

    private static DispatcherStep point(Object owner, Object continuation, String kind, String step, long segment, int label) {
        DispatcherStep event = new DispatcherStep();
        if (!event.isEnabled()) return null;
        event.pointId = SEQUENCE.incrementAndGet();
        event.segmentId = segment;
        event.ownerId = identity(owner);
        event.continuationId = identity(continuation);
        event.kind = kind;
        event.step = step;
        event.label = label;
        ArrayDeque<Long> stack = PARENTS.get();
        event.syncInvocationId = stack.isEmpty() ? 0L : stack.peek();
        event.observedNano = System.nanoTime();
        return event;
    }

    public static void request(Object dispatcher, boolean pending, boolean cancel) {
        DispatcherStep event = point(dispatcher, null, "dispatcher", cancel ? "cancel_call" : "request_call", 0, -1);
        if (event != null) { event.pending = pending; event.commit(); }
    }

    public static void sendResult(Object result, Object dispatcher) {
        DispatcherStep event = point(dispatcher, null, "dispatcher", "try_send_result", 0, -1);
        if (event == null) return;
        String type = result == null ? "null" : result.getClass().getName();
        event.sendResult = type.equals("kotlin.Unit") ? "accepted" :
            type.equals("kotlinx.coroutines.channels.ChannelResult$Closed") ? "closed" :
            type.equals("kotlinx.coroutines.channels.ChannelResult$Failed") ? "failed" : "unknown";
        event.commit();
    }

    public static long resume(Object owner, Object continuation, String kind, int label) {
        long segment = SEQUENCE.incrementAndGet();
        DispatcherStep event = point(owner, continuation, kind, "resume", segment, label);
        if (event != null) event.commit();
        return segment;
    }

    public static void consumed(Object owner, Object continuation, long segment, int label) {
        DispatcherStep event = point(owner, continuation, "job", "request_consumed", segment, label);
        if (event != null) event.commit();
    }

    public static void visibility(boolean showing, Object layer, Object owner, Object continuation, long segment, int label) {
        DispatcherStep event = point(owner, continuation, "callback", "visibility_gate", segment, label);
        if (event == null) return;
        event.showingKnown = true;
        event.showing = showing;
        event.layerId = identity(layer);
        Window window = layer instanceof Component ? SwingUtilities.getWindowAncestor((Component) layer) : null;
        event.windowIdentityHash = window == null ? 0 : System.identityHashCode(window);
        event.commit();
    }

    public static void returned(Object result, Object owner, Object continuation, String kind, long segment, int label) {
        DispatcherStep event = point(owner, continuation, kind, "return", segment, label);
        if (event == null) return;
        event.suspended = result instanceof Enum<?> && result.getClass().getName().equals("kotlin.coroutines.intrinsics.CoroutineSingletons") &&
            ((Enum<?>) result).name().equals("COROUTINE_SUSPENDED");
        event.commit();
    }

    public static void thrown(Throwable failure, Object owner, Object continuation, String kind, long segment, int label) {
        DispatcherStep event = point(owner, continuation, kind, "throw", segment, label);
        if (event != null) { event.cancelled = failure instanceof CancellationException; event.commit(); }
    }

    @Name("yanamix.SkikoSpan")
    public static final class Span extends Event {
        public long invocationId;
        public long parentId;
        public long receiverId;
        public String stage;
        public long startNano;
        public long endNano;
        public boolean failed;
    }

    public static Span enter(String stage, Object receiver) {
        Span span = new Span();
        if (!span.isEnabled()) return null;
        span.invocationId = SEQUENCE.incrementAndGet();
        ArrayDeque<Long> stack = PARENTS.get();
        span.parentId = stack.isEmpty() ? 0L : stack.peek();
        synchronized (RECEIVERS) {
            span.receiverId = RECEIVERS.computeIfAbsent(receiver, ignored -> SEQUENCE.incrementAndGet());
        }
        span.stage = stage;
        stack.push(span.invocationId);
        span.startNano = System.nanoTime();
        span.begin();
        return span;
    }

    public static void exit(Span span, boolean failed) {
        if (span == null) return;
        span.endNano = System.nanoTime();
        span.end();
        span.failed = failed;
        PARENTS.get().pop();
        span.commit();
        recordTailTrigger(span);
    }

    /** The controlled fixture arms this after its first real hot atlas draw. */
    public static void armTailTrigger() {
        if (!TAIL_TRIGGER) throw new IllegalStateException("Tail capture was not requested at JVM startup");
        TAIL_ARMED.compareAndSet(0L, System.nanoTime());
    }

    public static boolean tailTriggerFired() { return TAIL_WRITTEN.get(); }

    static void recordTailTrigger(Span span) {
        if (!TAIL_TRIGGER || span.failed) return;
        long armed = TAIL_ARMED.get();
        if (armed == 0 || span.startNano < armed || span.endNano - span.startNano < TAIL_NANOS) return;
        if (!(span.stage.startsWith("org/jetbrains/skiko/context/Direct3DContextHandler.flush(") ||
              span.stage.startsWith("org/jetbrains/skiko/redrawer/Direct3DRedrawer.swap(") ||
              span.stage.startsWith("org/jetbrains/skiko/SkiaLayer.update$skiko("))) return;
        if (!TAIL_WRITTEN.compareAndSet(false, true)) return;
        long pid = ProcessHandle.current().pid(), thread = Thread.currentThread().getId();
        String stage = span.stage.replace("\\", "\\\\").replace("\"", "\\\"");
        String json = "{\"pid\":" + pid + ",\"java_thread\":" + thread +
            ",\"invocation_id\":" + span.invocationId + ",\"armed_nano\":" + armed +
            ",\"start_nano\":" + span.startNano + ",\"end_nano\":" + span.endNano +
            ",\"threshold_ns\":" + TAIL_NANOS + ",\"stage\":\"" + stage + "\"}\n";
        // Emit once, after the measured span ends; never perform filesystem IO on UI/render.
        tailWriter = new Thread(() -> {
            try {
                Path part = receipt.resolveSibling("tail-trigger.json.part");
                Files.writeString(part, json, StandardOpenOption.CREATE_NEW);
                Files.move(part, receipt.resolveSibling("tail-trigger.json"), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (Throwable failure) {
                try { Files.writeString(receipt.resolveSibling("tail-trigger-error.log"), failure.toString(), StandardOpenOption.CREATE_NEW); }
                catch (Exception writeFailure) { failure.addSuppressed(writeFailure); }
                failure.printStackTrace();
            }
        }, "yanamix-tail-trigger");
        tailWriter.setDaemon(true);
        tailWriter.start();
    }

    /** Standalone diagnostic policy tests only; the playback UI never joins the writer. */
    static void awaitTailWriter() throws InterruptedException {
        Thread writer = tailWriter;
        if (writer != null) writer.join();
    }

    private static synchronized void note(String value) {
        try {
            Files.writeString(receipt, value + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception failure) {
            throw new IllegalStateException("Skiko probe receipt failed", failure);
        }
    }

    public static void premain(String arguments, Instrumentation instrumentation) {
        receipt = Path.of(arguments).resolve("skiko-agent.log");
        FlightRecorder.register(Span.class);
        FlightRecorder.register(DispatcherStep.class);
        note("agent_started; synchronous_method_boundaries; no_native_body_rewrite");
        instrumentation.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> type, ProtectionDomain domain, byte[] bytes) {
                boolean async = name.equals(JOB) || name.equals(CALLBACK);
                Set<String> methods = async ? Set.of("invokeSuspend") : TARGETS.get(name);
                if (methods == null) return null;
                try {
                    ClassReader reader = new ClassReader(bytes);
                    ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS) {
                        @Override protected String getCommonSuperClass(String first, String second) {
                            try {
                                Class<?> a = Class.forName(first.replace('/', '.'), false, loader);
                                Class<?> b = Class.forName(second.replace('/', '.'), false, loader);
                                if (a.isAssignableFrom(b)) return first;
                                if (b.isAssignableFrom(a)) return second;
                                if (a.isInterface() || b.isInterface()) return "java/lang/Object";
                                do { a = a.getSuperclass(); } while (!a.isAssignableFrom(b));
                                return a.getName().replace('.', '/');
                            } catch (ClassNotFoundException failure) {
                                throw new IllegalStateException("Cannot resolve verifier hierarchy", failure);
                            }
                        }
                    };
                    int[] shape = new int[4]; // label field, outer field, invokeSuspend, branch/consume hook
                    reader.accept(new ClassVisitor(Opcodes.ASM8, writer) {
                        @Override public FieldVisitor visitField(int access, String field, String descriptor, String signature, Object value) {
                            if (field.equals("label") && descriptor.equals("I")) shape[0]++;
                            if (field.equals("this$0")) shape[1]++;
                            return super.visitField(access, field, descriptor, signature, value);
                        }
                        @Override public MethodVisitor visitMethod(int access, String method, String descriptor,
                                                                   String signature, String[] exceptions) {
                            MethodVisitor visitor = super.visitMethod(access, method, descriptor, signature, exceptions);
                            if (!methods.contains(method) || (access & (Opcodes.ACC_NATIVE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC)) != 0)
                                return visitor;
                            String stage = name + "." + method + descriptor;
                            note("probe=" + stage);
                            if (async) {
                                shape[2]++;
                                String owner = name.equals(JOB) ? "org/jetbrains/skiko/FrameDispatcher" : "org/jetbrains/skiko/redrawer/Direct3DRedrawer";
                                String kind = name.equals(JOB) ? "job" : "callback";
                                return new AdviceAdapter(Opcodes.ASM8, visitor, access, method, descriptor) {
                                    int segment;
                                    final Label begin = new Label(), end = new Label(), handler = new Label();
                                    void loadOwner() { loadThis(); visitFieldInsn(GETFIELD, name, "this$0", "L" + owner + ";"); }
                                    void loadLabel() { loadThis(); visitFieldInsn(GETFIELD, name, "label", "I"); }
                                    @Override protected void onMethodEnter() {
                                        loadOwner(); loadThis(); push(kind); loadLabel();
                                        visitMethodInsn(INVOKESTATIC, SELF, "resume", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;I)J", false);
                                        segment = newLocal(Type.LONG_TYPE); storeLocal(segment);
                                        visitLabel(begin);
                                    }
                                    @Override public void visitMethodInsn(int opcode, String target, String call, String desc, boolean iface) {
                                        if (name.equals(CALLBACK) && target.equals("org/jetbrains/skiko/SkiaLayer") && call.equals("isShowing") && desc.equals("()Z")) {
                                            int layer = newLocal(Type.getType(Object.class));
                                            dup(); storeLocal(layer);
                                            super.visitMethodInsn(opcode,target,call,desc,iface);
                                            dup(); loadLocal(layer); loadOwner(); loadThis(); loadLocal(segment); loadLabel();
                                            super.visitMethodInsn(INVOKESTATIC,SELF,"visibility","(ZLjava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;JI)V",false);
                                            shape[3]++;
                                        } else {
                                            super.visitMethodInsn(opcode,target,call,desc,iface);
                                            if (name.equals(JOB) && target.equals("org/jetbrains/skiko/FrameDispatcher") && call.equals("access$setFrameScheduled$p")) {
                                                loadOwner(); loadThis(); loadLocal(segment); loadLabel();
                                                super.visitMethodInsn(INVOKESTATIC,SELF,"consumed","(Ljava/lang/Object;Ljava/lang/Object;JI)V",false);
                                                shape[3]++;
                                            }
                                        }
                                    }
                                    @Override protected void onMethodExit(int opcode) {
                                        if (opcode == ARETURN) {
                                            dup(); loadOwner(); loadThis(); push(kind); loadLocal(segment); loadLabel();
                                            visitMethodInsn(INVOKESTATIC,SELF,"returned","(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;JI)V",false);
                                        }
                                    }
                                    @Override public void visitMaxs(int maxStack, int maxLocals) {
                                        visitLabel(end); visitTryCatchBlock(begin,end,handler,"java/lang/Throwable"); visitLabel(handler);
                                        dup(); loadOwner(); loadThis(); push(kind); loadLocal(segment); loadLabel();
                                        visitMethodInsn(INVOKESTATIC,SELF,"thrown","(Ljava/lang/Throwable;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/String;JI)V",false);
                                        visitInsn(ATHROW);
                                        super.visitMaxs(maxStack,maxLocals);
                                    }
                                };
                            }
                            return new AdviceAdapter(Opcodes.ASM8, visitor, access, method, descriptor) {
                                int local;
                                final Label begin = new Label();
                                final Label end = new Label();
                                final Label handler = new Label();
                                @Override protected void onMethodEnter() {
                                    visitLdcInsn(stage);
                                    loadThis();
                                    visitMethodInsn(INVOKESTATIC, SELF, "enter", "(Ljava/lang/String;Ljava/lang/Object;)" + SPAN, false);
                                    local = newLocal(Type.getType(SPAN));
                                    storeLocal(local);
                                    visitLabel(begin);
                                    if (name.equals("org/jetbrains/skiko/FrameDispatcher")) {
                                        loadThis();
                                        loadThis(); visitFieldInsn(GETFIELD,name,"frameScheduled","Z");
                                        push(method.equals("cancel"));
                                        visitMethodInsn(INVOKESTATIC,SELF,"request","(Ljava/lang/Object;ZZ)V",false);
                                    }
                                }
                                @Override public void visitMethodInsn(int opcode, String owner, String call, String desc, boolean iface) {
                                    super.visitMethodInsn(opcode,owner,call,desc,iface);
                                    if (name.equals("org/jetbrains/skiko/FrameDispatcher") && method.equals("scheduleFrame") &&
                                        owner.equals("kotlinx/coroutines/channels/Channel") && call.startsWith("trySend-") && desc.equals("(Ljava/lang/Object;)Ljava/lang/Object;")) {
                                        dup(); loadThis();
                                        super.visitMethodInsn(INVOKESTATIC,SELF,"sendResult","(Ljava/lang/Object;Ljava/lang/Object;)V",false);
                                    }
                                }
                                @Override protected void onMethodExit(int opcode) {
                                    if (opcode != ATHROW) {
                                        loadLocal(local);
                                        push(false);
                                        visitMethodInsn(INVOKESTATIC, SELF, "exit", "(" + SPAN + "Z)V", false);
                                    }
                                }
                                @Override public void visitMaxs(int maxStack, int maxLocals) {
                                    visitLabel(end);
                                    visitTryCatchBlock(begin, end, handler, "java/lang/Throwable");
                                    visitLabel(handler);
                                    loadLocal(local);
                                    push(true);
                                    visitMethodInsn(INVOKESTATIC, SELF, "exit", "(" + SPAN + "Z)V", false);
                                    visitInsn(ATHROW);
                                    super.visitMaxs(maxStack, maxLocals);
                                }
                            };
                        }
                    }, ClassReader.EXPAND_FRAMES);
                    if (async && (shape[0] != 1 || shape[1] != 1 || shape[2] != 1 || shape[3] != 1))
                        throw new IllegalStateException("Unsupported dispatcher coroutine bytecode shape: " + java.util.Arrays.toString(shape));
                    note("transformed=" + name + ";source=" + (domain == null ? "unknown" : domain.getCodeSource()));
                    return writer.toByteArray();
                } catch (Throwable failure) {
                    note("FAILED=" + name + ";" + failure);
                    // JVM may ignore a transformer exception; persist the failure so the
                    // capture cannot be labelled complete by the collection wrapper.
                    throw new IllegalStateException("Skiko boundary probe failed: " + name, failure);
                }
            }
        });
    }
}
