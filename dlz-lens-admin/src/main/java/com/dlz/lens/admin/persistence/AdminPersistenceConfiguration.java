package com.dlz.lens.admin.persistence;

import lombok.Getter;

import com.dlz.lens.admin.config.LensAdminProperties;
import com.dlz.lens.admin.ingestion.AdminEventProcessor;
import com.dlz.lens.admin.ingestion.AdminIngestionConfiguration;

import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.*;

import javax.sql.DataSource;

/** Attaches Admin query and story persistence to its normal DataSource. */
@Configuration
@AutoConfigureAfter(AdminIngestionConfiguration.class)
@ConditionalOnBean(AdminEventProcessor.class)
@ConditionalOnClass(EvidenceDatabase.class)
@EnableConfigurationProperties(LensAdminProperties.class)
public class AdminPersistenceConfiguration {
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(
            prefix = "dlz.lens.storage",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    @ConditionalOnMissingBean(EvidencePersistence.class)
    public EvidencePersistence dlzConsolePersistenceAttachment(
            AdminEventProcessor collector,
            LensAdminProperties properties,
            DataSource source,
            com.dlz.db.core.DlzDbAdapter adapter)
            throws Exception {
        var config=properties.getStorage();
        SplitJournal split=config.isSplit()?new SplitJournal(config):null;
        try {
            EvidenceDatabase database = new EvidenceDatabase(source, config.getType(),split);
            return new EvidencePersistence(database, collector, properties);
        } catch (Exception error) {
            if(split!=null) split.close();
            throw error;
        }
    }

    @Bean
    @ConditionalOnMissingBean(StoryStoreAttachment.class)
    public StoryStoreAttachment dlzStoryStoreAttachment(
            AdminEventProcessor collector,
            LensAdminProperties properties,
            org.springframework.beans.factory.ObjectProvider<EvidencePersistence> attachment)
            throws Exception {
        EvidencePersistence persistence = attachment.getIfAvailable();
        if (persistence == null
                || !properties.isStoryEnabled()
                || !properties.isStoryPersistenceEnabled()) return new StoryStoreAttachment(false);
        CatalogRepository store =
                new CatalogRepository(
                        persistence.getDatabase(),
                        properties.getMaxStoryTypes(),
                        properties.getMaxStoryRevisions(),
                        properties.getStoryRetentionDays());
        store.load();
        collector.setStoryStore(store);
        return new StoryStoreAttachment(true);
    }

    private static boolean hasText(String value) {
        return value != null && !value.trim().isEmpty();
    }

    public static final class StoryStoreAttachment {
        @Getter private final boolean attached;

        StoryStoreAttachment(boolean attached) {
            this.attached = attached;
        }

    }
}
