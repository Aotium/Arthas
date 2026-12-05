package com.taobao.arthas.core.util;

import com.alibaba.bytekit.asm.ClassMetaClassWriter;
import com.alibaba.deps.org.objectweb.asm.ClassReader;
import com.alibaba.deps.org.objectweb.asm.ClassVisitor;
import com.alibaba.deps.org.objectweb.asm.ClassWriter;
import com.alibaba.deps.org.objectweb.asm.MethodVisitor;
import com.alibaba.deps.org.objectweb.asm.Opcodes;
import com.alibaba.deps.org.objectweb.asm.tree.ClassNode;
import com.alibaba.deps.org.objectweb.asm.tree.MethodNode;

import java.util.HashMap;
import java.util.Map;

/**
 * 写增强后的 class 用的 ClassWriter。
 *
 * <p>ASM 9.9 起 {@link ClassWriter} 引入了 {@code ComputeLimits} 保护，每个方法默认只允许
 * 589824 字节的栈映射帧、1e8 次帧合并操作，超过就抛
 * {@code LimitExceededException: Too many operations / Too many allocated bytes}。
 *
 * <p>把整类读成 {@link ClassNode} 再以 COMPUTE_FRAMES 写回时，这些限额是按"每个方法"独立计算的，
 * 而 Arthas 的 trace/monitor 会在<b>每个调用点</b>前后插桩并新增异常处理器：基本块数量会被放大
 * 8~10 倍，帧合并开销近似随基本块数量平方增长。实测 Minecraft 1.21.11 的
 * {@code Minecraft.runTick(Z)V}（705 条指令 → 插桩后 6134 条、104 个 try/catch）
 * 需要约 5.9e8 次帧合并和 11MB 帧缓冲，{@code Minecraft.<init>}（1696 → 14868 条、242 个 try/catch）
 * 需要约 5.1e9 次帧合并和 63MB 帧缓冲，都远超默认限额，于是整个类增强失败。
 *
 * <p>这里按方法规模（插桩后的指令数）设置限额：正常方法仍然只有默认额度，
 * 大方法按 {@code 指令数^2} 放大，并受绝对上限约束，保留对病态输入的兜底能力。
 * 实际耗时由真实计算量决定（上述 runTick 写出约 25ms，{@code <init>} 约 280ms），
 * 限额本身不产生额外开销。
 */
public class EnhanceClassWriter extends ClassMetaClassWriter {

    /** 单个方法允许的帧合并操作次数上限，可用 -Darthas.enhance.maxComputeOperations 调整。 */
    private static final long MAX_COMPUTE_OPERATIONS =
            Long.getLong("arthas.enhance.maxComputeOperations", 100_000_000_000L);

    /** 单个方法允许的栈映射帧字节上限，可用 -Darthas.enhance.maxFrameBytes 调整。 */
    private static final int MAX_FRAME_BYTES =
            Integer.getInteger("arthas.enhance.maxFrameBytes", 512 * 1024 * 1024);

    /** ASM 每个方法的默认限额，作为下限使用。 */
    private static final long DEFAULT_COMPUTE_OPERATIONS = 100_000_000L;
    private static final long DEFAULT_FRAME_BYTES = 589_824L;

    /** 实测：帧合并操作数约为 指令数^2 的 30 倍（取 64 留出余量）。 */
    private static final long OPERATIONS_PER_INSTRUCTION_SQUARED = 64L;

    /** 实测：帧字节数约为 指令数^2 的 0.3 倍（取 1 留出余量）。 */
    private static final long BYTES_PER_INSTRUCTION_SQUARED = 1L;

    /** 指令数超过该值时按该值计算，避免平方溢出（实际不可能有这么大的方法）。 */
    private static final long MAX_INSTRUCTION_COUNT = 1_000_000L;

    private static final int WRITE_FLAGS = ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS;

    private final Map<String, Integer> instructionCounts;

    public EnhanceClassWriter(ClassReader classReader, ClassNode classNode, ClassLoader classLoader) {
        super(classReader, WRITE_FLAGS, classLoader);
        this.instructionCounts = new HashMap<String, Integer>(classNode.methods.size() * 2);
        for (MethodNode methodNode : classNode.methods) {
            instructionCounts.put(methodKey(methodNode.name, methodNode.desc), methodNode.instructions.size());
        }
    }

    /**
     * 把 {@link ClassNode} 写成 class 字节数组，等价于 bytekit 的
     * {@code AsmUtils.toBytes(classNode, classLoader, classReader)}，区别是按方法设置 ASM 计算限额。
     */
    public byte[] toByteArray(ClassNode classNode) {
        // ClassWriter 会在 visitMethod 时把当前限额复制给该方法的 MethodWriter，
        // 而 ClassWriter.visitMethod 是 final 的，所以通过一层 ClassVisitor 在委托之前设置限额。
        classNode.accept(new ClassVisitor(Opcodes.ASM9, this) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                Integer instructionCount = instructionCounts.get(methodKey(name, descriptor));
                if (instructionCount != null) {
                    setComputeLimitsFor(instructionCount);
                }
                return super.visitMethod(access, name, descriptor, signature, exceptions);
            }
        });
        return toByteArray();
    }

    private void setComputeLimitsFor(int instructionCount) {
        long count = Math.min(Math.max(instructionCount, 1), MAX_INSTRUCTION_COUNT);
        long squared = count * count;
        long operations = Math.min(MAX_COMPUTE_OPERATIONS,
                Math.max(DEFAULT_COMPUTE_OPERATIONS, OPERATIONS_PER_INSTRUCTION_SQUARED * squared));
        long bytes = Math.min(MAX_FRAME_BYTES,
                Math.max(DEFAULT_FRAME_BYTES, BYTES_PER_INSTRUCTION_SQUARED * squared));
        setComputeLimits((int) bytes, operations);
    }

    private static String methodKey(String name, String descriptor) {
        return name + descriptor;
    }
}
