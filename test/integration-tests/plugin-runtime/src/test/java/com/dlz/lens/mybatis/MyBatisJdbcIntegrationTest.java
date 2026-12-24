package com.dlz.lens.mybatis;

import com.dlz.lens.testing.RecordingRuntime;
import com.dlz.lens.client.config.CaptureConfig;
import com.dlz.lens.protocol.plugin.CaptureRecord;
import com.dlz.lens.client.context.RuntimeTraceContext;
import com.dlz.lens.jdbc.proxy.ProxyDataSource;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MyBatisJdbcIntegrationTest {

    interface UserMapper {
        @Select("select name from lens_user where id = #{id}")
        String findName(@Param("id") int id);
    }

    interface ProviderMapper {
        @SelectProvider(type = UserSqlProvider.class, method = "findNameSql")
        String findName(@Param("id") int id);
    }

    public static class UserSqlProvider {
        public static String findNameSql() { return "select name from lens_user where id = #{id}"; }
    }

    interface BatchMapper {
        @Insert("insert into lens_batch(id, name) values(#{id}, #{name})")
        int insert(@Param("id") int id, @Param("name") String name);
    }

    @Test
    void enrichesTheSingleJdbcRecordWithMapperLocation() throws Exception {
        JdbcDataSource raw = new JdbcDataSource();
        raw.setURL("jdbc:h2:mem:lens_mybatis;DB_CLOSE_DELAY=-1");
        try (Connection connection = raw.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("create table lens_user(id int primary key, name varchar(50))");
            statement.execute("insert into lens_user(id, name) values (1, 'Alice')");
        }

        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        collector.start();
        RuntimeTraceContext.bind(new RuntimeTraceContext("mybatis-story"));
        try {
            DataSource traced = ProxyDataSource.wrap(raw, collector);
            Environment environment = new Environment("test", new JdbcTransactionFactory(), traced);
            Configuration configuration = new Configuration(environment);
            configuration.addMapper(UserMapper.class);
            configuration.addInterceptor(new MyBatisSqlInterceptor());
            SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(configuration);

            try (SqlSession session = factory.openSession()) {
                assertEquals("Alice", session.getMapper(UserMapper.class).findName(1));
            }

            CaptureRecord record = awaitOnlyCaptureRecord(collector);
            assertEquals("mybatis-story", record.getTraceId());
            assertNotNull(record.getMapperLocation());
            assertEquals(UserMapper.class.getName(), record.getMapperLocation().getMapperInterface());
            assertEquals("findName", record.getMapperLocation().getMapperMethod());
            assertNotNull(record.getMapperLocation().getMapperMethodDescriptor());
            assertTrue(record.getMapperLocation().getMapperLineNumber() > 0);
            assertEquals("ANNOTATION", record.getMapperLocation().getDefinitionKind());
        } finally {
            RuntimeTraceContext.unbind();
            collector.stop();
        }
    }

    @Test
    void indexesProviderAndPreservesMapperForBatchFlush() throws Exception {
        JdbcDataSource raw = new JdbcDataSource();
        raw.setURL("jdbc:h2:mem:lens_mybatis_batch;DB_CLOSE_DELAY=-1");
        try (Connection connection = raw.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("create table lens_batch(id int primary key, name varchar(50))");
        }
        RecordingRuntime collector = new RecordingRuntime(new CaptureConfig());
        collector.start();
        RuntimeTraceContext.bind(new RuntimeTraceContext("batch-story"));
        try {
            DataSource traced = ProxyDataSource.wrap(raw, collector);
            Configuration configuration = new Configuration(
                    new Environment("test", new JdbcTransactionFactory(), traced));
            configuration.addMapper(ProviderMapper.class);
            configuration.addMapper(BatchMapper.class);
            MyBatisSqlInterceptor interceptor = new MyBatisSqlInterceptor();
            configuration.addInterceptor(interceptor);
            assertEquals("PROVIDER", interceptor.resolveMapperLocation(configuration.getMappedStatement(
                    ProviderMapper.class.getName() + ".findName")).getDefinitionKind());
            assertEquals(UserSqlProvider.class.getName(), interceptor.resolveMapperLocation(configuration.getMappedStatement(
                    ProviderMapper.class.getName() + ".findName")).getProviderClass());

            SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(configuration);
            try (SqlSession session = factory.openSession(ExecutorType.BATCH)) {
                session.getMapper(BatchMapper.class).insert(1, "one");
                session.getMapper(BatchMapper.class).insert(2, "two");
                session.commit();
            }
            CaptureRecord record = awaitOperation(collector, "INSERT");
            assertNotNull(record.getMapperLocation());
            assertEquals(BatchMapper.class.getName(), record.getMapperLocation().getMapperInterface());
            assertEquals("insert", record.getMapperLocation().getMapperMethod());
        } finally {
            RuntimeTraceContext.unbind();
            collector.stop();
        }
    }

    private CaptureRecord awaitOperation(RecordingRuntime collector, String operation) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do {
            List<CaptureRecord> matches = collector.getEvidence().getLatest(20).stream()
                    .filter(record -> operation.equals(record.getOperationType())).collect(Collectors.toList());
            if (!matches.isEmpty()) return matches.get(0);
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("missing operation " + operation);
    }

    private CaptureRecord awaitOnlyCaptureRecord(RecordingRuntime collector) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        List<CaptureRecord> sqlRecords;
        do {
            sqlRecords = collector.getEvidence().getLatest(10).stream()
                    .filter(record -> "SELECT".equals(record.getOperationType()))
                    .collect(Collectors.toList());
            if (!sqlRecords.isEmpty()) break;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        assertEquals(1, sqlRecords.size(), "MyBatis must enrich the JDBC SQL record instead of recording SQL twice");
        return sqlRecords.get(0);
    }
}
