package com.dlz.lens.admin.persistence;

import com.dlz.lens.admin.config.LensAdminProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/**
 * Admin 数据源配置：创建 Admin 专属 DataSource Bean（用于文档存储与故事目录持久化），与业务应用数据源隔离。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LensAdminProperties.class)
public class AdminDataSourceConfiguration {
    @Bean
    @ConditionalOnMissingBean(DataSource.class)
    public DataSource lensAdminDataSource(LensAdminProperties properties) throws Exception {
        LensAdminProperties.StorageProperties c = properties.getStorage();
        DriverManagerDataSource source = new DriverManagerDataSource();
        String url = c.getJdbcUrl();
        if(c.isSplit()) {
            if(!"sqlite".equals(c.getType()) || !"sqlite".equals(c.getMain().getType())
                    || !"sqlite".equals(c.getEvents().getType()) || url!=null && !url.isBlank()
                    || c.getEvents().getReaderThreads()<1 || c.getEvents().getReaderThreads()>2
                    || c.getEvents().getWriterThreads()!=1 || c.getEvents().getRetentionDays()<1
                    || c.getEvents().capacity()<=0)
                throw new IllegalArgumentException("split requires SQLite, one writer, one or two readers and positive retention");
            Path main=Path.of(c.getMain().getPath()).toAbsolutePath().normalize();
            Path events=Path.of(c.getEvents().getPath()).toAbsolutePath().normalize();
            LensStorePair.prepare(main,events);
            url="jdbc:sqlite:"+main.toUri();
        }
        if (url == null || url.trim().isEmpty()) {
            Path file = Paths.get(c.getPath()).toAbsolutePath();
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            url = "jdbc:sqlite:" + file;
        }
        source.setUrl(url);
        if (c.getDriverClassName() != null) source.setDriverClassName(c.getDriverClassName());
        else if (url.startsWith("jdbc:sqlite:")) source.setDriverClassName("org.sqlite.JDBC");
        if (c.getUsername() != null) source.setUsername(c.getUsername());
        if (c.getPassword() != null) source.setPassword(c.getPassword());
        if (url.startsWith("jdbc:sqlite:")) {
            Properties settings = new Properties();
            settings.setProperty("busy_timeout", "5000");
            settings.setProperty("journal_mode", "WAL");
            source.setConnectionProperties(settings);
        }
        return source;
    }
}
