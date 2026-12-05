# Arthas 与 JDK 28 兼容性

> 基线：`arthas 4.3.6`
> 验证 JDK：Temurin `28+26-ea-beta`（class file major 72）、Oracle OpenJDK `28-ea+25`
> 验证日期：2026-12

## 1. 背景

Java 28 的 class 文件版本是 **major 72**。Arthas 4.3.6 内置的是 `com.alibaba:repackage-asm:0.0.20`
（relocate 后的 ASM 9.9），`ClassReader` 的硬上限是 **major 70（Java 26）**，因此：

- 所有走 ASM 解析的命令（`watch` / `trace` / `monitor` / `tt` / `stack` / `line` / `redefine` / `retransform`）
  直接报错：`java.lang.IllegalArgumentException: Unsupported class file major version 72`
- 内置 async-profiler `4.6` 的 VMStructs 不认识 JDK 28，`profiler` 命令在 `JNI_OnLoad`
  枚举 methodID 时 **SIGSEGV 打死目标 JVM**（`VM::loadAllMethodIDs`）

只读类命令（`sc` / `sm` / `dump` / `jad` / `thread` / `jvm` / `memory` / `mbean` / `heapdump` /
`jfr` / `vmtool` / `ognl` / `sysprop` 等）在 JDK 28 上本来就是正常的。

## 2. 已完成的依赖升级

| 依赖 | 变更 | 说明 |
| --- | --- | --- |
| `com.alibaba:repackage-asm` | `0.0.20` → `0.0.22` | 内含 **ASM 9.11.1**（`Opcodes.V28 = 72`）；`bytekit-core 0.1.7` 无需改动 |
| `async-profiler/libasyncProfiler-linux-x64.so` | → `4.6-95ee0c7`（nightly） | 支持 JDK 28 |
| `async-profiler/libasyncProfiler-linux-arm64.so` | → `4.6-95ee0c7`（nightly） | 同上 |
| `async-profiler/libasyncProfiler-mac.dylib` | → `4.6-95ee0c7`（nightly） | universal（x86_64 + arm64） |

### 2.1 `repackage-asm` 模块（仓库内）

上游 Maven 仓库里 `com.alibaba:repackage-asm` 最新只到 `0.0.21`（仍为 ASM 9.9，上限 major 70），
因此仓库内新增了 `repackage-asm/` 模块，直接用 ASM 9.11.1 生成同坐标的构件：

```
repackage-asm/pom.xml        com.alibaba:repackage-asm:0.0.22（独立 pom，不继承根项目）
  └─ maven-shade-plugin     org.objectweb.asm -> com.alibaba.deps.org.objectweb.asm
                            排除 module-info.class / META-INF 签名
  └─ dependencies           asm / asm-tree / asm-commons / asm-analysis / asm-util 9.11.1
```

要点：

- 已在根 `pom.xml` 的 `<modules>` 中首位注册，reactor 会先构建它；`core` 的依赖图会自动从 reactor 解析。
- `maven.deploy.skip=true`、`gpg.skip=true`：**不会被发布到 Maven Central**（坐标属于上游），
  `publish-maven-central.yml` 的 `deploy` 会跳过它。
- 版本号需与根 `pom.xml` 的 `dependencyManagement` 中 `repackage-asm` 版本保持一致。
- 没有 Java 源码，只是 shade，因此在 JDK 8（release 流水线）到 JDK 28 上都能构建。

复现 shade 工程（与上游 `arthas-repackage-deps` 的 `repackage-asm` 等价）：

