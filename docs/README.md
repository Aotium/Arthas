# Arthas 文档（与 JDK 28 相关的补充资料）

本目录用于登记 Arthas 在较新 JDK（尤其是 **JDK 28**）上的兼容性分析、验证记录与改动清单。

| 文档 | 内容 |
| --- | --- |
| [jdk28-compatibility.md](jdk28-compatibility.md) | JDK 28 兼容性总览：现状、功能矩阵、JVM 参数缓解、依赖升级、代码改动、残余风险 |
| [jdk28-verification.md](jdk28-verification.md) | 验证记录：环境、构建命令、逐条命令的实测结果与日志位置 |

## 快速结论

1. Arthas 4.3.6 **不能**直接在 JDK 28 上完整使用：所有基于字节码增强的命令会因内置 ASM 版本过低而失败，`profiler` 会让目标 JVM 崩溃。
2. **升级两个依赖即可恢复核心能力**：
   - `com.alibaba:repackage-asm` → 内含 ASM 9.11.1（支持 class file major 72）
   - 内置 `async-profiler` → 含 JDK 28 VMStructs 支持的版本
3. 需要**目标进程启动参数**配合（详见兼容性文档）：
   ```
   --sun-misc-unsafe-memory-access=allow
   --enable-native-access=ALL-UNNAMED
   -XX:+EnableDynamicAgentLoading
   ```
4. 仍无法支持：**使用预览特性编译的类**（class file minor `0xFFFF`，ASM 9.11.1 不支持 preview）。
   现在会显式跳过并给出提示，而不是抛 `IllegalArgumentException`。
