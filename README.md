# RPCademy

通过可运行的最小示例学习 gRPC 内部实现。仓库本身只维护示例代码，gRPC 源码由每位使用者自行下载到本地，方便直接断点调试。

## 目录结构

```
RPCademy/
├── grpc-java-1.86.0/        # gRPC Java 1.86.0 源码（gitignore，需自行下载；仅保留 .placeholder）
└── hello-grpc/              # 最小可运行示例（Gradle 项目）
    ├── build.gradle         # 把 grpc-java 源码纳入编译，便于调试
    ├── settings.gradle
    ├── gradlew / gradlew.bat
    └── src/main/
        ├── proto/helloworld.proto
        └── java/hello/
            ├── Server.java  # 服务端
            └── Client.java  # 客户端
```

## 准备源码

从 GitHub 下载 gRPC Java v1.86.0 源码，解压到仓库根目录并保持文件夹名为 `grpc-java-1.86.0`：

- 源码包：<https://github.com/grpc/grpc-java/archive/refs/tags/v1.86.0.tar.gz>

该目录已被 `.gitignore` 忽略（只追踪一个 `.placeholder` 占位文件），所以下载的源码不会进入 Git。若目录缺失，`hello-grpc` 构建时会给出明确提示。

## hello-grpc 功能

- 定义一次最简单的 RPC：`Greeter.SayHello(HelloRequest) returns (HelloReply)`。
- `Server.java`：在 `localhost:50051` 启动 gRPC 服务，收到请求后返回 `Hello, <name>!`。
- `Client.java`：连接服务端，调用一次 `SayHello` 并打印返回结果。
- **不使用任何 `io.grpc:*` 二进制依赖**：构建时直接把本地 `grpc-java-1.86.0` 的 `api / core / stub / protobuf / protobuf-lite / netty / util` 源码和 `META-INF/services` 资源一起编译进项目。因此在 IDEA 里可以直接步进入 `ManagedChannelImpl`、`ServerImpl`、`NettyServer` 等 gRPC 内部代码。
- `dependencies` 中放的是编译这些源码所需的第三方库（Guava、Netty、protobuf、Gson、perfmark 等），版本与 grpc-java 1.86.0 保持一致；`protobuf { }` 块里的 protoc / protoc-gen-grpc-java 只用于生成 stub 代码，不是运行时依赖。

## 环境要求

- JDK 17 及以上（已用 JDK 21 验证）
- Gradle 由 wrapper 自动下载（8.14.6），首次构建需要联网获取 Gradle 和第三方依赖

## 构建与运行

以下命令在 `hello-grpc/` 目录下执行；Windows 把 `./gradlew` 换成 `gradlew.bat`。

```bash
cd hello-grpc
./gradlew build
```

开两个终端分别运行服务端和客户端：

```bash
# 终端 1：启动服务端
./gradlew run

# 终端 2：发起一次调用
./gradlew runClient
```

`runClient` 默认连接 `localhost:50051`、名字为 `world`，也可以传参：

```bash
./gradlew runClient -PclientArgs="localhost:50051 WorkBuddy"
```

客户端预期输出：

```
Greeting: Hello, WorkBuddy!
```

如果想跳过 Gradle 启动开销，可以用发行目录直接跑：

```bash
./gradlew installDist
java -cp "build/install/hello-grpc/lib/*" hello.Server     # 终端 1
java -cp "build/install/hello-grpc/lib/*" hello.Client      # 终端 2
```

## 在 IDEA 中调试

1. 用 **Import Project** 选择 `hello-grpc/build.gradle`，作为 Gradle 项目导入。
2. 因为 gRPC 源码目录已经加入 `sourceSets.main.java`，它们会作为源码根目录出现在模块里，可以直接在 `Server.java` / `Client.java` 以及 `grpc-java-1.86.0/core/src/main/java/io/grpc/internal/` 下的类上打断点。
3. 运行配置选 `hello.Server`（application 插件默认主类），另一个配置选 `hello.Client`；或在 Gradle 面板运行 `run` 和 `runClient` 的调试模式。
4. 修改 grpc-java 源码目录中的代码后重新构建即可生效（该目录不进 Git，改动只对本地生效）。

## 在 VS Code 中调试

只需要 **Debugger for Java**（`vscjava.vscode-java-debug`，已包含在 Extension Pack for Java 中）和 JDK 17+，不需要额外的调试配置文件。

1. 用 VS Code **打开文件夹 `hello-grpc/`**，信任工作区，等待 Java 扩展识别 Gradle 项目并下载依赖。
2. 在 `Server.java`、`Client.java` 行号旁打断点。若想进入 gRPC 内部实现，也可以打开 `../grpc-java-1.86.0/core/src/main/java/io/grpc/internal/` 下的文件打断点。
3. 打开 `Server.java`，`main()` 上方会出现 `Run | Debug` 链接，点 **Debug** 启动服务端；看到终端输出 `gRPC server started on port 50051` 后，打开 `Client.java` 同样点 **Debug** 启动客户端（不传参数时默认连 `localhost:50051`、名字 `world`）。
4. 命中断点后用 F10（Step Over）/ F11（Step Into）单步，在 VARIABLES / WATCH 中查看变量。

常见问题：断点显示为空心圆说明源码没关联上，确认已等待 Gradle 导入完成。改完 gRPC 源码后重新启动调试会话即可生效。
