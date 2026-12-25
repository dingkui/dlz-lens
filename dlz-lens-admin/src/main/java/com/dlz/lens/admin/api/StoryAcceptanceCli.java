package com.dlz.lens.admin.api;

import com.dlz.lens.admin.analysis.*;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Story 验收离线 CLI：供 CI 使用，无需启动应用、连接数据库或访问网络即可复现验收报告。
 *
 * <p>用法：通过 main 传入参数文件/输入输出路径，解析验收请求后调用 StoryAcceptanceService 并输出报告与退出码。</p>
 */
public final class StoryAcceptanceCli {
    private StoryAcceptanceCli() {}
    public static void main(String[] args) { System.exit(run(args)); }
    public static int run(String[] args) {
        if (args.length != 3) {
            System.err.println("Usage: StoryAcceptanceCli <catalog-snapshot.json> <rules.json> <report.json>");
            return 64;
        }
        try {
            ObjectMapper mapper = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
            Path catalogPath = Paths.get(args[0]), rulePath = Paths.get(args[1]), outputPath = Paths.get(args[2]);
            if (catalogPath.toAbsolutePath().normalize().equals(outputPath.toAbsolutePath().normalize())
                    || rulePath.toAbsolutePath().normalize().equals(outputPath.toAbsolutePath().normalize())) {
                throw new IllegalArgumentException("Report path must not overwrite input files");
            }
            StoryCatalogSnapshot snapshot = mapper.readValue(Files.readAllBytes(catalogPath), StoryCatalogSnapshot.class);
            StoryAcceptanceRequest request = mapper.readValue(Files.readAllBytes(rulePath), StoryAcceptanceRequest.class);
            StoryCatalog catalog = new StoryCatalog(); catalog.restore(snapshot);
            StoryAcceptanceReport report = new StoryAcceptanceService().evaluate(catalog, request);
            mapper.writerWithDefaultPrettyPrinter().writeValue(outputPath.toFile(), report);
            System.out.println("Lens acceptance " + report.getStatus() + ": " + outputPath.toAbsolutePath());
            return "PASS".equals(report.getStatus()) ? 0 : "FAIL".equals(report.getStatus()) ? 2 : 3;
        } catch (Exception failure) {
            System.err.println("Lens acceptance failed to run: " + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            return 64;
        }
    }
}
