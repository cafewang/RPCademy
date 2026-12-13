# gRPC Java 的 ServerProvider 注册机制

> 基于本地源码 `grpc-java-1.86.0/`。本文中的行号均指该版本。

**结论先行**：Provider 的注册与发现**不是**发生在 `server.start()` 时，而是在第一次调用 `ServerBuilder.forPort()`（或 `Grpc.newServerBuilderForPort()`）触发 `ServerRegistry` 初始化时完成。`start()` 只是让已经选好的 builder 产出的 `Server` 真正去绑定端口。

---

## 1. 四个关键角色

| 角色 | 源码位置 | 职责 |
|---|---|---|
| `ServerProvider` | `api/src/main/java/io/grpc/ServerProvider.java` | 抽象基类，定义 `isAvailable()`、`priority()`、`builderForPort()`、`newServerBuilderForPort()`；`provider()` 是全局入口 |
| `ServerRegistry` | `api/src/main/java/io/grpc/ServerRegistry.java` | 进程级单例注册表，负责加载、去重、排序、选择 provider |
| `ServiceProviders` | `api/src/main/java/io/grpc/ServiceProviders.java` | 通用加载工具：用 JDK `ServiceLoader` 发现实现，过滤不可用者并排序 |
| `META-INF/services/io.grpc.ServerProvider` | 各 transport 模块的 `src/main/resources` | **真正的“注册”动作**：告诉 `ServiceLoader` 有哪些实现类 |

补充：`api/.../InternalServerProvider.java` 只是把 provider 的两个 protected 方法暴露给 gRPC 内部模块调用的访问器，不参与发现。

---

## 2. 完整调用链

```
ServerBuilder.forPort(50051)                          ServerBuilder.java:43
  └─ ServerProvider.provider()                        ServerProvider.java:41
      └─ ServerRegistry.getDefaultRegistry()          ServerRegistry.java:93   ← 懒加载单例，只做一次
          ├─ ServiceLoader.load(ServerProvider.class, cl)
          ├─ ServiceProviders.loadAll(...)             ServiceProviders.java:45
          │    ├─ 丢弃 isAvailable() == false 的实现
          │    └─ 按 priority 降序排序；同分按类名排序（保证确定性）
          ├─ addProvider(...)  → allProviders（LinkedHashSet 去重）
          └─ refreshProviders() → effectiveProviders   ServerRegistry.java:77  ← 再按 priority 稳定排序
      └─ provider() = effectiveProviders.get(0)        ServerRegistry.java:120
  └─ builderForPort(50051) → NettyServerBuilder.forPort(50051)
```

逐步说明：

1. **用户入口**：`ServerBuilder.forPort(port)` 只有一行 —— `ServerProvider.provider().builderForPort(port)`。
2. **懒加载单例**：`ServerProvider.provider()` 委托给 `ServerRegistry.getDefaultRegistry().provider()`。注册表第一次用到才初始化，全局一次；找不到任何 provider 时抛 `ProviderNotFoundException`，提示加 `grpc-netty` / `grpc-netty-shaded`。
3. **扫描发现**：`getDefaultRegistry()` 调用 `ServiceProviders.loadAll(...)`，底层是 JDK 标准 `ServiceLoader`，遍历 classpath 上所有 `META-INF/services/io.grpc.ServerProvider`，按里面写的类名用无参构造实例化 provider。
4. **过滤排序**：`loadAll()` 丢掉 `isAvailable() == false` 的实现，按 `priority()` 降序排；同优先级比较类名。`refreshProviders()` 再做一次**稳定**排序（只按 priority），因此同优先级保持注册顺序。
5. **选择**：`provider()` 直接返回 `effectiveProviders.get(0)`。`hello-grpc` 里只有 Netty 一家，必然选中它。

---

## 3. “注册”到底指什么：SPI 三件套

`ServerProvider.java:25-28` 的注释写得很明确，自动发现要求三样东西：

1. 一个继承 `ServerProvider` 的实现类；
2. 该类有**无参构造函数**（没显式写构造器时，默认的 public 无参构造即可）；
3. 自己的 jar / classpath 目录里有资源文件 `META-INF/services/io.grpc.ServerProvider`，内容是实现类的全限定名，一行一个。

源码里两个注册文件的实际内容：

