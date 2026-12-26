# MyBatis Standalone

先按[演示指南](../README.md)构建并设置环境变量，再从仓库根目录执行以下命令。

    java -jar test/demos/springboot-mybatis-standalone/target/springboot-mybatis-standalone-0.9.2.jar

H2 内存库随进程启动初始化。启动后自动查询订单 1、2、1，也可访问 http://127.0.0.1:8083/api/orders/1 手动触发。此示例只提供 API，重启后恢复初始数据。

在独立 Admin 选择应用 springboot-mybatis-standalone 查看请求和 SQL。
