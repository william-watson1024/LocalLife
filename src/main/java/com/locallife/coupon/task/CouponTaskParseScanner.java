package com.locallife.coupon.task;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 解析阶段定位源文件并决定扫描行数上限。
 * <p>
 * 任务表只存存储目录下的文件名，V1/V2 的行数上限又不一样；
 * 集中在这里，解析流程只关心「扫描出多少有效/非法行」。
 */
@Component
@RequiredArgsConstructor
public class CouponTaskParseScanner {

    private final CouponTaskExcelService excelService;
    private final CouponTaskProperties properties;

    CouponTaskExcelService.ScanResult scan(CouponTask task) {
        Path file = Paths.get(properties.getStorageDir()).toAbsolutePath().normalize()
                .resolve(task.getSourceFile());
        return excelService.scan(file, maxRows());
    }

    private int maxRows() {
        return "v1".equalsIgnoreCase(properties.getEngine())
                ? properties.getV1MaxUsers() : properties.getMaxUsers();
    }
}
