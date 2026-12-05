package com.taobao.arthas.core.util;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import com.alibaba.bytekit.asm.ClassMetaClassWriter;
import com.alibaba.bytekit.asm.MethodProcessor;
import com.alibaba.bytekit.asm.interceptor.InterceptorProcessor;
import com.alibaba.bytekit.asm.interceptor.parser.DefaultInterceptorClassParser;
import com.alibaba.bytekit.asm.location.LocationType;
import com.alibaba.bytekit.asm.location.filter.GroupLocationFilter;
import com.alibaba.bytekit.asm.location.filter.InvokeCheckLocationFilter;
import com.alibaba.bytekit.asm.location.filter.InvokeContainLocationFilter;
import com.alibaba.deps.org.objectweb.asm.ClassReader;
import com.alibaba.deps.org.objectweb.asm.ClassWriter;
import com.alibaba.deps.org.objectweb.asm.Opcodes;
import com.alibaba.deps.org.objectweb.asm.Type;
import com.alibaba.deps.org.objectweb.asm.tree.AbstractInsnNode;
import com.alibaba.deps.org.objectweb.asm.tree.ClassNode;
import com.alibaba.deps.org.objectweb.asm.tree.InsnList;
import com.alibaba.deps.org.objectweb.asm.tree.InsnNode;
import com.alibaba.deps.org.objectweb.asm.tree.IntInsnNode;
import com.alibaba.deps.org.objectweb.asm.tree.JumpInsnNode;
import com.alibaba.deps.org.objectweb.asm.tree.LabelNode;
import com.alibaba.deps.org.objectweb.asm.tree.MethodInsnNode;
import com.alibaba.deps.org.objectweb.asm.tree.MethodNode;
import com.alibaba.deps.org.objectweb.asm.tree.VarInsnNode;
import com.alibaba.deps.org.objectweb.asm.tree.analysis.Analyzer;
import com.alibaba.deps.org.objectweb.asm.tree.analysis.BasicValue;
import com.alibaba.deps.org.objectweb.asm.tree.analysis.SimpleVerifier;
import com.taobao.arthas.core.advisor.SpyInterceptors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 复现 Minecraft 1.21.11 上 {@code trace net.minecraft.client.Minecraft runTick} 的失败：
 * 逐调用点插桩后，ASM 的默认帧计算限额（1e8 次合并操作）不够用，
 * {@code AsmUtils.toBytes} 抛 LimitExceededException("Too many operations")，整类增强失败。
 */
public class EnhanceClassWriterTest {

    private static final int INVOKE_COUNT = 100;

    @Test
    public void shouldWriteClassExceedingAsmDefaultComputeLimits() {
        ClassNode classNode = buildClassWithManyInvocations();
        MethodNode methodNode = classNode.methods.get(0);

        enhanceAllMethods(classNode);
        assertThat(methodNode.instructions.size()).isGreaterThan(INVOKE_COUNT * 20);

        // bytekit 原来的写法（ClassMetaClassWriter + COMPUTE_FRAMES，默认限额）
        ClassReader classReader = new ClassReader(rawBytes(classNode));
        ClassMetaClassWriter defaultWriter = new ClassMetaClassWriter(classReader, ClassWriter.COMPUTE_FRAMES,
                getClass().getClassLoader());
        assertThatThrownBy(() -> {
            classNode.accept(defaultWriter);
            defaultWriter.toByteArray();
        }).hasMessageContaining("Too many");

        // EnhanceClassWriter 按方法规模抬高限额
        byte[] enhanced = new EnhanceClassWriter(classReader, classNode, getClass().getClassLoader())
                .toByteArray(classNode);
        assertThat(enhanced).isNotEmpty();

        // 写出的字节码仍然可验证
        assertVerifiable(enhanced);
    }

    private static void assertVerifiable(byte[] classBytes) {
        ClassNode classNode = new ClassNode();
        new ClassReader(classBytes).accept(classNode, 0);
        for (MethodNode methodNode : classNode.methods) {
            SimpleVerifier verifier = new SimpleVerifier(Type.getObjectType(classNode.name),
                    Type.getObjectType(classNode.superName), new ArrayList<Type>(),
                    (classNode.access & Opcodes.ACC_INTERFACE) != 0);
            verifier.setClassLoader(EnhanceClassWriterTest.class.getClassLoader());
            Analyzer<BasicValue> analyzer = new Analyzer<BasicValue>(verifier);
            analyzer.setComputeLimits(Integer.MAX_VALUE, Long.MAX_VALUE - 1);
            try {
                analyzer.analyze(classNode.name, methodNode);
            } catch (Exception e) {
                throw new AssertionError("enhanced method is not verifiable: " + methodNode.name + methodNode.desc, e);
            }
        }
    }

