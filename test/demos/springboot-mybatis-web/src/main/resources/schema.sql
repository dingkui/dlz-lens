-- SQLite 建表脚本（每次启动执行，用 IF NOT EXISTS / INSERT OR IGNORE 保证幂等）
CREATE TABLE IF NOT EXISTS t_user (
    id   INTEGER PRIMARY KEY,
    name TEXT,
    age  INTEGER
);
INSERT OR IGNORE INTO t_user (id, name, age) VALUES (1, 'Alice', 25);
INSERT OR IGNORE INTO t_user (id, name, age) VALUES (2, 'Bob', 30);
INSERT OR IGNORE INTO t_user (id, name, age) VALUES (3, 'Carol', 35);

CREATE TABLE IF NOT EXISTS t_product (
    id    INTEGER PRIMARY KEY,
    name  TEXT,
    price REAL,
    stock INTEGER
);
INSERT OR IGNORE INTO t_product (id, name, price, stock) VALUES (1, 'Keyboard', 199.00, 100);
INSERT OR IGNORE INTO t_product (id, name, price, stock) VALUES (2, 'Mouse', 89.00, 100);
INSERT OR IGNORE INTO t_product (id, name, price, stock) VALUES (3, 'Monitor', 899.00, 50);
INSERT OR IGNORE INTO t_product (id, name, price, stock) VALUES (4, 'Laptop', 6999.00, 20);

CREATE TABLE IF NOT EXISTS t_order (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id    INTEGER,
    amount     REAL,
    status     TEXT,
    created_at TEXT
);

CREATE TABLE IF NOT EXISTS t_order_item (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    order_id   INTEGER,
    product_id INTEGER,
    quantity   INTEGER,
    price      REAL
);

CREATE TABLE IF NOT EXISTS t_audit_log (
    id     INTEGER PRIMARY KEY AUTOINCREMENT,
    action TEXT,
    detail TEXT
);

-- ==================== 以下表模拟 dlz-admin PRD（四阶段实施规格书）中的系统管理场景 ====================

-- A.5 认证鉴权 / A.9 用户管理
CREATE TABLE IF NOT EXISTS admin_user (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    username    TEXT NOT NULL,
    password    TEXT,
    real_name   TEXT,
    status      INTEGER DEFAULT 1,
    deleted     INTEGER DEFAULT 0,
    create_time TEXT,
    update_time TEXT
);
INSERT OR IGNORE INTO admin_user (id, username, password, real_name) VALUES (1, 'admin', '{md5}admin', '管理员');
INSERT OR IGNORE INTO admin_user (id, username, password, real_name) VALUES (2, 'user', '{md5}user', '普通用户');

CREATE TABLE IF NOT EXISTS admin_role (
    id       INTEGER PRIMARY KEY AUTOINCREMENT,
    role_code TEXT,
    role_name TEXT,
    deleted  INTEGER DEFAULT 0
);
INSERT OR IGNORE INTO admin_role (id, role_code, role_name) VALUES (1, 'admin', '管理员');
INSERT OR IGNORE INTO admin_role (id, role_code, role_name) VALUES (2, 'user', '普通用户');

CREATE TABLE IF NOT EXISTS admin_user_role (
    user_id INTEGER,
    role_id INTEGER,
    PRIMARY KEY (user_id, role_id)
);
INSERT OR IGNORE INTO admin_user_role (user_id, role_id) VALUES (1, 1);
INSERT OR IGNORE INTO admin_user_role (user_id, role_id) VALUES (2, 2);

-- A.9.5 菜单管理（parent_id 树形 + deleted 逻辑删除，删除时校验子节点）
CREATE TABLE IF NOT EXISTS admin_menu (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    parent_id  INTEGER DEFAULT 0,
    name       TEXT,
    permission TEXT,
    type       TEXT,
    deleted    INTEGER DEFAULT 0,
    sort       INTEGER DEFAULT 0
);
INSERT OR IGNORE INTO admin_menu (id, parent_id, name, permission, type, sort) VALUES (1, 0, '系统管理', 'sys', 'D', 1);
INSERT OR IGNORE INTO admin_menu (id, parent_id, name, permission, type, sort) VALUES (2, 1, '用户管理', 'sys:user', 'M', 1);
INSERT OR IGNORE INTO admin_menu (id, parent_id, name, permission, type, sort) VALUES (3, 1, '角色管理', 'sys:role', 'M', 2);
INSERT OR IGNORE INTO admin_menu (id, parent_id, name, permission, type, sort) VALUES (4, 2, '新增用户', 'sys:user:add', 'B', 1);
INSERT OR IGNORE INTO admin_menu (id, parent_id, name, permission, type, sort) VALUES (5, 0, '数据管理', 'ge', 'D', 2);

