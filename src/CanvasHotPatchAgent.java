import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * CanvasHotPatch javaagent: strips 3 Canvas GUI thread-guard calls so that
 * plugins which were not written Folia-aware (zMenu menu open, Residence tp,
 * FairyChat criterion etc.) keep working on Canvas.
 *
 * Reconstructed from the deployed CanvasHotPatch.jar (javap) — byte-for-byte
 * behavior equivalent to the original, INCLUDING the buffer bug that causes
 * VerifyError on ServerPlayer.<init> (see README.md).
 */
public class CanvasHotPatchAgent {
    private static final String TICK_GUARD = "io/canvasmc/canvas/util/TickGuard";
    private static final String TICK_THREAD = "ca/spottedleaf/moonrise/common/util/TickThread";
    private static final String ENTITY_STRING_DESC = "(Lnet/minecraft/world/entity/Entity;Ljava/lang/String;)V";
    private static final Set<String> TARGET_CLASSES = new HashSet<>(Arrays.asList(
            "net/minecraft/advancements/triggers/SimpleCriterionTrigger",
            "net/minecraft/server/level/ServerPlayer"));
    private static final Set<String> TARGET_MESSAGES = new HashSet<>(Arrays.asList(
            "Cannot init menu async",
            "Cannot close container async",
            "Cannot trigger criterion async"));

    public static void premain(String args, Instrumentation inst) {
        inst.addTransformer(new StripGuardTransformer(), false);
        System.out.println("[CanvasHotPatch] agent active - stripping 3 Canvas GUI thread-guards");
    }

    private static byte[] patchClass(byte[] classBytes, String className) {
        ClassReader reader = new ClassReader(classBytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        ClassVisitor visitor = new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                MethodVisitor mv = super.visitMethod(access, name, desc, signature, exceptions);
                return new StripGuardCalls(mv);
            }
        };
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }

    static class StripGuardTransformer implements ClassFileTransformer {
        @Override
        public byte[] transform(Module module, ClassLoader loader, String className, Class<?> classBeingRedefined,
                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            if (className == null || classBeingRedefined != null) {
                return null;
            }
            if (!TARGET_CLASSES.contains(className)) {
                return null;
            }
            try {
                byte[] patched = patchClass(classfileBuffer, className);
                System.out.println("[CanvasHotPatch] transformed " + className);
                return patched;
            } catch (Throwable t) {
                System.err.println("[CanvasHotPatch] failed to transform " + className + ": " + t);
                return null;
            }
        }
    }

    /**
     * Buffers trailing ALOAD / (ALOAD + LDC) sequences and, when the next
     * instruction is the target guard call (aload; ldc "msg"; invokestatic
     * guard/ensureTickThread (Entity,String)V), drops all three instructions.
     *
     * KNOWN BUG (to fix): visitInvokeDynamicInsn is NOT overridden, so a
     * buffered ALOAD leaks past an invokedynamic and is emitted AFTER it,
     * corrupting the operand stack (VerifyError on ServerPlayer.<init>).
     */
    static class StripGuardCalls extends MethodVisitor {
        private int pendingOpcode1 = -1;
        private Object pendingValue1;
        private int pendingOpcode2 = -1;
        private Object pendingValue2;

        StripGuardCalls(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        private void buffer(int opcode, Object value) {
            flushBuffer();
            pendingOpcode1 = opcode;
            pendingValue1 = value;
        }

        private void flushBuffer() {
            if (pendingOpcode1 != -1) {
                emit(pendingOpcode1, pendingValue1);
                pendingOpcode1 = -1;
                pendingValue1 = null;
            }
            if (pendingOpcode2 != -1) {
                emit(pendingOpcode2, pendingValue2);
                pendingOpcode2 = -1;
                pendingValue2 = null;
            }
        }

        private void emit(int opcode, Object value) {
            switch (opcode) {
                case Opcodes.ALOAD:
                    super.visitVarInsn(opcode, (Integer) value);
                    break;
                case Opcodes.LDC:
                    super.visitLdcInsn(value);
                    break;
                default:
                    throw new IllegalStateException("Unexpected buffered opcode " + opcode);
            }
        }

        @Override
        public void visitVarInsn(int opcode, int var) {
            if (opcode == Opcodes.ALOAD) {
                buffer(opcode, var);
            } else {
                flushBuffer();
                super.visitVarInsn(opcode, var);
            }
        }

        @Override
        public void visitLdcInsn(Object value) {
            if (pendingOpcode1 == Opcodes.ALOAD) {
                pendingOpcode2 = Opcodes.LDC;
                pendingValue2 = value;
            } else {
                flushBuffer();
                super.visitLdcInsn(value);
            }
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            flushBuffer();
            super.visitIntInsn(opcode, operand);
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor,
                org.objectweb.asm.Handle bootstrapMethodHandle, Object... bootstrapMethodArguments) {
            flushBuffer();
            super.visitInvokeDynamicInsn(name, descriptor, bootstrapMethodHandle, bootstrapMethodArguments);
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label dflt, Label... labels) {
            flushBuffer();
            super.visitTableSwitchInsn(min, max, dflt, labels);
        }

        @Override
        public void visitLookupSwitchInsn(Label dflt, int[] keys, Label[] labels) {
            flushBuffer();
            super.visitLookupSwitchInsn(dflt, keys, labels);
        }

        @Override
        public void visitIincInsn(int var, int increment) {
            flushBuffer();
            super.visitIincInsn(var, increment);
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int numDimensions) {
            flushBuffer();
            super.visitMultiANewArrayInsn(descriptor, numDimensions);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            if (opcode == Opcodes.INVOKESTATIC
                    && ENTITY_STRING_DESC.equals(descriptor)
                    && pendingOpcode1 == Opcodes.ALOAD
                    && pendingOpcode2 == Opcodes.LDC
                    && pendingValue2 instanceof String
                    && TARGET_MESSAGES.contains((String) pendingValue2)
                    && ((TICK_GUARD.equals(owner) && "guard".equals(name))
                            || (TICK_THREAD.equals(owner) && "ensureTickThread".equals(name)))) {
                System.out.println("[CanvasHotPatch]   removed " + owner + "." + name + "(\"" + pendingValue2 + "\")");
                pendingOpcode1 = -1;
                pendingValue1 = null;
                pendingOpcode2 = -1;
                pendingValue2 = null;
                return;
            }
            flushBuffer();
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
        }

        @Override
        public void visitInsn(int opcode) {
            flushBuffer();
            super.visitInsn(opcode);
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            flushBuffer();
            super.visitFieldInsn(opcode, owner, name, descriptor);
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            flushBuffer();
            super.visitTypeInsn(opcode, type);
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            flushBuffer();
            super.visitJumpInsn(opcode, label);
        }

        @Override
        public void visitLabel(Label label) {
            flushBuffer();
            super.visitLabel(label);
        }

        @Override
        public void visitFrame(int type, int numLocal, Object[] local, int numStack, Object[] stack) {
            flushBuffer();
            super.visitFrame(type, numLocal, local, numStack, stack);
        }

        @Override
        public void visitLineNumber(int line, Label start) {
            flushBuffer();
            super.visitLineNumber(line, start);
        }
    }
}
