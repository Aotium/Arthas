# JDK 28 验证记录

> 对应文档：[jdk28-compatibility.md](jdk28-compatibility.md)

## 1. 环境

| 项 | 值 |
| --- | --- |
| JDK（主测） | Temurin `28+26-ea-beta`，`/home/ygbs/桌面/Aotium/data/依赖/java/28+26-ea-beta` |
| JDK（备用） | Oracle OpenJDK `28.0.0.0+ea.25-open`（sdkman） |
| class file | major **72**（普通类 minor 0；`--enable-preview` 且使用预览特性时 minor 0xFFFF） |
| 对照 JDK | Temurin `21.0.12+1.1-tem` |
| Arthas | 4.3.6（`master` @ `f320dddd`） |
| OS | Debian 13，Linux 6.12，x86_64 |

Arthas 侧依赖现状（升级前）：`bytekit-core 0.1.7` → `repackage-asm 0.0.20` → ASM 9.9（上限 major 70）；
`async-profiler 4.6`。

## 2. 构建

```bash
cd Arthas
mvn -Dmaven.test.skip=true -DskipTests=true -Dmaven.javadoc.skip=true \
    -Darthas.site.frontend.skip=true package
```

- `JAVA_HOME` = 上面的 JDK 28
- reactor 共 **26** 个模块（首位为新增的 `repackage-asm`）
- 结果：`BUILD SUCCESS`，约 3 分 15 秒（模块数增加后略长）
- 产物：`packaging/target/arthas-bin.zip`（约 17 MB）
- 校验：
  - `repackage-asm/target/repackage-asm-0.0.22.jar` 含 `com/alibaba/deps/org/objectweb/asm`（155 个 class），
    `Opcodes.V27 = 71`、`Opcodes.V28 = 72`
  - `core/target/arthas-core-shade.jar` 内 `ClassReader` 上限 = `bipush 72`
  - zip 内三个 async-profiler 库为 `4.6-95ee0c7`

## 3. 升级前（复现问题）

```text
$ java -jar arthas-boot.jar -c 'watch Demo work returnObj -n 1' <pid>
Affect(class count: 0 , method count: 0) cost in 58 ms, listenerId: 1
Enhance error! exception: java.lang.IllegalArgumentException: Unsupported class file major version 72

$ ... -c 'profiler version' <pid>
# 目标 JVM 崩溃：
# C  [ArthasJniLibrary*.tmp+0x20c61]  VM::loadAllMethodIDs(_jvmtiEnv*, JNIEnv_*, bool)+0x1c1
# C  [ArthasJniLibrary*.tmp+0x4b4c9]  VM::init(JavaVM_*, bool) [clone .part.1456]+0x1249
# C  [ArthasJniLibrary*.tmp+0x51662]  JNI_OnLoad+0x52
```

## 4. 升级后逐条验证（JDK 28）

### 4.1 增强类命令

```text
watch Demo work returnObj -n 1     → 正常返回 @String[item-…]
trace Demo work -n 1               → 正常输出调用链
monitor Demo work -c 1 -n 1        → 正常输出统计行
tt -t Demo work -n 1 / tt -l / tt -i 1000 / tt -i 1000 -w returnObj → 正常
stack Demo work -n 1               → 正常
line --class Demo --method work --line 12 -n 1 → 正常
retransform /tmp/Demo.class        → retransform success, size: 1
redefine /tmp/Demo.class           → redefine success, size: 1
```

### 4.2 只读 / 管理类

```text
sysprop / sysenv / options / jvm / memory / dashboard -n 1 / thread -n / thread -b
sc -d / sm / dump / classloader -l / classloader -t
getstatic / ognl / jad / jad --source-only / mc
mbean（含 CompositeData：HeapMemoryUsage）/ logger（列表）
vmoption（读 + 写 HeapDumpPath）
heapdump --live / jfr start --duration
```

全部正常。

### 4.3 vmtool

```text
vmtool --action getInstances --className java.lang.String --limit 2 → 正常
vmtool --action forceGc                      → 正常
vmtool --action heapAnalyze                  → 正常（class_number / object_number）
vmtool --action referenceAnalyze             → 正常
vmtool --action mallocStats / mallocTrim     → 正常
```

### 4.4 profiler