```xml
<project ...>
  <groupId>com.alibaba</groupId>
  <artifactId>repackage-asm</artifactId>
  <version>0.0.22</version>
  <properties>
    <deps.package>com.alibaba.deps</deps.package>
    <asm.version>9.11.1</asm.version>
  </properties>
  <dependencies>
    <dependency><groupId>org.ow2.asm</groupId><artifactId>asm</artifactId><version>${asm.version}</version></dependency>
    <dependency><groupId>org.ow2.asm</groupId><artifactId>asm-tree</artifactId><version>${asm.version}</version></dependency>
    <dependency><groupId>org.ow2.asm</groupId><artifactId>asm-commons</artifactId><version>${asm.version}</version></dependency>
    <dependency><groupId>org.ow2.asm</groupId><artifactId>asm-analysis</artifactId><version>${asm.version}</version></dependency>
    <dependency><groupId>org.ow2.asm</groupId><artifactId>asm-util</artifactId><version>${asm.version}</version></dependency>
  </dependencies>
  <!-- maven-shade-plugin: org.objectweb.asm -> ${deps.package}.org.objectweb.asm，
       并排除 module-info.class / 签名文件 -->
</project>
```

## 3. 用 Java 28 构建

```bash
JAVA_HOME=/path/to/jdk-28
mvn -Dmaven.test.skip=true -DskipTests=true -Dmaven.javadoc.skip=true \
    -Darthas.site.frontend.skip=true package
```

结果：24 个模块全部 `BUILD SUCCESS`，产物 `packaging/target/arthas-bin.zip`。
JDK 28 的 javac 仍支持 `source/target 1.8`（有弃用警告，不阻塞）。

## 4. 功能矩阵（新构建 + JDK 28）

### 4.1 正常

`watch`（含 OGNL 条件）、`trace`、`monitor`、`tt -t/-l/-i`（含 `-w` 回放）、`stack`、
`line --method`、`retransform`、`redefine`、`sc`、`sm`、`dump`、`classloader -l/-t`、`jad`、
`jad --source-only`、`mc`、`thread`、`jvm`、`memory`、`dashboard`、`vmoption`（读/写）、
`mbean`（普通属性 + CompositeData）、`logger`（列表）、`sysprop`、`sysenv`、`options`、
`heapdump --live`、`jfr start/dump`、`ognl`、`getstatic`、
`vmtool`（`getInstances` / `forceGc` / `heapAnalyze` / `referenceAnalyze` / `mallocStats` / `mallocTrim`）、
`profiler version/start/status/stop`（`wall` / `alloc` / `lock` / `itimer`；`cpu` 需要 perf 权限）

### 4.2 不可用 / 受限

| 功能 | 现象 | 原因 | 处理 |
| --- | --- | --- | --- |
| **预览特性类**（Value Objects / Strict Field Init 等，minor `0xFFFF`） | `watch/trace/...` 无法增强；`retransform/redefine` 拒绝 | ASM 9.11.1 明确"no support of preview features yet" | 已改为**显式跳过并提示**，见 §6；等 ASM preview 支持 |
| `perfcounter` | `NoSuchMethodException: jdk.internal.perf.Perf.attach(int,String)` | JDK 9+ 的 `Perf` 只有 `attach(int)`，Arthas 代码问题 | 与 JDK 28 无关（JDK 21 同样失败），待修 |
| `logger --level` 改级别 | `Update logger level fail...` | 目标进程无对应 logback/log4j（ROOT logger 在 bootstrap） | 与 JDK 28 无关（JDK 21 同样失败） |
| `script` 命令 | `script: command not found` | 4.3.6 无该命令 | 与 JDK 28 无关 |
| `line` 某些行号 | 增强成功但不触发 | 命令自身限制（方法调用所在行） | 用 `--method` 显式指定方法；JDK 21 行为一致 |
| CPU 采样为空 | `profiler list` 只有空的 `Basic events:` | 本机 `perf_event_paranoid=3` | 用 `-e wall/alloc/lock/itimer`，与 JDK 无关 |

## 5. JVM 参数缓解（必须加在**目标进程**启动命令上）

