package com.dlz.lens.client.context;
import org.junit.jupiter.api.Test;
import java.util.Properties;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 构建身份测试：验证打包提交、构建号和本地脏改状态生成互不相同的 buildId 与可信度。
 */
class BuildIdentitiesTest {
    @Test void packagedCommitAndLocalChangesHaveSeparateIdentities() {
        Properties p=new Properties();
        p.setProperty("version","1.2");
        p.setProperty("gitCommit","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        p.setProperty("buildNumber","34");
        com.dlz.lens.protocol.model.BuildIdentity clean=BuildIdentities.detect("worker",null,p);
        assertEquals(System.getProperty("dlz.lens.git.commit","aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),clean.getGitCommit());
        assertTrue(clean.getBuildId().contains("+34"));
        p.setProperty("dirty","true");
        com.dlz.lens.protocol.model.BuildIdentity dirty=BuildIdentities.detect("worker",null,p);
        assertNotEquals(clean.getBuildId(),dirty.getBuildId());
        assertTrue(dirty.getConfidence()<clean.getConfidence());
    }
}