CREATE TABLE IF NOT EXISTS admin_role_menu (
    role_id INTEGER,
    menu_id INTEGER,
    PRIMARY KEY (role_id, menu_id)
);
INSERT OR IGNORE INTO admin_role_menu (role_id, menu_id) VALUES (1, 1);
INSERT OR IGNORE INTO admin_role_menu (role_id, menu_id) VALUES (1, 2);
INSERT OR IGNORE INTO admin_role_menu (role_id, menu_id) VALUES (1, 3);
INSERT OR IGNORE INTO admin_role_menu (role_id, menu_id) VALUES (1, 4);

-- A.9.4 部门管理（parent_id + ancestors 双字段树形）
CREATE TABLE IF NOT EXISTS admin_dept (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    parent_id INTEGER DEFAULT 0,
    ancestors TEXT DEFAULT '0',
    name      TEXT,
    sort      INTEGER DEFAULT 0
);
INSERT OR IGNORE INTO admin_dept (id, parent_id, ancestors, name) VALUES (1, 0, '0', '总部');
INSERT OR IGNORE INTO admin_dept (id, parent_id, ancestors, name) VALUES (2, 1, '0,1', '研发部');
INSERT OR IGNORE INTO admin_dept (id, parent_id, ancestors, name) VALUES (3, 1, '0,1', '市场部');
INSERT OR IGNORE INTO admin_dept (id, parent_id, ancestors, name) VALUES (4, 2, '0,1,2', '后端组');
INSERT OR IGNORE INTO admin_dept (id, parent_id, ancestors, name) VALUES (5, 2, '0,1,2', '前端组');

-- A.9.6 字典管理（类型 + 字典项 + 缓存）；dict_code+value 唯一保证脚本幂等
CREATE TABLE IF NOT EXISTS admin_dict_type (
    id   INTEGER PRIMARY KEY AUTOINCREMENT,
    code TEXT UNIQUE,
    name TEXT
);
INSERT OR IGNORE INTO admin_dict_type (id, code, name) VALUES (1, 'user_status', '用户状态');
INSERT OR IGNORE INTO admin_dict_type (id, code, name) VALUES (2, 'order_status', '订单状态');

CREATE TABLE IF NOT EXISTS admin_dict_item (
    id        INTEGER PRIMARY KEY AUTOINCREMENT,
    dict_code TEXT,
    label     TEXT,
    value     TEXT,
    sort      INTEGER DEFAULT 0,
    status    INTEGER DEFAULT 1,
    UNIQUE (dict_code, value)
);
INSERT OR IGNORE INTO admin_dict_item (dict_code, label, value, sort) VALUES ('user_status', '启用', '1', 1);
INSERT OR IGNORE INTO admin_dict_item (dict_code, label, value, sort) VALUES ('user_status', '禁用', '0', 2);
INSERT OR IGNORE INTO admin_dict_item (dict_code, label, value, sort) VALUES ('order_status', '已创建', 'CREATED', 1);
INSERT OR IGNORE INTO admin_dict_item (dict_code, label, value, sort) VALUES ('order_status', '已取消', 'CANCELLED', 2);

-- A.4.1 API 异步日志（trace_id + result_status + error_msg）
CREATE TABLE IF NOT EXISTS admin_api_log (
    id            INTEGER PRIMARY KEY AUTOINCREMENT,
    trace_id      TEXT,
    request_uri   TEXT,
    request_method TEXT,
    client_ip     TEXT,
    params        TEXT,
    result_status INTEGER,
    error_msg     TEXT,
    cost_ms       INTEGER,
    create_time   TEXT
);

-- A.7 AI 对话历史（SSE 流式 + 异步保存 + token 计数）
CREATE TABLE IF NOT EXISTS admin_chat_history (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    session_id TEXT,
    role       TEXT,
    content    TEXT,
    tokens     INTEGER,
    create_time TEXT
);

-- A.6.1 Ge 模式：admin_code 配置动态表映射；code_key 唯一保证脚本幂等
CREATE TABLE IF NOT EXISTS admin_code (
    id         INTEGER PRIMARY KEY AUTOINCREMENT,
    code_key   TEXT UNIQUE,
    table_name TEXT,
    name       TEXT
);
INSERT OR IGNORE INTO admin_code (code_key, table_name, name) VALUES ('todo', 'business_todo', '待办事项');
INSERT OR IGNORE INTO admin_code (code_key, table_name, name) VALUES ('employee', 'business_employee', '员工');

-- A.6.1 Ge 动态业务表（通过 /api/ge/{code} CRUD）；title 唯一保证脚本幂等
CREATE TABLE IF NOT EXISTS business_todo (
    id     INTEGER PRIMARY KEY AUTOINCREMENT,
    title  TEXT UNIQUE,
    done   INTEGER DEFAULT 0
);
INSERT OR IGNORE INTO business_todo (title, done) VALUES ('体验 dlz-lens 故事回放', 0);
INSERT OR IGNORE INTO business_todo (title, done) VALUES ('写验收清单', 0);

CREATE TABLE IF NOT EXISTS business_employee (
    id       INTEGER PRIMARY KEY AUTOINCREMENT,
    name     TEXT,
    dept_id  INTEGER,
    salary   REAL
);