| 问题 | 参数 | 效果 |
| --- | --- | --- |
| `sun.misc.Unsafe` 警告 / 将来默认收紧 | `--sun-misc-unsafe-memory-access=allow` | 警告消失，fastjson2 正常 |
| JNI native access 警告 / `--illegal-native-access=deny` | `--enable-native-access=ALL-UNNAMED` | 警告消失；即使同时 `deny`，`vmtool`/`profiler` 也恢复 |
| 动态加载 agent 警告 / 将来禁止 | `-XX:+EnableDynamicAgentLoading` | 警告消失 |
| `perfcounter` | 无 | `--add-opens` 无效（方法签名不存在） |
| 预览特性类不可增强 | **无** | JVM 开关管不到，只能等 ASM |

推荐组合：

```bash
java --sun-misc-unsafe-memory-access=allow \
     --enable-native-access=ALL-UNNAMED \
     -XX:+EnableDynamicAgentLoading \
     -cp ... YourApp
```

实测：目标 stderr 仅剩一条 `Sharing is only supported for boot loader classes...`（Arthas 往
bootclasspath 追加 spy.jar 导致，可用 `-Xshare:off` 消除）。

补充：

- `--sun-misc-unsafe-memory-access=deny` 是绝对禁止，**没有别的参数能绕过**，只能 `allow`/`warn`。
- `--enable-native-access=ALL-UNNAMED` 对 Arthas 动态创建的 `ArthasClassloader` 的 unnamed module 有效。
- 等价替代：agent jar 的 manifest 写 `Enable-Native-Access: ALL-UNNAMED`，或运行时反射调用
  `Module.implAddEnableNativeAccess()`。

## 6. 本次代码改动（Arthas 侧）

### 6.1 预览 / 版本过新的 class 优雅跳过

新增 `core/src/main/java/com/taobao/arthas/core/util/ClassFileVersionUtils.java`：

- `MAX_SUPPORTED_MAJOR_VERSION = Opcodes.V28`（与合并后的 ASM 版本联动）
- `unsupportedReason(byte[])`：返回 `null`（支持）或给用户看的说明：
  - preview（minor `0xFFFF`）：`preview class file (version 72.65535) is not supported by the bundled ASM ...`
  - 版本过新：`class file major version 73 is not supported by the bundled ASM (max 72) ...`

接入点：

| 文件 | 改动 |
| --- | --- |
| `core/.../advisor/Enhancer.java` | 在 ASM 解析前检查版本；不支持时 `logger.warn` + `affect.addSkippedClass(...)` + `return null`（只跳过该类，批次其余类照常增强） |
| `core/.../util/affect/EnhancerAffect.java` | 新增 `skippedClasses`（`LinkedHashMap`）与 `addSkippedClass/getSkippedClasses`，`toString()` 输出 `[skipped: ClassName] reason` |
| `arthas-model/.../command/model/EnhancerAffectVO.java` | 新增 `skippedClasses` 字段 |
| `core/.../command/model/EnhancerModelFactory.java` | 把 skipped 信息带入 VO |
| `core/.../command/view/ViewRenderUtil.java` | telnet/HTTP/MCP 渲染 `[skipped: ...]` |
| `core/.../command/klass100/RetransformCommand.java` | 读取 class 文件后先校验版本，给出清晰错误而不是 ASM 的 `IllegalArgumentException` |
| `core/.../command/klass100/RedefineCommand.java` | 同上 |

效果对比：

```text
# 改动前
Enhance error! exception: java.lang.IllegalArgumentException: Unsupported class file major version 72

# 改动后
Affect(class count: 0 , method count: 0) cost in 42 ms, listenerId: 1
[skipped: Point2] preview class file (version 72.65535) is not supported by the bundled ASM,
this class is skipped. Compile without --enable-preview, or upgrade the bundled ASM/repackage-asm
```

### 6.2 `sun.misc.Unsafe` 拒绝时不再抛异常

`core/.../GlobalOptions.java#updateOnglStrict`：`catch (NoSuchFieldException | SecurityException)`
放宽为 `catch (Throwable)`。原因：JDK 24+ 在 `--sun-misc-unsafe-memory-access=deny` 下
`Unsafe.staticFieldBase/putBoolean` 会抛 `UnsupportedOperationException`（未来会移除），
而 strict 模式只是 best-effort。

