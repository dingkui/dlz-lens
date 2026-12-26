package com.dlz.lens.admin.workspace;

import com.dlz.lens.admin.model.SqlRecord;
import com.dlz.lens.protocol.model.ExecuteType;
import com.dlz.lens.protocol.model.SqlParameter;
import org.junit.jupiter.api.Test;

import java.sql.DriverManager;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CaseSqlTest {
    @Test void rendersEveryBatchBindingAndNeverSubstitutesOnlyTheLastOne() throws Exception {
        SqlRecord row = new SqlRecord();
        row.setType(ExecuteType.INSERT);
        row.setSql("insert into orders values (?, ?, ?) /* batch */");
        row.setParameters(List.of(new SqlParameter("1", "Long"), new SqlParameter("O'Brien?", "String"),
                new SqlParameter(null, "null"), new SqlParameter("2", "Long"),
                new SqlParameter("测试", "String"), new SqlParameter("12.34", "BigDecimal")));
        assertThat(CaseSql.capture(row).sql()).isNull();
        row.addTag("JDBC_BATCH_SIZE=2");
        String script = CaseSql.capture(row).sql();
        assertThat(script).contains("1, 'O''Brien?', NULL", "2, '测试', 12.34");
        try (var db = DriverManager.getConnection("jdbc:h2:mem:timeline"); var statement = db.createStatement()) {
            statement.execute("create table orders(id bigint, name varchar, price decimal(10,2))");
            statement.execute(script);
            try (var result = statement.executeQuery("select * from orders order by id")) {
                assertThat(result.next()).isTrue();
                assertThat(result.getString("name")).isEqualTo("O'Brien?");
                assertThat(result.getObject("price")).isNull();
                assertThat(result.next()).isTrue();
                assertThat(result.getString("name")).isEqualTo("测试");
                assertThat(result.getBigDecimal("price")).isEqualByComparingTo("12.34");
            }
        }
        row.setSuccess(false);
        assertThat(CaseSql.capture(row).sql()).isNull();
    }
}