    private static void enhanceAllMethods(ClassNode classNode) {
        DefaultInterceptorClassParser parser = new DefaultInterceptorClassParser();
        List<InterceptorProcessor> interceptors = new ArrayList<InterceptorProcessor>();
        interceptors.addAll(parser.parse(SpyInterceptors.SpyInterceptor1.class));
        interceptors.addAll(parser.parse(SpyInterceptors.SpyInterceptor2.class));
        interceptors.addAll(parser.parse(SpyInterceptors.SpyInterceptor3.class));
        interceptors.addAll(parser.parse(SpyInterceptors.SpyTraceInterceptor1.class));
        interceptors.addAll(parser.parse(SpyInterceptors.SpyTraceInterceptor2.class));
        interceptors.addAll(parser.parse(SpyInterceptors.SpyTraceInterceptor3.class));

        // spy 类在 java.arthas 包，只能由 bootstrap 类加载器定义，这里直接用内部名，避免加载它
        String spyApi = "java/arthas/SpyAPI";
        GroupLocationFilter filter = new GroupLocationFilter();
        filter.addFilter(new InvokeContainLocationFilter(spyApi, "atEnter", LocationType.ENTER));
        filter.addFilter(new InvokeContainLocationFilter(spyApi, "atExit", LocationType.EXIT));
        filter.addFilter(new InvokeContainLocationFilter(spyApi, "atExceptionExit", LocationType.EXCEPTION_EXIT));
        filter.addFilter(new InvokeCheckLocationFilter(spyApi, "atBeforeInvoke", LocationType.INVOKE));
        filter.addFilter(new InvokeCheckLocationFilter(spyApi, "atInvokeException", LocationType.INVOKE_COMPLETED));
        filter.addFilter(new InvokeCheckLocationFilter(spyApi, "atInvokeException", LocationType.INVOKE_EXCEPTION_EXIT));

        for (MethodNode methodNode : classNode.methods) {
            MethodProcessor methodProcessor = new MethodProcessor(classNode, methodNode, filter);
            for (InterceptorProcessor interceptor : interceptors) {
                try {
                    interceptor.process(methodProcessor);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    /** 生成一个带条件分支、100 个调用点的静态方法，模拟真实业务方法被 trace 插桩后的规模。 */
    private static ClassNode buildClassWithManyInvocations() {
        ClassNode classNode = new ClassNode();
        classNode.version = Opcodes.V1_8;
        classNode.access = Opcodes.ACC_PUBLIC;
        classNode.name = "demo/EnhanceClassWriterSample";
        classNode.superName = "java/lang/Object";

        MethodNode methodNode = new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "run", "()V", null, null);
        methodNode.maxLocals = 8;
        methodNode.maxStack = 4;
        InsnList instructions = methodNode.instructions;
        for (int i = 0; i < 6; i++) {
            instructions.add(new InsnNode(Opcodes.ICONST_0));
            instructions.add(new VarInsnNode(Opcodes.ISTORE, i));
        }
        for (int i = 0; i < INVOKE_COUNT; i++) {
            int slot = i % 6;
            LabelNode skip = new LabelNode();
            instructions.add(new VarInsnNode(Opcodes.ILOAD, slot));
            instructions.add(new JumpInsnNode(Opcodes.IFEQ, skip));
            instructions.add(new VarInsnNode(Opcodes.ILOAD, slot));
            instructions.add(new IntInsnNode(Opcodes.BIPUSH, (i % 100) + 1));
            instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "java/lang/Math", "max", "(II)I", false));
            instructions.add(new VarInsnNode(Opcodes.ISTORE, slot));
            instructions.add(skip);
        }
        instructions.add(new InsnNode(Opcodes.RETURN));
        classNode.methods.add(methodNode);
        return classNode;
    }

    private static byte[] rawBytes(ClassNode classNode) {
        ClassWriter classWriter = new ClassWriter(0);
        classNode.accept(classWriter);
        return classWriter.toByteArray();
    }
}