### 6.3 大方法增强不再被 ASM 帧计算限额误杀

**现象**：在原版（去混淆）Minecraft 1.21.11 上执行
`trace net.minecraft.client.Minecraft runTick`，返回

```text
error happens when enhancing class: Too many operations, check arthas log
...
com.alibaba.deps.org.objectweb.asm.LimitExceededException: Too many operations
    at ...ComputeLimits.checkNewOperations(ComputeLimits.java:92)
    at ...Frame.merge(Frame.java:1247)
    at ...MethodWriter.computeAllFrames(MethodWriter.java:1643)
    at ...AsmUtils.toBytes(AsmUtils.java:80)
    at ...Enhancer.transform(Enhancer.java:362)
```

**原因**：ASM 9.9 起为 `ClassWriter` 引入 `ComputeLimits` 保护，**每个方法**默认只允许

- `589824` 字节栈映射帧（超限信息 `Too many allocated bytes`）
- `1e8` 次帧合并操作（超限信息 `Too many operations`）

`trace` / `monitor` 会在**每个调用点**前后插桩并新增异常处理器，基本块数量被放大 8~10 倍，
而 `computeAllFrames` 的合并开销近似随基本块数量平方增长。实测（JDK 28 + ASM 9.11.1）：

| 方法 | 原始指令 | 插桩后指令 / try-catch | 需要 ops | 需要帧字节 |
| --- | --- | --- | --- | --- |
| `Minecraft.doWorldLoad(...)` | 284 | 3329 / 55 | 1.1e8 | — |
| `Minecraft.tick()` | 572 | 4492 / 73 | 2.6e8 | — |
| `Minecraft.handleKeybinds()` | 546 | 5016 / 81 | 2.0e8 | 7.6 MB |
| `Minecraft.runTick(Z)` | 705 | 6134 / 104 | 5.9e8 | 11 MB |
| `Minecraft.<init>(GameConfig)` | 1696 | 14868 / 242 | 5.1e9 | 64 MB |

因此 `Minecraft` 这类有多处大方法的类，trace 一次就整类增强失败（`watch` / `monitor` /
`stack` / `tt` 同理，只要命中的方法足够大）。

**修复**：新增 `core/.../util/EnhanceClassWriter.java`，继承 bytekit 的 `ClassMetaClassWriter`，
在 `visitMethod` 之前按**该方法插桩后的指令数**设置限额：

- `ops = clamp(指令数² × 64, 1e8, 1e11)`
- `bytes = clamp(指令数², 589824, 512MB)`
- 可用 `-Darthas.enhance.maxComputeOperations` / `-Darthas.enhance.maxFrameBytes` 调整上限

`Enhancer.transform` 改为用它写回（替代 `AsmUtils.toBytes(classNode, loader, reader)`）。
限额只是计数器，实际耗时由真实计算量决定：`runTick` 写出 ~25ms，`<init>` ~280ms。
回归测试：`core/src/test/java/com/taobao/arthas/core/util/EnhanceClassWriterTest.java`
（100 个调用点的方法：默认限额抛 `LimitExceededException`，新 writer 写出后 243 个方法全部通过
`SimpleVerifier` + `Analyzer` 校验）。

> 说明：`labs/arthas-grpc-web-proxy` 里有一份独立的 `Enhancer` 副本，仍走 `AsmUtils.toBytes`，
> 如需同样效果可复用 `EnhanceClassWriter`。

## 7. fastjson2 能否"简单修补"

结论：**不能**。fastjson2 2.0.64 / 2.0.66 都没有关闭 Unsafe 的开关；其字段读写层建在
`Unsafe` 上（26 个文件使用 `UNSAFE`、14 处 `objectFieldOffset`、33 处 `getObject/putObject`，
仅 2 处 null 判断）。

