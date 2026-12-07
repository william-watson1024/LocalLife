package com.locallife;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * 架构门禁：2A 零循环依赖 + 2B 严格单向分层。
 *
 * <p>2C（单类出度 / import 上限）由 {@code config/pmd-ruleset.xml} 的
 * {@code CouplingBetweenObjects} 与 {@code ExcessiveImports} 负责。
 *
 * <p>本文件是门禁规则本身，不是业务测试：修改规则、阈值或切片范围来让检查变绿，
 * 等同于关闭门禁。修复违规只能改业务代码的结构。
 */
@AnalyzeClasses(
        packages = "com.locallife",
        importOptions = {ImportOption.DoNotIncludeTests.class, ImportOption.DoNotIncludeJars.class})
class ArchitectureGuardTest {

    /**
     * 2A：按一级业务包切片（com.locallife.&lt;module&gt;），模块之间不允许出现任何循环依赖。
     */
    @ArchTest
    static final ArchRule businessModulesMustBeFreeOfCycles = slices()
            .matching("com.locallife.(*)..")
            .should().beFreeOfCycles()
            .because("2A 零循环依赖：模块之间只允许单向依赖，公共逻辑应抽到独立模块");

    /**
     * 2B：Controller -&gt; Service -&gt; Repository/Mapper 单向调用。
     *
     * <p>只比较这三层之间的依赖：Controller 不得绕过 Service 直接访问 Mapper，
     * Service 不得反向依赖 Controller，Mapper 不得依赖 Service/Controller。
     * job、listener、config 等层外协作者不在此规则约束范围内。
     */
    @ArchTest
    static final ArchRule strictControllerServiceRepositoryLayering = layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            .layer("Controller").definedBy("..controller..")
            .layer("Service").definedBy("..service..")
            .layer("Repository").definedBy("..mapper..", "..repository..")
            .whereLayer("Controller").mayNotBeAccessedByAnyLayer()
            .whereLayer("Service").mayOnlyBeAccessedByLayers("Controller")
            .whereLayer("Repository").mayOnlyBeAccessedByLayers("Service")
            .because("2B 严格分层：Controller -> Service -> Repository/Mapper 单向调用，禁止跨层与反向依赖");
}
