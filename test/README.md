# 测试与演示工程

独立验证工程集中在本目录，各生产模块的单元测试仍放在自己的 `src/test`。

| 目录 | 用途 |
| --- | --- |
| [demos](demos/) | Boot 2、Boot 3、MyBatis Web、DLZ DB Web 和 MyBatis Standalone 五个上报示例 |
| [integration-tests](integration-tests/) | 四个真实消费者，包括最小非 Web 类路径验证 |
| [benchmark](benchmark/) | 客户端采集热路径的 JMH 基准 |

从仓库根目录运行 `mvn -B -ntp -Padmin,verification,benchmark clean install`，会构建这些工程并执行其中的测试。Maven 坐标不因目录移动而变化；本目录没有额外运行时模块。

独立选择消费者测试：

```powershell
mvn -Pverification -pl test/integration-tests/spring-boot2-consumer -am test
mvn -Pverification -pl test/integration-tests/spring-boot3-consumer -am test
```

JMH 使用方式见 [benchmark](../docs/07-开发指南/性能基准.md)，Demo 启动方式见[快速开始](../docs/02-快速开始/快速接入.md)。Admin 页面与跨进程测试见 [admin-ui](admin-ui/README.md)。

共享的 RecordingRuntime 位于 fixtures/src/test/java。仅 Client、Boot 2 Starter 和 plugin-runtime 测试编译使用这份源码，不发布测试 JAR。