实测（在 `--sun-misc-unsafe-memory-access=deny` 下）：

| 版本 | 结果 |
| --- | --- |
| 原始 2.0.64 | `ExceptionInInitializerError`（`JDKUtils` 静态初始化就抛） |
| 把 `JDKUtils.<clinit>` 改成容错 + BigDecimal 循环加 try/catch | init 过了，但 `JSONWriterUTF16` 初始化失败、`NullPointerException: UNSAFE is null` |
| 升到 2.0.66 | 仍 `UnsupportedOperationException: arrayBaseOffset` |

因此可选路线只有：

1. 目标加 `--sun-misc-unsafe-memory-access=allow`（推荐，成本最低）；
2. 替换/隔离 Arthas 中的 fastjson2（HTTP API、MCP、tunnel 三处）；
3. 等上游提供非 Unsafe 模式。

注：Arthas 自己的 `UnsafeUtils` 已容错（static 块与 `implLookup()` 都 catch `Throwable`），
只有 `GlobalOptions.updateOnglStrict` 需要兜底（本次已修）。

## 8. 残余风险

| 风险 | 触发条件 | 建议 |
| --- | --- | --- |
| fastjson2 依赖 Unsafe | 目标 `--sun-misc-unsafe-memory-access=deny`，或未来 JDK 默认收紧 | 目标加 `allow`；中期替换 JSON 实现 |
| JNI native access 被封 | 目标 `--illegal-native-access=deny` | 目标加 `--enable-native-access=ALL-UNNAMED`，或 Arthas 侧开 native access |
| 动态 agent 加载被禁 | 未来 JDK 默认禁止 | 目标加 `-XX:+EnableDynamicAgentLoading`；或改用静态 `-javaagent` |
| 预览特性 class | 应用用 `--enable-preview` 且真的使用预览特性 | 已优雅跳过；等 ASM 支持 preview |
| `repackage-asm 0.0.22` 未发布 | 换机器/CI 构建 | 发布到内部仓库或把 shade 工程纳入构建 |

## 9. CI / GitHub Actions

现有工作流（`.github/workflows/`）：

| 文件 | 触发 | 与 JDK 28 相关 |
| --- | --- | --- |
| `test.yaml` | push/PR | 构建矩阵 `[8, 11, 17, 21, 25]`（`./mvnw -P full verify`）；**新增非阻塞任务 `jdk28_ea_build`**：Temurin `28-ea` + `clean package -DskipTests`，只验证 JDK 28 下能编译打包 |
| `release.yaml` | tag `arthas-all-*` | 用 **JDK 8** 打包；`repackage-asm` 模块在 JDK 8 下可构建（shade 3.6.0 + ASM 9.11.1 均为 Java 8 兼容） |
| `publish-maven-central.yml` | tag / 手动 | `mvn -P full,release deploy`；新模块设置了 `maven.deploy.skip=true`，不会被发布 |
| `codeql-analysis.yml` | push/PR/定时 | autobuild，受新模块影响可忽略 |
| `build-async-profiler.yml` | 手动 | 从指定 async-profiler tag 编译并**强制覆盖** `async-profiler/` 下的库；注意必须选支持目标 JDK 的 tag（JDK 28 需要含 VMStructs 更新的版本，如 `4.6-95ee0c7`/nightly） |
| 其他 | — | `auto-prettier.yaml`、`build-vmtool.yaml`、`push-docker.yaml`、`sync-to-gitee.yaml`、`update-doc.yaml`，与本次改动无关 |

建议（尚未做）：把 JDK 26/27 等已 GA 的版本加入 `test.yaml` 的 `verify` 矩阵；
`jdk28_ea_build` 目前只保证“能编译打包”，没有跑测试。

## 10. 参考

- ASM 版本与 Java 版本对应：<https://asm.ow2.io/versions.html>（9.11 引入 `Opcodes.V28`，暂不支持 preview）
- 详细验证记录：[jdk28-verification.md](jdk28-verification.md)