```text
profiler version                  → 4.6-95ee0c7
profiler start -e wall/alloc/lock/itimer + stop → 正常，均生成 HTML
profiler start -e cpu             → 能启动，但本机 perf 受限（perf_event_paranoid=3）无样本
profiler list                     → "Basic events:"（同上，环境限制）
```

### 4.5 预览特性类（改动后）

```text
watch Point2 main -n 1
  Affect(class count: 0 , method count: 0) cost in 42 ms, listenerId: 1
  [skipped: Point2] preview class file (version 72.65535) is not supported by the bundled ASM,
  this class is skipped. Compile without --enable-preview, or upgrade the bundled ASM/repackage-asm

retransform /tmp/ut/pv2/Point2.class
  load class file failed: ..., error: preview class file (version 72.65535) is not supported ...
```

`sc` / `sm` / `jad` 对预览类仍可用（`jad` 由 CFR 完成，价值类会被当成 final class 反编译）。

### 4.6 版本判定工具自测

`ClassFileVersionUtils.unsupportedReason`：

| major.minor | 结果 |
| --- | --- |
| 70.0 | 支持（`null`） |
| 72.0 | 支持（`null`） |
| 70.65535 / 72.65535 | preview → 跳过 |
| 73.0 | 版本过新 → 跳过 |

## 5. JVM 参数组合验证

目标进程：

```bash
java --sun-misc-unsafe-memory-access=allow \
     --enable-native-access=ALL-UNNAMED \
     -XX:+EnableDynamicAgentLoading \
     -cp . Demo
```

- 目标 stderr 仅剩 `Sharing is only supported for boot loader classes ...`
- `watch` 正常
- 在 `--illegal-native-access=deny` 下，配合 `--enable-native-access=ALL-UNNAMED`，
  `vmtool --action forceGc` 与 `profiler version` 均恢复正常
- `--sun-misc-unsafe-memory-access=deny`（单独）→ Arthas 无法启动：
  `JSONException: init unsafe error / UnsupportedOperationException: arrayBaseOffset`

## 6. fastjson2 修补实验

对象：`com.alibaba.fastjson2:fastjson2:2.0.64`（源码补丁后本地重编 `JDKUtils`）。

补丁内容：

1. `JDKUtils.<clinit>` 中 `arrayBaseOffset` 失败不再 `throw new JSONException(...)`，
   改为 `UNSAFE = null`、`ARRAY_*_BASE_OFFSET = -1`；
2. `BigDecimal` 字段 offset 循环加 `try/catch(Throwable)`。

结果（`--sun-misc-unsafe-memory-access=deny`）：

| 场景 | 结果 |
| --- | --- |
| 原始 jar，`JSON.toJSONString(Map)` | `ExceptionInInitializerError` |
| 补丁 jar，`JSON.toJSONString(Map)` | `ExceptionInInitializerError`（`JSONWriterUTF16` 静态初始化失败） |
| 补丁 jar，Bean 序列化/反序列化 | `NullPointerException: UNSAFE is null` |
| 2.0.66 原始 jar | `UnsupportedOperationException: arrayBaseOffset` |

结论：需要重写字段访问层，不是"简单修补"。

## 7. 与 JDK 28 无关的既有问题（对照 JDK 21 复现）

| 功能 | 现象 | JDK 21 |
| --- | --- | --- |
| `perfcounter` | `NoSuchMethodException: jdk.internal.perf.Perf.attach(int,String)` | 同样失败 |
| `logger --level` | `Update logger level fail...` | 同样失败 |
| `script` | `script: command not found` | 4.3.6 无此命令 |
| `line` 无 `--method` 的某些行 | 增强成功但不触发 | 行为一致 |

## 8. 证据文件（本次验证产生，临时目录）

| 路径 | 内容 |
| --- | --- |
| `/tmp/build28.log`、`/tmp/build28b.log` | 两次 JDK 28 构建日志 |
| `/tmp/j28test/*.log` | 各个目标进程的 stderr（agent/Unsafe/native-access 警告、崩溃输出） |
| `/home/ygbs/logs/arthas/arthas.log` | Arthas 侧日志（含升级前的 `Unsupported class file major version 72` 堆栈） |
| `/tmp/j28test/*.html` | profiler 输出（wall / alloc / lock / itimer） |
| `/tmp/arthas-repackage-asm/` | 本地 `repackage-asm:0.0.22` shade 工程 |

> 上述临时目录仅用于本次验证，不属于仓库内容。
