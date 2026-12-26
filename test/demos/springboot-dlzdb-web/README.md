# DLZ DB Web

先按[演示指南](../README.md)构建并设置环境变量，再从仓库根目录执行以下命令。

    java -jar test/demos/springboot-dlzdb-web/target/springboot-dlzdb-web-0.9.2.jar

访问 http://127.0.0.1:8082/ ，先初始化演示数据，再运行分页、N+1 或事务示例。初始化会清空并重建样本客户和订单。SQLite 数据保存在工作目录的 data/lens-dlzdb.db。

在独立 Admin 选择应用 springboot-dlzdb-web 查看请求和 SQL。
