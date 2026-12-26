# MyBatis Web

先按[演示指南](../README.md)构建并设置环境变量，再从仓库根目录执行以下命令。

    java -jar test/demos/springboot-mybatis-web/target/springboot-mybatis-web-0.9.1.jar

访问 http://127.0.0.1:8081/ ，点击正常请求和 SQL 异常，比较运行记录中的 Mapper 来源和结果。SQLite 数据保存在工作目录的 data/lens-demo.db。内置账号和口令只用于演示。HTTP 回调场景使用默认端口 8081。

在独立 Admin 选择应用 springboot-mybatis-web 查看请求和 SQL。
