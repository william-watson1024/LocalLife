package com.locallife.settlement.support;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 结算导出目录守卫的单元测试：文件名格式、路径拼接，以及 `storedFile` 的**目录逃逸防护**。
 * <p>
 * 这是安全边界的最后一道兜底（下载接口把 DB 里的 file_path 直接交给它），因此矩阵重点锁死：
 * `../` 穿越、目录外绝对路径、**相似前缀目录（export vs export-evil）**、非法路径字符全部返回 null；
 * 只有规范化后确实落在 `exportDir` 之内的绝对路径才放行。全部用真实文件系统（@TempDir），不 mock。
 */
class SettlementExportDirectoryTest {

    private SettlementExportDirectory directory;

    @TempDir
    Path exportDir;

    @TempDir
    Path otherDir;

    @BeforeEach
    void setUp() throws IOException {
        directory = new SettlementExportDirectory();
        ReflectionTestUtils.setField(directory, "exportDir", exportDir.toString());
        Files.createDirectories(exportDir.resolve("sub"));
    }

    // ------------------------------------------------------------- storedFile

    @Test
    @DisplayName("S-1 目录内正常文件：返回非 null，且等于 exportDir/a.xlsx 的绝对路径")
    void storedFileAcceptsFileInsideExportDir() throws IOException {
        Path file = Files.writeString(exportDir.resolve("a.xlsx"), "xlsx");

        Path stored = directory.storedFile(exportDir.resolve("a.xlsx").toString());

        assertEquals(exportDir.toAbsolutePath().normalize().resolve("a.xlsx"), stored);
        assertEquals(file.toAbsolutePath().normalize(), stored);
        assertTrue(stored.startsWith(exportDir.toAbsolutePath().normalize()));
    }

    @Test
    @DisplayName("S-2 子目录内的文件同样放行：exportDir/sub/b.xlsx")
    void storedFileAcceptsNestedPath() {
        Path stored = directory.storedFile(exportDir.resolve("sub").resolve("b.xlsx").toString());

        assertEquals(exportDir.toAbsolutePath().normalize().resolve("sub").resolve("b.xlsx"), stored);
        assertTrue(stored.startsWith(exportDir.toAbsolutePath().normalize()));
    }

    @Test
    @DisplayName("S-3 内部点段（sub/../a.xlsx）规范化后仍在内：放行")
    void storedFileAcceptsInnerDotSegments() {
        Path raw = exportDir.resolve("sub").resolve("..").resolve("a.xlsx");

        Path stored = directory.storedFile(raw.toString());

        assertEquals(exportDir.toAbsolutePath().normalize().resolve("a.xlsx"), stored);
    }

    @Test
    @DisplayName("S-4 上一级穿越：exportDir/../outside.txt → null（normalize 后已跳出）")
    void storedFileRejectsParentTraversal() {
        String raw = exportDir.resolve("..").resolve("outside.txt").toString();

        assertNull(directory.storedFile(raw));
    }

    @Test
    @DisplayName("S-5 深层穿越：exportDir/../../etc/passwd → null")
    void storedFileRejectsDeepTraversal() {
        String raw = exportDir.resolve("..").resolve("..").resolve("etc").resolve("passwd").toString();

        assertNull(directory.storedFile(raw));
    }

    @Test
    @DisplayName("S-6 目录外绝对路径：另一个临时目录下的文件 → null")
    void storedFileRejectsOutsideAbsolutePath() throws IOException {
        Path outside = Files.writeString(otherDir.resolve("outside.xlsx"), "xlsx");

        assertNull(directory.storedFile(outside.toString()));
        assertNotEquals(exportDir.toAbsolutePath().normalize(),
                outside.toAbsolutePath().normalize().getParent());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    @DisplayName("S-7 null/空串/全空白：一律 null，不抛异常")
    void storedFileRejectsBlankPaths(String rawPath) {
        assertNull(directory.storedFile(rawPath));
    }

    @Test
    @DisplayName("S-8 相似前缀目录逃逸：export 与 export-evil 不能因为字符串前缀相同而放行")
    void storedFileRejectsSiblingDirectoryWithSamePrefix() throws IOException {
        Path exportRoot = Files.createDirectories(exportDir.resolve("export"));
        Path evilRoot = Files.createDirectories(exportDir.resolve("export-evil"));
        Files.writeString(evilRoot.resolve("a.xlsx"), "xlsx");
        ReflectionTestUtils.setField(directory, "exportDir", exportRoot.toString());

        String evil = evilRoot.resolve("a.xlsx").toString();

        assertTrue(evil.startsWith(exportRoot.toString()), "构造前提：字符串前缀确实相同");
        assertNull(directory.storedFile(evil), "Path.startsWith 按路径段比较，相似前缀必须拒绝");
    }

    @ParameterizedTest(name = "rawPath={0}")
    @ValueSource(strings = {"\u0000", "a\u0000b.xlsx", "sub/\u0000.xlsx"})
    @DisplayName("S-9 非法路径字符（含 NUL）：返回 null，不抛异常")
    void storedFileRejectsInvalidPathCharacters(String rawPath) {
        assertNull(directory.storedFile(rawPath));
    }

    // ---------------------------------------------------------------- resolve

    @Test
    @DisplayName("S-10 resolve 拼出的路径落在 exportDir 下")
    void resolveBuildsPathUnderExportDir() {
        Path resolved = directory.resolve("a.xlsx");

        assertEquals(exportDir.toAbsolutePath().normalize().resolve("a.xlsx"), resolved);
        assertTrue(resolved.startsWith(exportDir.toAbsolutePath().normalize()));
    }

    @Test
    @DisplayName("S-11 resolve 保留传入的相对子路径（不越界、不 normalize 掉文件名）")
    void resolveKeepsRelativeSubPath() {
        Path resolved = directory.resolve("sub/b.xlsx");

        assertTrue(resolved.startsWith(exportDir.toAbsolutePath().normalize()));
        assertEquals(exportDir.toAbsolutePath().normalize().resolve("sub").resolve("b.xlsx"), resolved);
    }

    // --------------------------------------------------------------- fileName

    @Test
    @DisplayName("S-12 fileName 格式：结算账单-yyyyMMddHHmmss-taskNo.xlsx")
    void fileNameFormatsTimestampAndTaskNo() {
        assertEquals("结算账单-20261209070503-T1.xlsx",
                directory.fileName("T1", LocalDateTime.of(2026, 12, 9, 7, 5, 3)));
    }

    @Test
    @DisplayName("S-13 fileName 个位补零：2026-01-02 03:04:05 → 20260102030405")
    void fileNamePadsSingleDigitFields() {
        String name = directory.fileName("T20260102030405", LocalDateTime.of(2026, 1, 2, 3, 4, 5));

        assertEquals("结算账单-20260102030405-T20260102030405.xlsx", name);
        assertFalse(name.contains("2026-1-2"), "不得出现未补零的日期");
        assertTrue(name.endsWith(".xlsx"));
    }

    @Test
    @DisplayName("S-14 fileName 结果可直接被 resolve 接受，且不越界")
    void fileNameResultResolvesInsideExportDir() {
        String name = directory.fileName("T9", LocalDateTime.of(2026, 12, 9, 0, 0, 0));

        Path resolved = directory.resolve(name);

        assertEquals("结算账单-20261209000000-T9.xlsx", name);
        assertTrue(resolved.startsWith(exportDir.toAbsolutePath().normalize()));
        assertEquals(exportDir.toAbsolutePath().normalize().resolve(name), resolved);
    }
}