```
# netty/src/main/resources/META-INF/services/io.grpc.ServerProvider
io.grpc.netty.NettyServerProvider

# okhttp/src/main/resources/META-INF/services/io.grpc.ServerProvider
io.grpc.okhttp.OkHttpServerProvider
```

**只有 class、没有服务文件时，类虽然存在但 `ServiceLoader` 扫不到，注册表为空**。这是最容易踩的坑。

另外也支持手动注册：`ServerRegistry.getDefaultRegistry().register(myProvider)`，要求 `isAvailable()` 为 true；同优先级时按注册先后顺序。

---

## 4. Android 上的特例

`ServiceProviders.loadAll()` 有三条分支：

- 如果传入的迭代器已经是 `ListIterator`（说明 R8 / AppReduce 在构建期把 `ServiceLoader` 重写成了固定列表），直接用它；
- 否则用 `isAndroid()`（`Class.forName("android.app.Application")`）判断，Android 上改用 `getHardCodedClasses()` 硬编码列表，避免 `getResource()` 从 zip 读取带来的内存开销；
- 否则如果类ClassLoader 路径下没找到任何实现，再退回线程上下文 ClassLoader 试一次（兼容 spi-fly 之类的框架）。

1.86.0 的 `ServerRegistry.getHardCodedClasses()`（`ServerRegistry.java:126-137`）里**只有** `io.grpc.okhttp.OkHttpServerProvider`，没有 Netty —— Android 默认走 OkHttp，Netty 需要靠 R8 重写或手动注册才能被发现。

---

## 5. 两条创建入口，别混用

| 入口 | 内部路径 | 选择策略 | 适用场景 |
|---|---|---|---|
| `ServerBuilder.forPort(port)` | `ServerProvider.provider().builderForPort(port)` | 取排序第一的 provider，直接问它要 builder | 不带凭据，最常用 |
| `Grpc.newServerBuilderForPort(port, creds)`（`Grpc.java:172`） | `ServerRegistry.newServerBuilderForPort()`（`ServerRegistry.java:139-159`） | 按优先级遍历**所有** provider，逐个调用 `newServerBuilderForPort(port, creds)`，返回第一个成功的 | 带 `ServerCredentials`（TLS / ALPN 等） |

为什么需要第二条：`OkHttpServerProvider.builderForPort()` 直接抛 `UnsupportedOperationException("Use Grpc.newServerBuilderForPort() instead")`（`OkHttpServerProvider.java:40-42`），它只能通过带凭据的新入口创建；而且不同 provider 对凭据的支持程度不同，需要逐个尝试。全部失败时抛出带各家失败原因汇总的 `ProviderNotFoundException`。

`ServerProvider.newServerBuilderForPort()` 的默认实现（`ServerProvider.java:73-75`）是返回错误 `"ServerCredentials are unsupported"`，所以不支持凭据的 provider 会自然被跳过。

---

## 6. 1.86.0 里默认的 provider 清单

源码中只有 **2 个** `ServerProvider` 实现类（另有测试类和 `api` 里的抽象/访问器）：

| Provider | 模块 | priority | `builderForPort()` | 作用 |
|---|---|---|---|---|
| `io.grpc.netty.NettyServerProvider` | `grpc-netty` | **5** | 返回 `NettyServerBuilder.forPort(port)` | 默认主力。基于 Netty 的 TCP / HTTP2 服务端；带凭据时通过 `ProtocolNegotiators.from(creds)` 支持 TLS、ALPN 等 |
| `io.grpc.okhttp.OkHttpServerProvider` | `grpc-okhttp` | **4** | 直接抛异常 | 基于 OkHttp 的服务端，偏 Android / 轻量场景；带凭据时由 `OkHttpServerBuilder.handshakerSocketFactoryFrom(creds)` 创建；同时是 Android 硬编码兜底 |

`grpc-netty-shaded` 没有单独的 provider 源码：`netty/shaded/build.gradle` 依赖 shadow 插件，把 `:grpc-netty` 打进 shaded jar 并 `relocate 'io.grpc.netty'` → `'io.grpc.netty.shaded.io.grpc.netty'`，`mergeServiceFiles()` 会把服务文件里的类名一并改写，因此运行时注册的类名是 `io.grpc.netty.shaded.io.grpc.netty.NettyServerProvider`。

