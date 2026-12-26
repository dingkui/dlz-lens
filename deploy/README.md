# DLZ Lens 0.9.2 部署与构建

## 一条命令从源码编译并启动

在 **dlz-lens 仓库根目录**运行以下命令。使用带 BuildKit 的 Docker 和 Docker Compose V2 或更新版本，宿主机无需安装 Maven 和 JDK。

```bash
docker compose -f deploy/docker-compose.build.yml up -d --wait
```

[源码版 Compose](docker-compose.build.yml) 通过 [多阶段 Dockerfile](Dockerfile.build) 在 Maven 和 JDK 17 容器中编译协议与 Admin 模块，跳过测试。运行镜像只复制可执行 JAR，使用 UID 10001 启动。首次构建需要下载基础镜像和 Maven 依赖。修改源码后重新运行同一条命令即可，BuildKit 会复用 Maven 依赖缓存。

打开 [Lens 工作台](http://127.0.0.1:8090/lens/)。默认镜像名为 `dlz-lens-admin:0.9.2-local`，可用 `LENS_BUILD_IMAGE` 指定其他名称。只构建、查看日志和停止服务的命令分别如下。

```bash
docker compose -f deploy/docker-compose.build.yml build admin
docker compose -f deploy/docker-compose.build.yml logs -f admin
docker compose -f deploy/docker-compose.build.yml down
```

源码版默认使用独立的命名卷 `dlz-lens-build_lens-data`，普通 `down` 会保留数据。需要挂载宿主机目录时设置 `LENS_BUILD_DATA_DIR=./data-build`，相对路径从 `deploy/` 开始计算。Linux 目录需允许 UID 10001 读写。原有 [镜像版 Compose](docker-compose.yml) 仍使用 `LENS_DATA_DIR`。如果两套服务并行运行，请为源码版指定空闲的 `LENS_HOST_PORT`，并保持数据目录独立。

两个 Compose 文件均可从运行环境或 `deploy/.env` 读取下方的账号、令牌和端口配置。只下载单个 Compose 文件部署时请选择镜像版。

## 直接使用 Docker 镜像

本机试用可直接运行以下命令，无需安装 Maven 或 JDK。

    docker run -d --name dlz-lens-admin -p 127.0.0.1:8090:8090 -v dlz-lens-data:/app/data dlz4/dlz-lens-admin:0.9.2

## 使用 Docker Compose

也可以在本目录运行以下命令。两种方式任选其一。默认使用 `./data` 目录保存数据，使用已有目录时请先停止旧服务并备份，不要让两个实例同时写入。Linux 上需确保容器用户 UID 10001 有读写权限。

    docker compose config --quiet
    docker compose up -d
    docker compose logs -f admin

打开 [控制台](http://127.0.0.1:8090/lens/)，本机试用账号 `lens`，密码 `dlz2026`。停止服务用 `docker compose down`。业务应用接入只需选择对应的 Starter，并设置服务地址与上报 Token。

## 默认凭据与启动告警

控制台密码、上报 Token、MCP 只读 Token 的试用值均为 `dlz2026`。每项仍为默认值的凭据都会在启动完成后打印一条 WARN，不打印具体值。试用值相同意味着持有上报 Token 的人也能登录和读取数据。仅限本机测试，切勿将默认配置直接暴露到网络。

共享环境请在 Compose 文件旁新建 `.env`，填入三个不同的值并重新执行 `docker compose up -d`。不要提交此文件。

    DLZ_LENS_PASSWORD=<控制台登录密码>
    DLZ_LENS_TOKEN=<业务应用上报凭据>
    DLZ_LENS_MCP_READ_TOKEN=<AI 助手只读凭据>

显式将密码或上报 Token 设为空会阻止启动。将 `DLZ_LENS_MCP_READ_TOKEN=` 留空可以关闭 MCP 只读查询。自定义上报和读取 Token 不能相同。可用 `LENS_HOST_PORT`、`LENS_BIND_ADDRESS` 和 `LENS_DATA_DIR` 分别调整宿主机端口、监听地址和数据目录。跨主机访问前请配置网络访问控制与 TLS。

## 源码构建镜像

如需在宿主机运行 Maven 测试并手动打包发布镜像，在源码仓库根目录执行以下命令，再回到 deploy 使用镜像版 Compose 启动。

    mvn -Padmin -pl dlz-lens-admin -am clean package
    docker build -f deploy/Dockerfile -t dlz4/dlz-lens-admin:0.9.2 .

当前 Dockerfile 使用 dlz4/jre17。使用精简 JRE 时请确认包含 java.desktop 和 java.security.jgss 模块。

## 直接运行 JAR

设置上面的 DLZ_LENS_* 凭据环境变量后，用 Java 17 运行 java -jar dlz-lens-admin-0.9.2.jar。JAR 不会自动加载 Compose 的 .env，默认端口为 8090，数据目录相对于进程工作目录。

## 给业务应用写入构建信息

`write-lens-build.ps1` 在业务应用打包时记录代码版本，方便在 Lens 中判断 API 或 Worker 的运行现场对应哪次构建。需要 PowerShell 和 Git，业务项目必须已有提交。脚本可单独复制到流水线使用，无需在运行服务器上安装 Git。

在**业务项目根目录**执行，示例中的 `2.4.1` 是业务应用版本。将 `$lens` 改为本机 Lens 仓库路径。

```powershell
$lens = 'D:/src/dlz-lens'
mvn -B clean process-resources
if ($LASTEXITCODE -ne 0) { throw '资源处理失败' }
& "$lens/deploy/write-lens-build.ps1" -Project . -Version '2.4.1' -BuildNumber '128'
Get-Content ./target/classes/META-INF/lens-build.properties -Encoding utf8
mvn -B package
```

| 参数 | 用法 |
| --- | --- |
| `-Version` | 必填。业务版本，1 到 100 个字符，可用英文字母、数字及 `._+-` |
| `-Project` | 默认当前目录。多模块工程传入实际打包模块的目录 |
| `-Classes` | 默认 `target/classes`。相对路径以 Project 为基准，也支持绝对路径 |
| `-BuildNumber` | 可选。默认读取环境变量 `BUILD_NUMBER`。非空时最多 40 个字符，可用英文字母、数字及 `_.-` |

多模块项目可在同一轮资源处理后分别运行脚本，再统一打包。

```powershell
& "$lens/deploy/write-lens-build.ps1" -Project ./api -Version '2.4.1'
& "$lens/deploy/write-lens-build.ps1" -Project ./worker -Version '2.4.1'
```

脚本覆盖输出目录下的 `META-INF/lens-build.properties`，包含 `version`、`gitCommit`、`branch`、`dirty`、`buildNumber` 和 UTC 时间 `builtAt`。写入后不要再执行 `clean`，否则文件会被清除。可用以下命令检查最终 JAR，Spring Boot 可执行包中的路径通常以 `BOOT-INF/classes/` 开头。

```powershell
jar tf ./target/my-api-2.4.1.jar | Select-String 'META-INF/lens-build.properties'
```
