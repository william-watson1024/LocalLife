package com.locallife.settlement.support;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 结算导出文件的目录策略：文件名、落盘路径与下载前的目录校验。
 * <p>
 * 导出目录由 {@code settlement.export-dir} 配置，默认在系统临时目录下；
 * 容器/系统清理后旧任务下载会 404。数据库里的 {@code file_path} 由本服务写入，
 * 下载时仍做一次前缀校验，防止历史脏数据或手工改库把任意文件带进下载响应。
 * <p>
 * 创建/查询任务（{@code SettlementExportTaskService}）与 worker
 * （{@code SettlementExportWorker}）共用这一份路径规则，避免两处各自拼目录。
 */
@Component
public class SettlementExportDirectory {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    /** 导出目录：默认在系统临时目录下。 */
    @Value("${settlement.export-dir:${java.io.tmpdir}/locallife-settlement-exports}")
    private String exportDir;

    /** 导出文件名：结算账单-yyyyMMddHHmmss-{taskNo}.xlsx。 */
    public String fileName(String taskNo, LocalDateTime now) {
        return "结算账单-" + now.format(FILE_TIME) + "-" + taskNo + ".xlsx";
    }

    /** 导出目录内的绝对路径；调用方负责先建目录。 */
    public Path resolve(String fileName) {
        return exportDirPath().resolve(fileName);
    }

    /**
     * 只认导出目录内的文件路径：数据库里的路径由本服务写入，仍然做一次前缀校验，
     * 防止历史脏数据或手工改库把任意文件带进下载响应。非法路径返回 null。
     */
    public Path storedFile(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        try {
            Path path = Paths.get(rawPath).toAbsolutePath().normalize();
            return path.startsWith(exportDirPath()) ? path : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Path exportDirPath() {
        return Paths.get(exportDir).toAbsolutePath().normalize();
    }
}