**容易误以为存在、其实不进这个注册表**的东西：`InProcessServerBuilder`（进程内通信，直接用 `InProcessServerBuilder.forName()`）、servlet 实现等，它们各自有 builder，不参与 `ServerProvider` 的 SPI 发现。

---

## 7. 对应到 hello-grpc

`hello-grpc` 没有引入任何 `io.grpc:*` 二进制包，而是直接编译 grpc-java 源码，所以注册路径如下：

1. `build.gradle:25` 把 `netty/src/main/java` 加入 `grpcJavaDirs` → `NettyServerProvider.java` 被编译成 `build/classes/java/main/io/grpc/netty/NettyServerProvider.class`。
2. `build.gradle:31` 把 `netty/src/main/resources` 加入 `grpcResourceDirs` → 服务注册文件被复制到 `build/resources/main/META-INF/services/io.grpc.ServerProvider`。
3. 运行时 classpath / jar 同时包含类和注册文件；`ServiceLoader` 扫到类名，用无参构造实例化。
4. `isAvailable()` 恒为 true，`priority()` 为 5；注册表里只有这一个 provider，所以 `provider()` 必然返回它，`ServerBuilder.forPort(50051)` 得到 `NettyServerBuilder`。

验证过实际产物（jar 内两个条目都在）：

```
build/classes/java/main/io/grpc/netty/NettyServerProvider.class
build/resources/main/META-INF/services/io.grpc.ServerProvider
```

`build.gradle:89-92` 给 `processResources` 设的 `DuplicatesStrategy.EXCLUDE` 只影响重名的 `NameResolverProvider`、`LoadBalancerProvider` 等文件；`ServerProvider` 的服务文件只有 Netty 一家提供，不存在冲突，是完整保留的。如果只加了 `netty/src/main/java` 而漏掉 `netty/src/main/resources`，`ServerBuilder.forPort()` 会抛 `ProviderNotFoundException`。

---

## 8. 排查与断点建议

- **报 `No functional server found`**：说明注册表为空。先检查产物里有没有 `META-INF/services/io.grpc.ServerProvider` 且内容为 provider 类名。
- **想看加载过程**：在这几处打断点 —— `ServerRegistry.getDefaultRegistry()`、`ServiceProviders.loadAll()`、`NettyServerProvider` 的无参构造（会被 `ServiceLoader` 调用）。
- **想看排序结果**：`ServerRegistry.refreshProviders()` 上打断点，观察 `effectiveProviders` 的内容和顺序。
- **想看带凭据的遍历**：`ServerRegistry.newServerBuilderForPort()` 上打断点，看每个 provider 返回的成功/失败原因。

命令行快速核对 jar：

```bash
python -c "import zipfile; z=zipfile.ZipFile('hello-grpc/build/libs/hello-grpc.jar'); print([n for n in z.namelist() if 'ServerProvider' in n]); print(z.read('META-INF/services/io.grpc.ServerProvider').decode())"
```

---

## 9. 源码索引

| 文件 | 关键位置 |
|---|---|
| `grpc-java-1.86.0/api/src/main/java/io/grpc/ServerBuilder.java` | `:43` `forPort()` |
| `grpc-java-1.86.0/api/src/main/java/io/grpc/ServerProvider.java` | `:25-28` SPI 要求；`:41-48` `provider()`；`:73-75` 默认凭据错误 |
| `grpc-java-1.86.0/api/src/main/java/io/grpc/ServerRegistry.java` | `:57-65` `register()`；`:77-88` `refreshProviders()`；`:93-109` `getDefaultRegistry()`；`:120-123` `provider()`；`:126-137` Android 硬编码；`:139-159` 带凭据创建 |
| `grpc-java-1.86.0/api/src/main/java/io/grpc/ServiceProviders.java` | `:45-92` `loadAll()`；`:97-106` Android 判断；`:126-153` 硬编码实例化 |
| `grpc-java-1.86.0/api/src/main/java/io/grpc/Grpc.java` | `:172-174` `newServerBuilderForPort()` |
| `grpc-java-1.86.0/netty/src/main/java/io/grpc/netty/NettyServerProvider.java` | `:26-52` |
| `grpc-java-1.86.0/okhttp/src/main/java/io/grpc/okhttp/OkHttpServerProvider.java` | `:26-54` |
| `hello-grpc/build.gradle` | `:18-33` 源码与资源目录；`:35-49` sourceSets；`:89-92` 重复资源处理 |
