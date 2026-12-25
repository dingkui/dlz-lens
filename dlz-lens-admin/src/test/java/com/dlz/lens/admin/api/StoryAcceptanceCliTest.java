package com.dlz.lens.admin.api;

import com.dlz.lens.protocol.model.BuildIdentity;
import com.dlz.lens.admin.analysis.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Collections;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 验收 CLI 测试：验证消费导出快照并输出 CI 报告与退出码、回归失败且缺失证据不判通过、拒绝误覆盖输入文件。
 */
class StoryAcceptanceCliTest {
    @TempDir Path directory;
    @Test void consumesExportedSnapshotAndEmitsCiReportWithExitCode() throws Exception {
        StoryCatalog catalog = new StoryCatalog(); catalog.observe(observation("before", 10), "n1"); catalog.observe(observation("after", 10), "n1");
        String[] args = files(catalog);
        assertEquals(0, StoryAcceptanceCli.run(args));
        assertEquals("PASS", new ObjectMapper().readTree(Files.readAllBytes(directory.resolve("report.json"))).get("status").asText());
    }
    @Test void failsRegressionAndDoesNotPassMissingEvidence() throws Exception {
        StoryCatalog catalog = new StoryCatalog(); catalog.observe(observation("before", 10), "n1"); catalog.observe(observation("after", 100), "n1");
        assertEquals(2, StoryAcceptanceCli.run(files(catalog)));
        assertEquals(3, StoryAcceptanceCli.run(files(new StoryCatalog())));
    }
    @Test void rejectsAccidentalInputOverwrite() throws Exception {
        String[] args = files(new StoryCatalog()); byte[] original = Files.readAllBytes(directory.resolve("catalog.json")); args[2] = args[0];
        assertEquals(64, StoryAcceptanceCli.run(args)); assertArrayEquals(original, Files.readAllBytes(directory.resolve("catalog.json")));
    }
    private String[] files(StoryCatalog catalog) throws Exception {
        ObjectMapper mapper = new ObjectMapper(); Path snapshot = directory.resolve("catalog.json"), rules = directory.resolve("rules.json"), report = directory.resolve("report.json");
        mapper.writeValue(snapshot.toFile(), catalog.snapshot()); StoryAcceptanceRequest request = new StoryAcceptanceRequest(); request.setBeforeBuildId("before"); request.setAfterBuildId("after"); request.setMinSamples(1); mapper.writeValue(rules.toFile(), request);
        return new String[]{snapshot.toString(), rules.toString(), report.toString()};
    }
    private StoryObservation observation(String buildId, long duration) {
        StoryObservation result = new StoryObservation(); result.setStoryInstanceId(buildId); result.setFamilyId("family"); result.setFamilyKey("app|HTTP|GET|/orders|Controller.list"); result.setStoryTypeId("type"); result.setCanonicalTokens(Collections.singletonList("LANE:main"));
        result.setBaselineEligible(true); result.setDurationMs(duration); result.setObservedAt(System.currentTimeMillis()); result.setScenario("list"); result.setInputLabel("small"); result.setEnvironment("ci");
        BuildIdentity build = new BuildIdentity(); build.setBuildId(buildId); build.setAppName("app"); build.setEnvironment("ci"); result.setBuildIdentity(build); return result;
    }
}
