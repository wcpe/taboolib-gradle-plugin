package io.izzel.taboolib.gradle;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

/** 通过真实插件与依赖子工程验证缓存，不依赖测试框架或远端业务依赖。 */
public final class TabooLibCacheFunctionalTest {

    public static void main(String[] args) throws Exception {
        Path root = new File(args[0]).toPath().resolve(UUID.randomUUID().toString());
        Files.createDirectories(root);
        if (args.length > 1 && "kotlin-runtime".equals(args[1])) {
            requireSharedKotlinPackaging(root);
            return;
        }
        if (args.length > 1 && "shared-ioc".equals(args[1])) {
            requireSharedExternalIocPackaging(root);
            return;
        }
        if (args.length > 1 && "settings".equals(args[1])) {
            TabooLibSettingsFunctionalTest.runAll(root);
            return;
        }
        TabooLibPackagingFunctionalTest.runAll(root);
        if (args.length > 1 && "packaging".equals(args[1])) return;
        TabooLibSettingsFunctionalTest.runAll(root);
        requireLateArchiveCustomization(root);
        requireExplicitExternalInJar(root);
        requireInPlaceRewrite(root);
        requireIsolatedSubprojectDeleteCode(root);
        requireRepositoryOrder(root, args[0]);
        requireEarlyJarRealization(root, args[0]);
        requireSubprojectLeanPath(root, args[0]);
        requireConfigureOnDemand(root, args[0]);
        requireSharedExternalIocPackaging(root);
        write(root, "settings.gradle", "rootProject.name = 'cache-fixture'\ninclude 'library'\n"
                + "buildCache { local { directory = file('local-build-cache') } }\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n");
        write(root, "build.gradle", buildScript("第一版描述", ""));
        write(root, "library/build.gradle", "plugins { id 'java-library' }\n");
        write(root, "library/src/main/resources/library.txt", "依赖初始内容\n");
        write(root, "src/main/java/fixture/before/Example.java",
                "package fixture.before; public class Example { public static String value() { return \"正常重定位\"; } }\n");
        for (int i = 0; i < 100; i++) {
            write(root, "src/main/resources/data/entry-" + i + ".txt", "资源 " + i + "\n");
        }

        BuildResult first = run(root, "assemble");
        require(first.getOutput().contains("Configuration cache entry stored"), "首次构建未保存配置缓存", first);
        Path jar = root.resolve("build/libs/cache-fixture-1.0.jar");
        requireEntry(jar, "plugin.yml", "第一版描述");
        requireEntry(jar, "library.txt", "依赖初始内容");
        requireRelocatedClass(jar);
        byte[] initial = Files.readAllBytes(jar);

        BuildResult second = run(root, "assemble");
        require(second.getOutput().contains("Reusing configuration cache"), "二次构建未复用配置缓存", second);
        requireOutcome(second, ":jar", TaskOutcome.UP_TO_DATE);
        require(Arrays.equals(initial, Files.readAllBytes(jar)), "无改动构建改变了最终 JAR", second);

        BuildResult forced = run(root, "assemble", "--rerun-tasks");
        require(Arrays.equals(initial, Files.readAllBytes(jar)), "相同输入重复构建的 JAR 字节不稳定", forced);
        run(root, "clean");
        BuildResult restored = run(root, "assemble");
        requireOutcome(restored, ":jar", TaskOutcome.FROM_CACHE);
        requireEntry(jar, "plugin.yml", "第一版描述");

        write(root, "library/src/main/resources/library.txt", "依赖更新内容\n");
        BuildResult changedDependency = run(root, "assemble");
        require(changedDependency.getOutput().contains("Reusing configuration cache"), "依赖产物变化污染了配置缓存", changedDependency);
        requireOutcome(changedDependency, ":jar", TaskOutcome.SUCCESS);
        requireEntry(jar, "library.txt", "依赖更新内容");
        requireOutcome(run(root, "assemble"), ":jar", TaskOutcome.UP_TO_DATE);

        write(root, "build.gradle", buildScript("第二版描述", ""));
        BuildResult changedDescription = run(root, "assemble");
        requireOutcome(changedDescription, ":jar", TaskOutcome.SUCCESS);
        requireEntry(jar, "plugin.yml", "第二版描述");
        requireOutcome(run(root, "taboolibMainTask"), ":jar", TaskOutcome.UP_TO_DATE);

        write(root, "build.gradle", buildScript("分类产物", "classifier = 'relocated'"));
        run(root, "assemble");
        Path classifiedJar = root.resolve("build/libs/cache-fixture-1.0-relocated.jar");
        requireEntry(classifiedJar, "plugin.yml", "分类产物");
        requireRelocatedClass(classifiedJar);

        write(root, "src/main/resources/broken.class", "损坏的字节码");
        BuildResult malformed = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments("assemble", "--configuration-cache", "--configuration-cache-problems=fail", "--offline").buildAndFail();
        requireOutcome(malformed, ":jar", TaskOutcome.FAILED);
        Files.delete(root.resolve("src/main/resources/broken.class"));
        run(root, "assemble");
        requireRelocatedClass(classifiedJar);
        requireOutcome(run(root, "assemble"), ":jar", TaskOutcome.UP_TO_DATE);
        Files.delete(classifiedJar);
        BuildResult missingOutput = run(root, "assemble");
        require(missingOutput.task(":jar").getOutcome() != TaskOutcome.UP_TO_DATE, "删除分类产物后任务未恢复输出", missingOutput);
        requireEntry(classifiedJar, "plugin.yml", "分类产物");

        write(root, "build.gradle", buildScript("禁用验证", "")
                + "afterEvaluate { tasks.named('taboolibMainTask') { enabled = false } }\n");
        run(root, "jar");
        requireRawJar(jar);
        requireOutcome(run(root, "jar"), ":jar", TaskOutcome.UP_TO_DATE);

        write(root, "build.gradle", buildScript("排除验证", ""));
        run(root, "jar", "-x", "taboolibMainTask");
        requireRawJar(jar);
        requireOutcome(run(root, "jar", "-x", "taboolibMainTask"), ":jar", TaskOutcome.UP_TO_DATE);
        run(root, "jar", "-x", ":taboolibMainTask");
        requireRawJar(jar);
        run(root, "jar", "-x", "taboolibM");
        requireRawJar(jar);
        run(root, "jar");
        requireEntry(jar, "plugin.yml", "排除验证");
        requireRelocatedClass(jar);
        System.out.println("TabooLib 缓存功能回归通过，证据目录：" + root);
    }

    /** jar 提前实例化后修改归档属性，默认 inJar 必须跟随最终 archiveFile。 */
    private static void requireLateArchiveCustomization(Path parent) throws Exception {
        Path root = parent.resolve("late-archive-fixture");
        Files.createDirectories(root);
        write(root, "settings.gradle", "rootProject.name = 'late-archive-fixture'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n");
        write(root, "build.gradle", lateArchiveBuildScript("延迟归档元数据", ""));
        write(root, "src/main/java/fixture/before/Example.java",
                "package fixture.before; public class Example { public static String value() { return \"正常重定位\"; } }\n");
        write(root, "src/main/resources/archive-probe.txt", "late archive resource\n");
        Path jar = root.resolve("build/custom-products/custom-product.jar");
        Path oldJar = root.resolve("build/libs/late-archive-fixture-1.0.jar");

        BuildResult first = runStrictArchive(root);
        requireOutcome(first, ":jar", TaskOutcome.SUCCESS);
        require(first.getOutput().contains("Configuration cache entry stored"), "自定义归档首次构建未保存严格 CC/IP 配置缓存", first);
        requireLateArchiveProduct(jar, "延迟归档元数据");
        require(!Files.exists(oldJar), "自定义归档后不应生成默认旧路径 JAR", first);
        byte[] initial = Files.readAllBytes(jar);

        BuildResult second = runStrictArchive(root);
        require(second.getOutput().contains("Reusing configuration cache"), "自定义归档二次构建未复用严格 CC/IP 配置缓存", second);
        requireOutcome(second, ":jar", TaskOutcome.UP_TO_DATE);
        require(Arrays.equals(initial, Files.readAllBytes(jar)), "自定义归档无改动构建改变了 JAR", second);
        requireLateArchiveProduct(jar, "延迟归档元数据");
        require(!Files.exists(oldJar), "配置缓存复用后生成了默认旧路径 JAR", second);

        // 禁用 build cache 并删除真实输出，强制缓存恢复后的 action 真执行。
        Files.delete(jar);
        BuildResult reexecuted = runStrictArchive(root);
        require(reexecuted.getOutput().contains("Reusing configuration cache"), "删除自定义归档后未复用严格 CC/IP 配置缓存", reexecuted);
        requireOutcome(reexecuted, ":jar", TaskOutcome.SUCCESS);
        requireLateArchiveProduct(jar, "延迟归档元数据");
        require(Arrays.equals(initial, Files.readAllBytes(jar)), "严格 CC/IP 恢复后自定义归档字节不稳定", reexecuted);
        require(!Files.exists(oldJar), "删除自定义归档重建后生成了默认旧路径 JAR", reexecuted);
    }

    /** 显式 File inJar 不能被默认 archiveFile 的延迟刷新覆盖，原始外部 JAR 也不能被改写。 */
    private static void requireExplicitExternalInJar(Path parent) throws Exception {
        Path root = parent.resolve("explicit-injar-fixture");
        Files.createDirectories(root);
        Path raw = parent.resolve("explicit-injar-source.jar");
        try (java.util.jar.JarOutputStream output = new java.util.jar.JarOutputStream(Files.newOutputStream(raw))) {
            java.util.jar.JarEntry entry = new java.util.jar.JarEntry("external-origin.txt");
            entry.setTime(0L);
            output.putNextEntry(entry);
            output.write("explicit external input".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        byte[] original = Files.readAllBytes(raw);
        write(root, "settings.gradle", "rootProject.name = 'explicit-injar-fixture'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n");
        write(root, "build.gradle", lateArchiveBuildScript("显式外部输入元数据",
                "tasks.named('taboolibMainTask').get().inJar = file('../explicit-injar-source.jar')\n")
                + "taboolib { classifier = 'relocated' }\n");
        write(root, "src/main/java/fixture/before/Example.java",
                "package fixture.before; public class Example { public static String value() { return \"正常重定位\"; } }\n");
        Path output = parent.resolve("explicit-injar-source-relocated.jar");
        Path jar = root.resolve("build/custom-products/custom-product.jar");
        Path oldJar = root.resolve("build/libs/explicit-injar-fixture-1.0.jar");

        BuildResult first = runStrictArchive(root);
        requireOutcome(first, ":jar", TaskOutcome.SUCCESS);
        require(first.getOutput().contains("Configuration cache entry stored"), "显式 File inJar 首次构建未保存配置缓存", first);
        requireEntry(output, "external-origin.txt", "explicit external input");
        requireEntry(output, "plugin.yml", "显式外部输入元数据");
        requireRawJar(jar);
        require(Arrays.equals(original, Files.readAllBytes(raw)), "显式 File inJar 的外部原始 JAR 被改写", first);
        require(!Files.exists(oldJar), "显式 inJar 场景生成了默认旧路径 JAR", first);
        byte[] relocated = Files.readAllBytes(output);

        BuildResult second = runStrictArchive(root);
        require(second.getOutput().contains("Reusing configuration cache"), "显式 File inJar 二次构建未复用配置缓存", second);
        requireOutcome(second, ":jar", TaskOutcome.UP_TO_DATE);
        require(Arrays.equals(original, Files.readAllBytes(raw)), "配置缓存复用改写了外部原始 JAR", second);
        Files.delete(output);
        BuildResult reexecuted = runStrictArchive(root);
        require(reexecuted.getOutput().contains("Reusing configuration cache"), "删除显式 inJar 产物后未复用配置缓存", reexecuted);
        requireOutcome(reexecuted, ":jar", TaskOutcome.SUCCESS);
        requireEntry(output, "external-origin.txt", "explicit external input");
        requireEntry(output, "plugin.yml", "显式外部输入元数据");
        requireRawJar(jar);
        require(Arrays.equals(relocated, Files.readAllBytes(output)), "显式 inJar 缓存恢复后产物字节不稳定", reexecuted);
        require(Arrays.equals(original, Files.readAllBytes(raw)), "缓存恢复后执行改写了外部原始 JAR", reexecuted);
        require(!Files.exists(oldJar), "显式 inJar 重建后生成了默认旧路径 JAR", reexecuted);
    }

    /**
     * 显式 File inJar 且 classifier 为空时，产物路径与输入相同（原位重写）。
     * 该行为会就地覆盖用户提供的外部 JAR，必须保证只有一次写入、不重复叠加重定位。
     */
    private static void requireInPlaceRewrite(Path parent) throws Exception {
        Path root = parent.resolve("inplace-rewrite-fixture");
        Files.createDirectories(root);
        Path raw = root.resolve("inplace-input.jar");
        try (java.util.jar.JarOutputStream output = new java.util.jar.JarOutputStream(Files.newOutputStream(raw))) {
            java.util.jar.JarEntry entry = new java.util.jar.JarEntry("inplace-origin.txt");
            entry.setTime(0L);
            output.putNextEntry(entry);
            output.write("inplace original".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        byte[] original = Files.readAllBytes(raw);
        write(root, "settings.gradle", "rootProject.name = 'inplace-rewrite-fixture'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n");
        // classifier 保持默认（null），让 outputJar 与 inJar 重合，触发原位重写。
        write(root, "build.gradle", lateArchiveBuildScript("原位重写元数据",
                "tasks.named('taboolibMainTask').get().inJar = file('inplace-input.jar')\n"));
        write(root, "src/main/java/fixture/before/Example.java",
                "package fixture.before; public class Example { public static String value() { return \"正常重定位\"; } }\n");
        Path jar = root.resolve("build/custom-products/custom-product.jar");

        BuildResult first = runStrictArchive(root);
        requireOutcome(first, ":jar", TaskOutcome.SUCCESS);
        require(first.getOutput().contains("Configuration cache entry stored"), "原位重写首次构建未保存配置缓存", first);
        // 原位重写后输入文件被替换为重定位产物：外部条目保留、元数据已写入，且只写一次。
        requireEntry(raw, "inplace-origin.txt", "inplace original");
        requireEntry(raw, "plugin.yml", "原位重写元数据");
        require(!Arrays.equals(original, Files.readAllBytes(raw)), "原位上未改写显式输入，说明并未发生原位重写", first);
        // 工程自身的 jar 仍保持未重定位的原始形态（重定位作用于显式输入而非归档）。
        requireRawJar(jar);

        BuildResult second = runStrictArchive(root);
        require(second.getOutput().contains("Reusing configuration cache"), "原位重写二次构建未复用配置缓存", second);
        requireOutcome(second, ":jar", TaskOutcome.SUCCESS);
        // 二次执行不得重复叠加重定位：外部条目与元数据必须仍然存在且只出现一次。
        requireEntry(raw, "inplace-origin.txt", "inplace original");
        requireEntry(raw, "plugin.yml", "原位重写元数据");
        try (JarFile file = new JarFile(raw.toFile())) {
            int count = 0;
            for (java.util.Enumeration<java.util.jar.JarEntry> entries = file.entries(); entries.hasMoreElements(); ) {
                if ("plugin.yml".equals(entries.nextElement().getName())) {
                    count++;
                }
            }
            if (count != 1) {
                throw new AssertionError("原位重写重复执行产生了 " + count + " 个 plugin.yml 条目");
            }
        }
    }

    private static String lateArchiveBuildScript(String description, String explicitInput) {
        return "plugins { id 'java-library'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                // 插件先填充默认值；不读取兼容任务 getter / jar inputs，避免观察动作掩盖问题。
                + "def earlyJar = tasks.named('jar').get()\n"
                + explicitInput
                + "earlyJar.archiveFileName = 'custom-product.jar'\n"
                + "earlyJar.destinationDirectory = layout.buildDirectory.dir('custom-products')\n"
                + "taboolib {\n"
                + "    relocate 'fixture.before', 'fixture.after'\n"
                + "    env { install('platform-bukkit') }\n"
                + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true; skipTabooLibRelocate = true }\n"
                + "    description { desc('" + description + "') }\n"
                + "}\n"
                + "configurations.compileOnly.dependencies.clear()\n";
    }

    /** 离线环境可直接指定已解压的 Gradle 发行目录，否则仍按原版本验证项目隔离。 */
    private static GradleRunner isolatedRunner(Path root) {
        GradleRunner runner = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath();
        String home = System.getenv("TABOOLIB_TEST_GRADLE_HOME");
        return home == null || home.trim().isEmpty()
                ? runner.withGradleVersion("9.9.3")
                : runner.withGradleInstallation(new File(home));
    }

    private static BuildResult runStrictArchive(Path root) throws Exception {
        BuildResult result = isolatedRunner(root)
                .withArguments("jar", "--configuration-cache", "--configuration-cache-problems=fail",
                        "-Dorg.gradle.unsafe.isolated-projects=true", "--no-build-cache", "--offline", "--stacktrace", "--console=plain")
                .build();
        Files.write(root.resolve("run-" + System.nanoTime() + ".log"), result.getOutput().getBytes(StandardCharsets.UTF_8));
        return result;
    }

    private static void requireLateArchiveProduct(Path jar, String description) throws Exception {
        requireEntry(jar, "plugin.yml", description);
        requireEntry(jar, "archive-probe.txt", "late archive resource");
        requireRelocatedClass(jar);
        try (JarFile file = new JarFile(jar.toFile())) {
            if (file.getJarEntry("fixture/before/Example.class") != null) {
                throw new AssertionError("自定义归档仍包含重定位前的类");
            }
        }
    }

    /**
     * Gradle 9.9.3 严格 CC/IP：DeleteCode 只检查本项目 extra 与 Gradle 属性的存在性，
     * 不继承父项目 extra；false 也是「存在」。测试必须先于既有功能案例执行。
     */
    private static void requireIsolatedSubprojectDeleteCode(Path parent) throws Exception {
        requireIsolatedDeleteCodeCase(parent, "absent", false, "", "", "", false);
        requireIsolatedDeleteCodeCase(parent, "child-extra-false", true, "", "ext.DeleteCode = false\n", "", false);
        requireIsolatedDeleteCodeCase(parent, "cli-false", true, "", "", "", false, "-PDeleteCode=false");
        requireIsolatedDeleteCodeCase(parent, "properties-false", true, "", "", "DeleteCode=false\n", false);
        requireIsolatedDeleteCodeCase(parent, "parent-only-false", false, "ext.DeleteCode = false\n", "", "", false);
        requireIsolatedDeleteCodeCase(parent, "late-child-extra-false", true, "", "ext.DeleteCode = false\n", "", true);
    }

    private static void requireIsolatedDeleteCodeCase(Path parent, String name, boolean expected,
                                                     String parentExtra, String childExtra, String properties,
                                                     boolean earlyJar, String... extraArguments) throws Exception {
        Path root = parent.resolve("isolated-delete-code-" + name);
        Files.createDirectories(root);
        write(root, "settings.gradle", "rootProject.name = 'isolated-delete-code'\ninclude 'child'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n" + properties);
        // 没有 root/subprojects/allprojects 配置块；父项目 extra 故意存在，验证无动态向上查询。
        write(root, "build.gradle", "ext.unrelatedParentExtra = 'must-not-be-read-by-child'\n" + parentExtra);
        write(root, "child/build.gradle", isolatedDeleteCodeBuildScript(expected, childExtra, earlyJar));
        write(root, "child/src/main/java/fixture/before/DeleteCodeProbe.java",
                "package fixture.before; public class DeleteCodeProbe { "
                        + "public static String value() { return \"DELETE_CODE_METHOD_BODY_SENTINEL\"; } }\n");
        write(root, "child/src/main/resources/probe.txt", "isolated resource " + name + "\n");

        BuildResult first = runIsolatedDeleteCode(root, extraArguments);
        requireOutcome(first, ":child:jar", TaskOutcome.SUCCESS);
        require(first.getOutput().contains("Configuration cache entry stored"), "严格 IP 首次构建未保存配置缓存：" + name, first);
        require(first.getOutput().contains("DELETE_CODE_INPUT=" + expected), "jar 未捕获预期 deleteCode 输入：" + name, first);
        Path jar = root.resolve("child/build/libs/child-1.0.jar");
        requireEntry(jar, "plugin.yml", "严格隔离 DeleteCode");
        requireEntry(jar, "probe.txt", "isolated resource " + name);
        requireDeleteCodeJar(jar, expected);
        byte[] initial = Files.readAllBytes(jar);

        BuildResult second = runIsolatedDeleteCode(root, extraArguments);
        require(second.getOutput().contains("Reusing configuration cache"), "严格 IP 二次构建未复用配置缓存：" + name, second);
        requireOutcome(second, ":child:jar", TaskOutcome.UP_TO_DATE);
        require(Arrays.equals(initial, Files.readAllBytes(jar)), "严格 IP 二次构建改变了 JAR：" + name, second);
        requireDeleteCodeJar(jar, expected);
        // 删除输出迫使缓存恢复后的 relocation action 真执行，而不是只证明 UP_TO_DATE。
        Files.delete(jar);
        BuildResult reexecuted = runIsolatedDeleteCode(root, extraArguments);
        require(reexecuted.getOutput().contains("Reusing configuration cache"), "删除产物后未复用严格 IP 配置缓存", reexecuted);
        requireOutcome(reexecuted, ":child:jar", TaskOutcome.SUCCESS);
        requireDeleteCodeJar(jar, expected);
        require(Arrays.equals(initial, Files.readAllBytes(jar)), "缓存恢复后执行改变了 JAR 字节", reexecuted);
        if (earlyJar) {
            // 不在脚本中读取 inputs/getter，避免观察本身刷新共享 relocation 配置。
            String unobserved = isolatedDeleteCodeBuildScript(expected, childExtra, true);
            unobserved = unobserved.substring(0, unobserved.indexOf("def jarTask = tasks.named('jar').get()"));
            write(root, "child/build.gradle", unobserved);
            runIsolatedDeleteCode(root, extraArguments);
            requireDeleteCodeJar(jar, expected);
            Files.delete(jar);
            BuildResult restored = runIsolatedDeleteCode(root, extraArguments);
            require(restored.getOutput().contains("Reusing configuration cache"), "无主动输入观察场景未复用配置缓存", restored);
            requireOutcome(restored, ":child:jar", TaskOutcome.SUCCESS);
            requireDeleteCodeJar(jar, expected);
        }
    }

    private static String isolatedDeleteCodeBuildScript(boolean expected, String childExtra, boolean earlyJar) {
        return "plugins { id 'java-library'; id 'top.wcpe.taboolib' }\n"
                // 显式设置本地身份，避免 group/version 缺省继承造成不相关的父项目查询。
                + "group = 'fixture'; version = '1.0'\n"
                + "class DeleteCodeEvidence implements org.gradle.api.Action<org.gradle.api.Task>, java.io.Serializable {\n"
                + "    private final boolean value\n"
                + "    DeleteCodeEvidence(boolean value) { this.value = value }\n"
                + "    void execute(org.gradle.api.Task ignored) { println('DELETE_CODE_INPUT=' + value) }\n"
                + "}\n"
                + (earlyJar ? "def earlyJar = tasks.named('jar').get()\n"
                        + "assert !tasks.named('taboolibMainTask').get().deleteCode : 'late extra must start absent'\n" : "")
                + childExtra
                + "taboolib {\n"
                + "    relocate 'fixture.before', 'fixture.after'\n"
                + "    env { install('platform-bukkit') }\n"
                + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true; skipTabooLibRelocate = true }\n"
                + "    description { desc('严格隔离 DeleteCode') }\n"
                + "}\n"
                // 本地配置期移除离线夹具不需要的 datafixerupper 编译依赖。
                + "configurations.compileOnly.dependencies.clear()\n"
                + "def jarTask = tasks.named('jar').get()\n"
                // 先观察真实 jar 输入，以便 late extra 场景刷新同一共享配置；不在执行期访问 Project。
                + "boolean capturedDeleteCode = jarTask.inputs.properties['taboolib']['deleteCode']\n"
                + "assert capturedDeleteCode == " + expected + " : 'unexpected jar deleteCode input'\n"
                + "assert tasks.named('taboolibMainTask').get().deleteCode == " + expected + " : 'unexpected compatibility task deleteCode'\n"
                + "jarTask.inputs.property('deleteCodeEvidence', capturedDeleteCode)\n"
                + "jarTask.doLast(new DeleteCodeEvidence(capturedDeleteCode))\n";
    }

    private static BuildResult runIsolatedDeleteCode(Path root, String... extraArguments) throws Exception {
        String[] arguments = new String[extraArguments.length + 8];
        arguments[0] = ":child:jar";
        arguments[1] = "--configuration-cache";
        arguments[2] = "--configuration-cache-problems=fail";
        arguments[3] = "-Dorg.gradle.unsafe.isolated-projects=true";
        arguments[4] = "--no-build-cache";
        arguments[5] = "--offline";
        arguments[6] = "--stacktrace";
        arguments[7] = "--console=plain";
        System.arraycopy(extraArguments, 0, arguments, 8, extraArguments.length);
        BuildResult result = isolatedRunner(root).withArguments(arguments).build();
        Files.write(root.resolve("run-" + System.nanoTime() + ".log"), result.getOutput().getBytes(StandardCharsets.UTF_8));
        return result;
    }

    private static void requireDeleteCodeJar(Path jar, boolean deleteCode) throws Exception {
        try (JarFile file = new JarFile(jar.toFile())) {
            requireJarEntry(file, "fixture/after/DeleteCodeProbe.class");
            if (file.getJarEntry("fixture/before/DeleteCodeProbe.class") != null) {
                throw new AssertionError("严格 IP 的实际 JAR 没有完成重定位");
            }
            try (java.io.InputStream input = file.getInputStream(file.getJarEntry("fixture/after/DeleteCodeProbe.class"));
                 java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int size;
                while ((size = input.read(buffer)) != -1) {
                    output.write(buffer, 0, size);
                }
                // ASM 以空常量池重写，唯一方法体字符串只在未擦除代码时保留；不加载擦除后的 API stub。
                boolean containsMethodBody = new String(output.toByteArray(), StandardCharsets.ISO_8859_1)
                        .contains("DELETE_CODE_METHOD_BODY_SENTINEL");
                if (containsMethodBody == deleteCode) {
                    throw new AssertionError("实际 JAR 的方法体擦除结果不匹配 deleteCode=" + deleteCode);
                }
            }
        }
    }

    static void requireJarEntry(JarFile file, String name) {
        if (file.getJarEntry(name) == null) {
            throw new AssertionError("JAR 缺少条目：" + name);
        }
    }

    /** 判断插件描述文件的指定顶层依赖列表是否包含目标插件名。 */
    private static boolean hasYamlDependency(String yaml, String node, String dependency) {
        boolean inNode = false;
        for (String line : yaml.split("\\R")) {
            String trimmed = line.trim();
            if (!line.isEmpty() && !Character.isWhitespace(line.charAt(0)) && trimmed.endsWith(":")) {
                inNode = trimmed.equals(node + ":");
                continue;
            }
            if (!inNode || !trimmed.startsWith("-")) {
                continue;
            }
            String value = trimmed.substring(1).trim();
            if (value.length() >= 2 && ((value.startsWith("'") && value.endsWith("'"))
                    || (value.charAt(0) == 34 && value.charAt(value.length() - 1) == 34))) {
                value = value.substring(1, value.length() - 1);
            }
            if (dependency.equals(value)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 固定构建期仓库的两个不变量，防止再次把上游仓库从列表里挤掉。
     *
     * 背景：wcpe 私有仓库上 NMS 平台工件（ink.ptms.core:*）只有 POM、没有 jar。
     * Gradle 在某个仓库取到 metadata 后就认定 artifact 归属该仓库、不会回退，
     * 所以 wcpe 一旦排在前面，这类依赖会直接解析失败且报错只列出 wcpe 一个地址。
     * 这里不联网，只断言插件注册的仓库顺序与内容过滤。
     */
    private static void requireRepositoryOrder(Path parent, String base) throws Exception {
        Path root = parent.resolve("repo-order-fixture");
        Files.createDirectories(root);
        write(root, "settings.gradle", "rootProject.name = 'repo-order-fixture'\n");
        write(root, "build.gradle", "plugins { id 'java-library'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                + "taboolib { version { taboolib = null; coroutines = null } }\n"
                + "afterEvaluate { configurations.compileOnly.dependencies.clear() }\n"
                + "tasks.register('dumpRepos') { doLast {\n"
                + "    def out = new StringBuilder()\n"
                + "    repositories.each { r ->\n"
                + "        if (!(r instanceof MavenArtifactRepository)) { return }\n"
                + "        def groups = []\n"
                + "        try {\n"
                + "            def filter = r.properties['contentFilter']\n"
                + "            filter.includeMatchers.each { m -> groups << m.properties['group'] }\n"
                + "        } catch (Throwable ignored) {\n"
                + "            // 无内容过滤时 contentFilter 为 NullAction，视为不限定分组\n"
                + "        }\n"
                + "        out.append('REPO ').append(r.url).append(' GROUPS=').append(groups).append('\\n')\n"
                + "    }\n"
                + "    println out.toString()\n"
                + "} }\n");
        BuildResult result = GradleRunner.create().withProjectDir(root.toFile())
                .withPluginClasspath().withArguments("dumpRepos", "--offline", "--console=plain").build();
        String output = result.getOutput();
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (String line : output.split("\\R")) {
            if (line.startsWith("REPO ")) {
                lines.add(line.trim());
            }
        }
        require(lines.size() >= 2, "插件未注册足够的 Maven 仓库，实际：" + lines, result);
        String upstream = "https://repo.tabooproject.org/repository/releases";
        int upstreamIndex = -1;
        int wcpeIndex = -1;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.contains(upstream)) {
                upstreamIndex = i;
            }
            if (line.contains("https://repo.wcpe.top/repository/maven-public")) {
                wcpeIndex = i;
            }
        }
        require(upstreamIndex >= 0, "构建期缺失上游仓库（NMS 工件只在上游发布）：" + lines, result);
        require(wcpeIndex >= 0, "构建期缺失 wcpe 仓库（定制版模块只在 wcpe 发布）：" + lines, result);
        require(upstreamIndex < wcpeIndex,
                "上游仓库必须排在 wcpe 之前，否则 NMS 依赖会在 wcpe 的 POM 命中处直接失败：" + lines, result);
        require(lines.get(wcpeIndex).endsWith("GROUPS=[top.wcpe.taboolib]"),
                "wcpe 仓库必须限定到 top.wcpe.taboolib 分组，避免截断其它分组的回退：" + lines, result);
        require(lines.get(upstreamIndex).endsWith("GROUPS=[]"),
                "上游仓库不应被分组过滤，否则上游工件不可达：" + lines, result);
    }

    /**
     * 验证 `jar` 在 `taboolib { }` 之前被提前实例化时仍然读到最终配置。
     *
     * 背景：插件去掉了 afterEvaluate，改为延迟取值。如果实现退化成「在 jar.configure 里
     * 直接快照扩展」，那么用户脚本里 `tasks.jar { manifest { ... } }` 这种常见写法会
     * 让快照发生在 `taboolib { }` 之前 —— 产物缺 plugin.yml、类也没被重定位，
     * 而且不报错。这个用例专门钉死该行为。
     */
    private static void requireEarlyJarRealization(Path parent, String base) throws Exception {
        Path root = parent.resolve("early-jar-fixture");
        Files.createDirectories(root);
        write(root, "settings.gradle", "rootProject.name = 'early-jar-fixture'\ninclude 'library'\n");
        write(root, "build.gradle", "plugins { id 'java-library'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                // 关键：在 taboolib { } 之前提前实例化 jar
                + "tasks.jar { manifest { attributes('X-Early': 'yes') } }\n"
                + "taboolib {\n"
                + "    relocate 'fixture.before', 'fixture.after'\n"
                + "    env { install('platform-bukkit') }\n"
                + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true; skipTabooLibRelocate = true }\n"
                + "    description { desc('提前实例化仍生效') }\n"
                + "}\n"
                + "dependencies { taboo project(':library') }\n"
                + "afterEvaluate { configurations.compileOnly.dependencies.clear() }\n"
                + "tasks.named('jar') { dependsOn(':library:jar') }\n");
        write(root, "library/build.gradle", "plugins { id 'java-library' }\n");
        write(root, "library/src/main/resources/library.txt", "依赖内容\n");
        write(root, "src/main/java/fixture/before/Example.java",
                "package fixture.before; public class Example { public static String value() { return \"提前实例化\"; } }\n");

        run(root, "jar");
        Path jar = root.resolve("build/libs/early-jar-fixture-1.0.jar");
        // 期望：重定位与元数据都生效
        requireEntry(jar, "plugin.yml", "提前实例化仍生效");
        try (JarFile file = new JarFile(jar.toFile())) {
            if (file.getJarEntry("fixture/after/Example.class") == null) {
                throw new AssertionError("jar 提前实例化时扩展配置未被读到：类没有重定位");
            }
        }
    }

    /**
     * 验证 `subproject = true` 的精简路径。
     *
     * 这类模块会被内联进主插件，自己既不产出插件 jar 也不做重定位，
     * 因此必须：不重定位、不写 plugin.yml / 版本文件 / 平台文件、不把 taboolibMainTask 拉进任务图。
     */
    private static void requireSubprojectLeanPath(Path parent, String base) throws Exception {
        Path root = parent.resolve("subproject-fixture");
        Files.createDirectories(root);
        write(root, "settings.gradle", "rootProject.name = 'subproject-fixture'\n");
        write(root, "build.gradle", "plugins { id 'java-library'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                + "taboolib {\n"
                + "    subproject = true\n"
                + "    relocate 'fixture.before', 'fixture.after'\n"
                + "    env { install('platform-bukkit') }\n"
                + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true; skipTabooLibRelocate = true }\n"
                + "    description { desc('精简路径') }\n"
                + "}\n"
                + "afterEvaluate { configurations.compileOnly.dependencies.clear() }\n");
        write(root, "src/main/java/fixture/before/Example.java",
                "package fixture.before; public class Example { public static String value() { return \"精简\"; } }\n");

        run(root, "assemble");
        Path jar = root.resolve("build/libs/subproject-fixture-1.0.jar");
        try (JarFile file = new JarFile(jar.toFile())) {
            if (file.getJarEntry("plugin.yml") != null) {
                throw new AssertionError("subproject 模块不应生成 plugin.yml");
            }
            if (file.getJarEntry("META-INF/taboolib/env.properties") != null) {
                throw new AssertionError("subproject 模块不应生成版本 / 环境描述文件");
            }
            if (file.getJarEntry("fixture/after/Example.class") != null) {
                throw new AssertionError("subproject 模块不应重定位");
            }
            if (file.getJarEntry("fixture/before/Example.class") == null) {
                throw new AssertionError("subproject 模块应保留原始类");
            }
        }
        // 精简路径下 taboolibMainTask 不应出现在任务图里
        BuildResult dryRun = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments("assemble", "--dry-run", "--offline", "--console=plain").build();
        require(!dryRun.getOutput().contains("taboolibMainTask"),
                "subproject 模块的任务图不应包含 taboolibMainTask", dryRun);
    }

    /**
     * 验证按需配置（CoD）下不再抛 "cannot be executed in the current context"。
     *
     * 插件此前用 afterEvaluate，在 CoD 下对已求值的工程注册监听会直接抛该异常。
     * 这里用一个多模块工程、只为其中一个模块请求任务，强制走「按需配置」路径。
     */
    private static void requireConfigureOnDemand(Path parent, String base) throws Exception {
        Path root = parent.resolve("cod-fixture");
        Files.createDirectories(root);
        write(root, "settings.gradle", "rootProject.name = 'cod-fixture'\ninclude 'other'\n");
        write(root, "gradle.properties", "org.gradle.configureondemand=true\norg.gradle.jvmargs=-Xmx512m\n");
        write(root, "build.gradle",
                "plugins { id 'java-library'; id 'top.wcpe.taboolib' }\n"
                        + "group = 'fixture'; version = '1.0'\n"
                        + "taboolib {\n"
                        + "    env { install('platform-bukkit') }\n"
                        + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true; skipTabooLibRelocate = true }\n"
                        + "    description { desc('按需配置') }\n"
                        + "}\n"
                        + "afterEvaluate { configurations.compileOnly.dependencies.clear() }\n");
        // other 也应用插件：CoD 下它不被请求，插件仍不得对它注册求值钩子
        write(root, "other/build.gradle", "plugins { id 'java-library'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                + "taboolib { version { taboolib = null; coroutines = null; skipKotlinRelocate = true; skipTabooLibRelocate = true } }\n"
                + "afterEvaluate { configurations.compileOnly.dependencies.clear() }\n");

        BuildResult result = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments("jar", "--offline", "--console=plain").build();
        require(!result.getOutput().contains("cannot be executed in the current context"),
                "按需配置下不应出现 afterEvaluate 上下文异常", result);
    }

    private enum Packaging { ORDINARY, SLIM, FALLBACK, STANDALONE, PROVIDER, DEFAULT_SHARED }

    /** 各模式下用户声明的外部 IOC 均应保留，只有框架模块的打包和重定位策略不同。 */
    private static void requireSharedExternalIocPackaging(Path parent) throws Exception {
        Path repository = parent.resolve("shared-external-ioc-repository");
        writeExternalIocMavenArtifact(repository);
        requireSharedBukkitEntry(parent, repository);
        requireSharedVelocityEntry(parent);
        requireSharedProxyEntries(parent);
        requireSharedKotlinPackaging(parent);
        for (Packaging mode : Packaging.values()) {
            requireSharedExternalIocVariant(parent, repository, mode);
        }
        requireInvalidMode(parent, repository, "conflicting-modes", "sharedTabooLib = true; bundleModules = true", "bundleModules");
        requireInvalidMode(parent, repository, "orphan-fallback", "sharedTabooLib = false; sharedTabooLibFallback = true", "sharedTabooLibFallback");
    }

    /** 不设 group，并让业务类占用旧入口名。通过两个类加载器验证最终产物能从提供者继承并实例化。 */
    private static void requireSharedBukkitEntry(Path parent, Path repository) throws Exception {
        Path root = parent.resolve("shared-bukkit-entry");
        write(root, "settings.gradle", "rootProject.name = 'Lodestone'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n");
        write(root, "src/main/java/LodestonePlugin.java", "public final class LodestonePlugin {}\n");
        String script = "plugins { id 'java'; id 'top.wcpe.taboolib' }\n"
                + "version = '1.0'\n"
                + "taboolib {\n"
                + "    env { install('platform-bukkit') }\n"
                + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true }\n"
                + "}\n"
                + "configurations.compileOnly.dependencies.clear()\n";
        write(root, "build.gradle", script);
        BuildResult result = run(root, "jar");
        Path jar = root.resolve("build/libs/Lodestone-1.0.jar");
        Path platform = repository.resolve("top/wcpe/taboolib/platform-bukkit/6.4.0/platform-bukkit-6.4.0.jar");
        String main = "Lodestone__TabooLibMain";
        try (JarFile file = new JarFile(jar.toFile());
             URLClassLoader provider = new URLClassLoader(new URL[]{platform.toUri().toURL()}, null);
             URLClassLoader consumer = new URLClassLoader(new URL[]{jar.toUri().toURL()}, provider)) {
            require(Arrays.asList(readJarText(file, "plugin.yml").split("\n")).contains("main: " + main),
                    "空 group 的共享入口必须使用合法的无包名类名", result);
            Class<?> entry = consumer.loadClass(main);
            require(entry.getClassLoader() == consumer && entry.getSuperclass() == provider.loadClass("taboolib.platform.BukkitPlugin"),
                    "共享引导类应在消费者内定义并继承提供者的入口", result);
            entry.getConstructor().newInstance();
            require(consumer.loadClass("LodestonePlugin").getSuperclass() == Object.class, "同名业务类被覆盖", result);
        }

        write(root, "build.gradle", script.replace("platform-bukkit", "platform-velocity"));
        result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile())) {
            requireVelocityDescriptor(file, "Lodestone__TabooLibVelocityMain", "taboolib", false, result);
            require(file.getJarEntry("plugin.yml") == null && file.getJarEntry(main + ".class") == null,
                    "Velocity 插件不应包含 Bukkit 描述符或引导类", result);
        }
        write(root, "build.gradle", script + "taboolib { version { skipPlatformFile = true } }\n");
        result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile())) {
            require(file.getJarEntry("plugin.yml") == null && file.getJarEntry(main + ".class") == null,
                    "跳过描述符生成时不应附送 Bukkit 引导类", result);
        }

        // 重定位后才发生的同名冲突也必须阻止打包，避免主类在去重时被业务类替换。
        write(root, "build.gradle", script + "taboolib { relocate 'LodestonePlugin', '" + main + "' }\n");
        BuildResult failure = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments("jar", "--offline", "--console=plain").buildAndFail();
        require(failure.getOutput().contains(main + ".class") && failure.getOutput().contains("共享 Bukkit 入口"),
                "共享引导类冲突必须报告具体路径", failure);
    }

    private static void requireVelocityDescriptor(JarFile file, String main, String provider, boolean optional,
                                                   BuildResult result) throws Exception {
        JsonObject descriptor = JsonParser.parseString(readJarText(file, "velocity-plugin.json")).getAsJsonObject();
        require(main.equals(descriptor.get("main").getAsString()), "Velocity 描述符入口错误", result);
        requireJarEntry(file, main.replace('.', '/') + ".class");
        if (provider == null) {
            require(!descriptor.has("dependencies"), "独立包不应注入提供者依赖", result);
            return;
        }
        require(descriptor.getAsJsonArray("dependencies").size() == 1, "Velocity 提供者应只注入一次", result);
        JsonObject dependency = descriptor.getAsJsonArray("dependencies").get(0).getAsJsonObject();
        require(provider.equals(dependency.get("id").getAsString()) && dependency.get("optional").getAsBoolean() == optional,
                "Velocity 提供者的标识或依赖强度不正确", result);
    }

    /** 用最小平台类验证构造器、运行时注解和参数转发，不依赖外部代理服务。 */
    private static void requireSharedVelocityEntry(Path parent) throws Exception {
        Path root = parent.resolve("shared-velocity-entry");
        write(root, "settings.gradle", "rootProject.name = 'proxy'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n");
        String src = "src/main/java/";
        String runtime = "@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) ";
        write(root, src + "com/google/inject/Inject.java", "package com.google.inject; " + runtime + "public @interface Inject {}");
        write(root, src + "com/velocitypowered/api/plugin/annotation/DataDirectory.java",
                "package com.velocitypowered.api.plugin.annotation; " + runtime + "public @interface DataDirectory {}");
        write(root, src + "com/velocitypowered/api/plugin/Plugin.java", "package com.velocitypowered.api.plugin; " + runtime
                + "public @interface Plugin { String id(); String name(); String version(); }");
        write(root, src + "com/velocitypowered/api/proxy/ProxyServer.java",
                "package com.velocitypowered.api.proxy; public interface ProxyServer {}");
        write(root, src + "org/slf4j/Logger.java", "package org.slf4j; public interface Logger {}");
        write(root, src + "taboolib/platform/VelocityPlugin.java", "package taboolib.platform; public class VelocityPlugin {\n"
                + "    public final java.nio.file.Path path;\n"
                + "    public VelocityPlugin(com.velocitypowered.api.proxy.ProxyServer server, org.slf4j.Logger logger,"
                + " java.nio.file.Path path) { this.path = path; }\n}\n");
        String script = "plugins { id 'java'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                + "taboolib {\n"
                + "    description { name('LodestoneProxy') }\n"
                + "    env { install('platform-velocity') }\n"
                + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true }\n"
                + "}\n"
                + "configurations.compileOnly.dependencies.clear()\n"
                + "tasks.jar { exclude 'com/**', 'org/**' }\n";
        String shared = script + "tasks.jar { exclude 'taboolib/**' }\n";
        write(root, "build.gradle", shared + "taboolib { env { install('platform-bukkit') }; "
                + "des.dep.name('TabooLib').with('velocity') }\n");
        Path jar = root.resolve("build/libs/proxy-1.0.jar");
        String main = "fixture.LodestoneProxy__TabooLibVelocityMain";
        BuildResult result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile());
             URLClassLoader provider = new URLClassLoader(new URL[]{root.resolve("build/classes/java/main").toUri().toURL()}, null);
             URLClassLoader consumer = new URLClassLoader(new URL[]{jar.toUri().toURL()}, provider)) {
            requireVelocityDescriptor(file, main, "taboolib", false, result);
            String bukkit = readJarText(file, "plugin.yml");
            require(bukkit.contains("main: fixture.LodestoneProxy__TabooLibMain") && hasYamlDependency(bukkit, "depend", "TabooLib"),
                    "多平台共享包应保留独立的 Bukkit 入口和依赖名", result);
            requireJarEntry(file, "fixture/LodestoneProxy__TabooLibMain.class");
            Class<?> entry = consumer.loadClass(main);
            require(entry.getClassLoader() == consumer && entry.getSuperclass() == provider.loadClass("taboolib.platform.VelocityPlugin"),
                    "Velocity 共享入口应归消费者并继承提供者的入口", result);
            Class<? extends Annotation> plugin = provider.loadClass("com.velocitypowered.api.plugin.Plugin").asSubclass(Annotation.class);
            Annotation annotation = entry.getAnnotation(plugin);
            require(annotation != null && "lodestoneproxy".equals(plugin.getMethod("id").invoke(annotation)),
                    "Velocity 入口注解未使用消费者的插件标识", result);
            Constructor<?> ctor = entry.getConstructor(provider.loadClass("com.velocitypowered.api.proxy.ProxyServer"),
                    provider.loadClass("org.slf4j.Logger"), Path.class);
            require(ctor.isAnnotationPresent(provider.loadClass("com.google.inject.Inject").asSubclass(Annotation.class))
                            && ctor.getParameters()[2].isAnnotationPresent(provider.loadClass(
                            "com.velocitypowered.api.plugin.annotation.DataDirectory").asSubclass(Annotation.class)),
                    "Velocity 入口缺少注入注解或数据目录限定符", result);
            Object instance = ctor.newInstance(null, null, root);
            require(entry.getField("path").get(instance) == root, "数据目录没有传给平台父类", result);
        }

        write(root, "build.gradle", shared + "taboolib { env { sharedTabooLibFallback = true; sharedTabooLibProviderName = 'MyLib' } }\n");
        result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile())) {
            requireVelocityDescriptor(file, main, "mylib", true, result);
        }
        write(root, "build.gradle", script + "taboolib { env { bundleModules = true } }\n");
        result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile())) {
            requireVelocityDescriptor(file, "fixture.taboolib.platform.VelocityPlugin", null, false, result);
            require(file.getJarEntry(main.replace('.', '/') + ".class") == null, "独立包不应生成共享入口", result);
        }
        String custom = "{\"main\":\"fixture.CustomProxy\"}";
        write(root, "src/main/resources/velocity-plugin.json", custom);
        write(root, "build.gradle", shared + "taboolib { version { skipPlatformFile = true } }\n");
        result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile())) {
            require(custom.equals(readJarText(file, "velocity-plugin.json")) && file.getJarEntry(main.replace('.', '/') + ".class") == null,
                    "自定义 Velocity 描述符和入口应保持原样", result);
        }
    }

    /** 同一消费包的四个描述符必须各自指向正确的引导类，平台限定依赖不得影响其他入口。 */
    private static void requireSharedProxyEntries(Path parent) throws Exception {
        Path root = parent.resolve("shared-proxy-entries");
        write(root, "settings.gradle", "rootProject.name = 'Bridge'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n");
        String[] platforms = {"Bungee", "AfyBroker"};
        String[] descriptors = {"bungee.yml", "broker.yml"};
        for (String platform : platforms) {
            write(root, "src/main/java/taboolib/platform/" + platform + "Plugin.java",
                    "package taboolib.platform; public class " + platform + "Plugin {}\n");
        }
        String script = "plugins { id 'java'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                + "taboolib {\n"
                + "    env { install('platform-bukkit', 'platform-velocity', 'platform-bungee', 'platform-afybroker') }\n"
                + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true }\n"
                + "}\nconfigurations.compileOnly.dependencies.clear()\n";
        Path jar = root.resolve("build/libs/Bridge-1.0.jar");
        write(root, "build.gradle", script + "tasks.jar { exclude 'taboolib/**' }\n"
                + "taboolib { des.dep.name('TabooLib').with('bukkit') }\n");
        BuildResult result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile());
             URLClassLoader provider = new URLClassLoader(new URL[]{root.resolve("build/classes/java/main").toUri().toURL()}, null);
             URLClassLoader consumer = new URLClassLoader(new URL[]{jar.toUri().toURL()}, provider)) {
            requireJarEntry(file, "fixture/Bridge__TabooLibMain.class");
            requireVelocityDescriptor(file, "fixture.Bridge__TabooLibVelocityMain", "taboolib", false, result);
            for (int i = 0; i < platforms.length; i++) {
                Map<?, ?> descriptor = new Yaml().load(readJarText(file, descriptors[i]));
                String main = "fixture.Bridge__TabooLib" + platforms[i] + "Main";
                require(main.equals(descriptor.get("main")) && Collections.singletonList("TabooLib").equals(descriptor.get("depends"))
                        && !descriptor.containsKey("softDepends"), descriptors[i] + " 共享入口或依赖不正确", result);
                Class<?> entry = consumer.loadClass(main);
                require(entry.getClassLoader() == consumer && entry.getSuperclass() == provider.loadClass("taboolib.platform." + platforms[i] + "Plugin"),
                        platforms[i] + " 入口必须在消费者内定义并继承提供者的入口", result);
                entry.getConstructor().newInstance();
            }
        }
        write(root, "build.gradle", script + "taboolib { env { sharedTabooLibFallback = true; sharedTabooLibProviderName = 'MyLib' } }\n");
        result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile())) {
            for (String name : descriptors) {
                Map<?, ?> descriptor = new Yaml().load(readJarText(file, name));
                require(Collections.singletonList("MyLib").equals(descriptor.get("softDepends")) && !descriptor.containsKey("depends"),
                        name + " 回退包应软依赖自定义提供者", result);
            }
        }
        write(root, "build.gradle", script + "taboolib { env { bundleModules = true } }\n");
        result = run(root, "jar");
        try (JarFile file = new JarFile(jar.toFile())) {
            for (int i = 0; i < platforms.length; i++) {
                Map<?, ?> descriptor = new Yaml().load(readJarText(file, descriptors[i]));
                require(("fixture.taboolib.platform." + platforms[i] + "Plugin").equals(descriptor.get("main"))
                                && !descriptor.containsKey("depends") && !descriptor.containsKey("softDepends")
                                && file.getJarEntry("fixture/Bridge__TabooLib" + platforms[i] + "Main.class") == null,
                        descriptors[i] + " 独立包应使用重定位入口且不依赖提供者", result);
            }
        }
    }

    /** 用实际打包的类验证共享引用能在提供者中解析，兼容依赖不能因前缀相似而被过滤。 */
    private static void requireSharedKotlinPackaging(Path parent) throws Exception {
        Path root = parent.resolve("shared-kotlin");
        write(root, "settings.gradle", "rootProject.name = 'runtime'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\nkotlin.stdlib.default.dependency=false\n");
        write(root, "src/main/java/kotlin/Unit.java", "package kotlin; public class Unit {}");
        write(root, "src/main/java/kotlin/Metadata.java", "package kotlin;"
                + " @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)"
                + " public @interface Metadata { String[] d1(); String[] d2(); }");
        write(root, "src/main/java/kotlinx/coroutines/Job.java", "package kotlinx.coroutines; public interface Job {}");
        write(root, "src/main/java/kotlin1822/Legacy.java", "package kotlin1822; public class Legacy {}");
        write(root, "src/main/java/fixture/Consumer.java", "package fixture;"
                + " @kotlin.Metadata(d1={\"Lkotlin/Unit;\"}, d2={\"Ltaboolib/common/TabooLib;\","
                + " \"(Lkotlin/Unit;)Lkotlinx/coroutines/Job;\"}) public class Consumer {"
                + " public kotlin.Unit unit; public kotlinx.coroutines.Job job;"
                + " public static Class<?> lookup() throws Exception { return Class.forName(\"kotlinx.coroutines.Job\"); } }");
        write(root, "build.gradle", "plugins { id 'java'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                + "def mode = providers.gradleProperty('mode').get()\n"
                + "if (mode == 'oldKotlin') apply plugin: 'org.jetbrains.kotlin.jvm'\n"
                + "tasks.named('jar').get()\n"
                + "taboolib {\n"
                + "    version {\n"
                + "        if (mode == 'manual') coroutines = null\n"
                + "        if (mode == 'oldKotlin') coroutines = '1.7.3'\n"
                + "        if (mode == 'provider') skipTabooLibRelocate = true\n"
                + "        if (mode in ['fallback', 'pinned']) coroutines = '1.8.1'\n"
                + "        skipKotlinRelocate = mode == 'raw'; skipPlatformFile = true\n"
                + "    }\n"
                + "    env { bundleModules = mode in ['standalone', 'provider']; sharedTabooLibFallback = mode == 'fallback' }\n"
                + "}\n"
                + "if (mode in ['standalone', 'slim', 'pinned', 'manual', 'oldKotlin']) {\n"
                + "    def expected = mode == 'manual' ? [] : [mode in ['standalone', 'oldKotlin'] ? '1.7.3' : '1.8.1']\n"
                + "    [configurations.compileOnly, configurations.testImplementation].each { cfg ->\n"
                + "        assert cfg.dependencies.findAll { it.name == 'kotlinx-coroutines-core' }*.version == expected\n"
                + "    }\n"
                + "}\n"
                + "if (mode == 'provider') tasks.jar { exclude 'fixture/**' }\n"
                + "configurations.compileOnly.dependencies.clear()\n");
        Path jar = root.resolve("build/libs/runtime-1.0.jar");
        String independentKotlin;
        BuildResult result = run(root, "jar", "-Pmode=standalone");
        try (JarFile file = new JarFile(jar.toFile());
             URLClassLoader plugin = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null)) {
            Properties version = readJarProperties(file, "version");
            independentKotlin = "kotlin" + version.getProperty("kotlin").replaceAll("[._-]", "");
            require("false".equals(version.getProperty("skip-kotlin-download")), "独立包应保留下载配置", result);
            require(!version.containsKey("kotlin-relocation"), "独立包不能启用固定包名", result);
            require("1.7.3".equals(version.getProperty("kotlin-coroutines")), "独立包保留原有默认版本", result);
            requireJarEntry(file, independentKotlin + "/Unit.class");
            requireJarEntry(file, independentKotlin + "x/coroutines173/Job.class");
            require(plugin.loadClass("fixture.Consumer").getField("job").getType() ==
                    plugin.loadClass(independentKotlin + "x.coroutines173.Job"), "独立包必须解析自身协程", result);
        }
        result = run(root, "jar", "-Pmode=provider");
        Path runtime = Files.copy(jar, root.resolve("runtime.jar"));
        try (JarFile file = new JarFile(runtime.toFile())) {
            Properties version = readJarProperties(file, "version");
            require("shared".equals(version.getProperty("kotlin-relocation"))
                            && "false".equals(version.getProperty("skip-kotlin-download")),
                    "自建提供者仍应管理自己的运行库", result);
            requireJarEntry(file, "taboolib/kotlin/Unit.class");
            requireJarEntry(file, "taboolib/kotlinx/coroutines/Job.class");
        }
        String kotlin = "taboolib/kotlin";
        result = run(root, "jar", "-Pmode=slim");
        try (JarFile file = new JarFile(jar.toFile());
             URLClassLoader provider = new URLClassLoader(new URL[]{runtime.toUri().toURL()}, null);
             URLClassLoader consumer = new URLClassLoader(new URL[]{jar.toUri().toURL()}, provider)) {
            Properties sharedVersion = readJarProperties(file, "version");
            require("shared".equals(sharedVersion.getProperty("kotlin-relocation")), "共享包缺少固定包名标记", result);
            require("2.3.21".equals(sharedVersion.getProperty("kotlin")), "纯 Java 共享包记录默认 Kotlin 版本", result);
            require("1.8.1".equals(sharedVersion.getProperty("kotlin-coroutines")),
                    "未配置协程版本的共享消费者应使用提供者的 1.8.1", result);
            require("true".equals(sharedVersion.getProperty("skip-kotlin-download")),
                    "共享包不应下载第二份运行库", result);
            require(file.getJarEntry(kotlin + "/Unit.class") == null && file.getJarEntry(kotlin + "x/coroutines/Job.class") == null
                            && file.getJarEntry("kotlin/Unit.class") == null && file.getJarEntry("kotlinx/coroutines/Job.class") == null,
                    "共享包不应内嵌同版本运行库", result);
            requireJarEntry(file, "kotlin1822/Legacy.class");
            requireJarEntry(file, "kotlin/Metadata.class");
            Class<?> type = consumer.loadClass("fixture.Consumer");
            Annotation metadata = type.getDeclaredAnnotations()[0];
            require("kotlin.Metadata".equals(metadata.annotationType().getName())
                            && Arrays.equals((String[]) metadata.annotationType().getMethod("d1").invoke(metadata),
                            new String[]{"Lkotlin/Unit;"})
                            && Arrays.equals((String[]) metadata.annotationType().getMethod("d2").invoke(metadata),
                            new String[]{"Ltaboolib/common/TabooLib;", "(Ltaboolib/kotlin/Unit;)Ltaboolib/kotlinx/coroutines/Job;"}),
                    "共享包只改写元数据中的运行库类型描述，保留注解名、序列化数据和框架路径", result);
            require(type.getClassLoader() == consumer && type.getField("unit").getType() == provider.loadClass("taboolib.kotlin.Unit")
                            && type.getField("job").getType() == provider.loadClass("taboolib.kotlinx.coroutines.Job")
                            && type.getMethod("lookup").invoke(null) == type.getField("job").getType(),
                    "共享消费者的类型引用和反射查找必须同时指向提供者", result);
        }
        requireOutcome(run(root, "jar", "-Pmode=slim"), ":jar", TaskOutcome.UP_TO_DATE);
        result = run(root, "jar", "-Pmode=pinned");
        try (JarFile file = new JarFile(jar.toFile())) {
            requireJarEntry(file, "fixture/Consumer.class");
            require("1.8.1".equals(readJarProperties(file, "version").getProperty("kotlin-coroutines")),
                    "显式指定提供者版本时应保留正确元数据", result);
            require(file.getJarEntry("taboolib/kotlinx/coroutines/Job.class") == null, "指定相同版本仍须共享", result);
        }
        // 此离线夹具只用 Kotlin 插件报告旧编译版本，消费类由 javac 生成。
        // 不序列化空的 compileKotlin 任务，避免 TestKit 为它解析未使用的脚本编译器。
        result = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments("jar", "-Pmode=oldKotlin", "--offline", "--console=plain").build();
        try (JarFile file = new JarFile(jar.toFile())) {
            Properties version = readJarProperties(file, "version");
            require("1.9.24".equals(version.getProperty("kotlin")) && "1.7.3".equals(version.getProperty("kotlin-coroutines")),
                    "旧版消费工程应保留编译版本", result);
            require("shared".equals(version.getProperty("kotlin-relocation")) && "true".equals(version.getProperty("skip-kotlin-download")),
                    "旧编译版本不能触发第二套运行库下载", result);
        }
        // 只替换提供者的实现，第二次仍用原来的消费者 JAR 和全新的加载器。
        byte[] oldConsumer = Files.readAllBytes(jar);
        for (int generation : new int[]{1, 2}) {
            Path providerDir = Files.createDirectories(root.resolve("provider-" + generation));
            for (String name : Arrays.asList("taboolib.kotlin.Unit", "taboolib.kotlinx.coroutines.Job")) {
                Path path = providerDir.resolve(name.replace('.', '/') + ".class");
                Files.createDirectories(path.getParent());
                Files.write(path, compileMinimalClass(root, name, generation));
            }
            try (URLClassLoader provider = new URLClassLoader(new URL[]{providerDir.toUri().toURL()}, null);
                 URLClassLoader consumer = new URLClassLoader(new URL[]{jar.toUri().toURL()}, provider)) {
                Class<?> type = consumer.loadClass("fixture.Consumer");
                for (String field : Arrays.asList("unit", "job")) {
                    Class<?> actual = type.getField(field).getType();
                    require(actual.getClassLoader() == provider && actual.getField("GENERATION").getInt(null) == generation,
                            "旧消费者未解析到本次启动的运行库", result);
                }
                require(type.getMethod("lookup").invoke(null) == provider.loadClass("taboolib.kotlinx.coroutines.Job"),
                        "运行库升级后反射结果错误", result);
            }
            require(Arrays.equals(oldConsumer, Files.readAllBytes(jar)), "升级提供者时不能修改消费者", result);
        }
        result = run(root, "jar", "-Pmode=fallback");
        try (JarFile file = new JarFile(jar.toFile())) {
            require(!readJarProperties(file, "version").containsKey("kotlin-relocation"), "回退包不应使用共享包名", result);
            require("false".equals(readJarProperties(file, "version").getProperty("skip-kotlin-download")),
                    "回退包必须保留自托管能力", result);
            requireJarEntry(file, independentKotlin + "/Unit.class");
            requireJarEntry(file, independentKotlin + "x/coroutines181/Job.class");
        }
        result = run(root, "jar", "-Pmode=raw");
        try (JarFile file = new JarFile(jar.toFile())) {
            require("false".equals(readJarProperties(file, "version").getProperty("skip-kotlin-download")),
                    "关闭重定位时不得假定提供者存在原包名运行库", result);
            requireJarEntry(file, "kotlin/Unit.class");
            requireJarEntry(file, "kotlinx/coroutines/Job.class");
        }
        result = run(root, "jar", "-Pmode=manual");
        try (JarFile file = new JarFile(jar.toFile())) {
            require(file.getJarEntry(kotlin + "/Unit.class") == null, "标准库仍应共享", result);
            require("null".equals(readJarProperties(file, "version").getProperty("kotlin-coroutines")),
                    "显式关闭协程后不得恢复默认版本", result);
            requireJarEntry(file, "kotlinx/coroutines/Job.class");
        }
    }

    private static void requireInvalidMode(Path parent, Path repository, String name, String options, String conflicting) throws Exception {
        Path root = parent.resolve(name);
        write(root, "settings.gradle", "rootProject.name = '" + name + "'\n");
        write(root, "build.gradle", "plugins { id 'java'; id 'top.wcpe.taboolib' }\n"
                + "repositories.clear()\nrepositories { maven { url = uri('" + repository.toUri() + "') } }\n"
                + "taboolib {\n"
                + "    env { modules.clear(); install('platform-bukkit'); " + options + " }\n"
                + "    version { taboolib = '6.4.0'; coroutines = null }\n"
                + "}\n");
        BuildResult failure = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments("jar", "--offline", "--console=plain").buildAndFail();
        // 单独匹配开关名，避免把 sharedTabooLibFallback 的前缀误判为 sharedTabooLib。
        require(java.util.regex.Pattern.compile("\\bsharedTabooLib\\b").matcher(failure.getOutput()).find()
                        && failure.getOutput().contains(conflicting),
                "非法组合应报告 sharedTabooLib 和 " + conflicting, failure);
    }

    private static void requireSharedExternalIocVariant(Path parent, Path repository, Packaging mode) throws Exception {
        String name = "external-ioc-" + mode.name().toLowerCase(java.util.Locale.ROOT);
        boolean shared = mode == Packaging.SLIM || mode == Packaging.FALLBACK || mode == Packaging.DEFAULT_SHARED;
        boolean bundled = mode == Packaging.STANDALONE || mode == Packaging.PROVIDER;
        boolean originalPackage = shared || mode == Packaging.PROVIDER;
        String providerNode = shared ? (mode == Packaging.FALLBACK ? "softdepend" : "depend") : null;
        Path root = parent.resolve(name);
        Files.createDirectories(root);
        write(root, "settings.gradle", "rootProject.name = '" + name + "'\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\n");
        String repositoryUri = repository.toUri().toString();
        write(root, "build.gradle",
                "plugins { id 'java'; id 'top.wcpe.taboolib' }\n"
                        + "group = 'fixture'; version = '1.0'\n"
                        + "repositories.clear()\nrepositories { maven { url = uri('" + repositoryUri + "') } }\n"
                        + "dependencies { taboo 'top.wcpe.taboolib.ioc:taboolib-ioc:1.0' }\n"
                        // 只排除无关的第三方库，保留插件注入的编译和测试依赖。
                        + "configurations.compileClasspath.exclude group: 'com.mojang', module: 'datafixerupper'\n"
                        + "taboolib {\n"
                        + "    relocate 'top.wcpe.taboolib.ioc', 'fixture.relocated.ioc'\n"
                        + (mode == Packaging.DEFAULT_SHARED
                        ? "    env { modules.clear(); install('platform-bukkit', 'fixture-module') }\n"
                        : "    env { modules.clear(); install('platform-bukkit', 'fixture-module'); sharedTabooLib = " + shared
                        + "; sharedTabooLibFallback = " + (mode == Packaging.FALLBACK) + "; bundleModules = " + bundled + " }\n")
                        + "    version { taboolib = '6.4.0'; coroutines = null; skipKotlinRelocate = true"
                        + (mode == Packaging.PROVIDER ? "; skipTabooLibRelocate = true" : "") + " }\n"
                        + "    description { desc('外部 IOC 边界：" + name + "') }\n"
                        + "}\n"
                        + "tasks.register('verifyTestRuntime', JavaExec) {\n"
                        + "    classpath = sourceSets.test.runtimeClasspath\n"
                        + "    mainClass.set('fixture.VerifyTestRuntime')\n"
                        + "}\n");
        write(root, "src/main/java/fixture/Consumer.java",
                "package fixture; public class Consumer extends taboolib.platform.BukkitPlugin {\n"
                        + "    public void start() { taboolib.module.fixture.Entry.init(); }\n}\n");
        write(root, "src/test/java/fixture/VerifyTestRuntime.java",
                "package fixture; public class VerifyTestRuntime { public static void main(String[] args) {\n"
                        + "    taboolib.module.fixture.Entry.init(); new Consumer().start();\n} }\n");

        BuildResult result = run(root, "jar", "verifyTestRuntime");
        requireOutcome(result, ":verifyTestRuntime", TaskOutcome.SUCCESS);
        Path jar = root.resolve("build/libs/" + name + "-1.0.jar");
        String relocated = "fixture/relocated/ioc/bean/BeanContainer.class";
        String original = "top/wcpe/taboolib/ioc/bean/BeanContainer.class";
        try (JarFile file = new JarFile(jar.toFile())) {
            requireJarEntry(file, relocated);
            if (file.getJarEntry(original) != null) {
                throw new AssertionError("用户声明的 relocate 未作用于外部 IOC 类：" + name);
            }
            requireJarEntry(file, "fixture/Consumer.class");
            requireFrameworkClass(file, "taboolib/platform/BukkitPlugin.class", mode != Packaging.SLIM && mode != Packaging.DEFAULT_SHARED, originalPackage, result);
            requireFrameworkClass(file, "taboolib/platform/impl/BukkitPlatform.class", bundled, originalPackage, result);
            requireFrameworkClass(file, "taboolib/module/fixture/Entry.class", bundled, originalPackage, result);
            Properties version = readJarProperties(file, "version");
            require("6.4.0".equals(version.getProperty("taboolib"))
                            && Boolean.toString(originalPackage).equals(version.getProperty("skip-taboolib-relocate")),
                    "框架版本或重定位开关不正确：" + name, result);
            Properties env = readJarProperties(file, "env");
            String modules = "fixture-module,platform-bukkit,platform-bukkit-impl";
            require((bundled ? "" : modules).equals(env.getProperty("module"))
                            && (bundled ? modules : "").equals(env.getProperty("bundled-modules")),
                    "下载与内嵌模块清单不正确：" + name + " " + env, result);
            if (bundled) {
                Properties inits = readJarProperties(file, "bundled");
                require(inits.size() == 2 && "init".equals(inits.getProperty("module.fixture.Entry"))
                                && "init".equals(inits.getProperty("platform.impl.BukkitPlatform")),
                        "内嵌模块的初始化入口不正确：" + name + " " + inits, result);
            } else {
                require(file.getJarEntry("META-INF/taboolib/bundled.properties") == null,
                        "非内嵌模式不应生成初始化清单：" + name, result);
            }
            String pluginYml = readJarText(file, "plugin.yml");
            String expectedMain = shared
                    ? "fixture." + name.replaceAll("[^A-Za-z0-9_]", "_") + "__TabooLibMain"
                    : (originalPackage ? "" : "fixture.") + "taboolib.platform.BukkitPlugin";
            requireJarEntry(file, expectedMain.replace('.', '/') + ".class");
            require(pluginYml.contains("main: " + expectedMain), "外部 IOC 夹具的 plugin.yml 主类不正确：" + name, result);
            if (providerNode == null) {
                require(!hasYamlDependency(pluginYml, "depend", "TabooLib")
                                && !hasYamlDependency(pluginYml, "softdepend", "TabooLib"),
                        "非共享模式不应注入 TabooLib 提供者依赖：" + name, result);
            } else {
                String otherNode = providerNode.equals("depend") ? "softdepend" : "depend";
                require(hasYamlDependency(pluginYml, providerNode, "TabooLib")
                                && !hasYamlDependency(pluginYml, otherNode, "TabooLib"),
                        "共享模式应只声明 " + providerNode + " TabooLib 提供者依赖：" + name, result);
            }
            require(!pluginYml.contains("top.wcpe.taboolib.ioc") && !pluginYml.contains("taboolib-ioc"),
                    "外部 IOC 构件不应被当作 plugin.yml 提供者依赖：" + name, result);
        }
    }

    private static void requireFrameworkClass(JarFile file, String path, boolean bundled, boolean original, BuildResult result) {
        require((file.getJarEntry(path) != null) == (bundled && original)
                        && (file.getJarEntry("fixture/" + path) != null) == (bundled && !original),
                "框架类的内嵌或重定位不正确：" + file.getName() + " " + path, result);
    }

    static Properties readJarProperties(JarFile file, String name) throws Exception {
        Properties properties = new Properties();
        properties.load(new java.io.StringReader(readJarText(file, "META-INF/taboolib/" + name + ".properties")));
        return properties;
    }

    /** 本地仓库只提供新分组的框架构件，分别模拟没有入口的平台和有入口的可选模块。 */
    static void writeExternalIocMavenArtifact(Path repository) throws Exception {
        writeExternalMavenArtifact(repository, "top.wcpe.taboolib.ioc", "taboolib-ioc", "1.0",
                "top.wcpe.taboolib.ioc.bean.BeanContainer", null);
        writeExternalMavenArtifact(repository, "top.wcpe.taboolib", "platform-bukkit", "6.4.0",
                "taboolib.platform.BukkitPlugin", null);
        // 消费者仅声明平台，由打包模式补全其实现，类和初始化入口都必须随之内嵌。
        writeExternalMavenArtifact(repository, "top.wcpe.taboolib", "platform-bukkit-impl", "6.4.0",
                "taboolib.platform.impl.BukkitPlatform", "main=platform.impl.BukkitPlatform\nmain-method=init\n");
        writeExternalMavenArtifact(repository, "top.wcpe.taboolib", "fixture-module", "6.4.0",
                "taboolib.module.fixture.Entry", "main=module.fixture.Entry\nmain-method=init\n");
    }

    static void writeExternalMavenArtifact(Path repository, String group, String artifact, String version,
                                                   String className, String extra) throws Exception {
        String groupPath = group.replace('.', '/');
        String artifactPath = groupPath + "/" + artifact + "/" + version + "/" + artifact + "-" + version;
        Path jarPath = repository.resolve(artifactPath + ".jar");
        Files.createDirectories(jarPath.getParent());
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jarPath))) {
            JarEntry entry = new JarEntry(className.replace('.', '/') + ".class");
            entry.setTime(0L);
            output.putNextEntry(entry);
            output.write(compileMinimalClass(repository, className));
            output.closeEntry();
            if (extra != null) {
                JarEntry metadata = new JarEntry("META-INF/taboolib/extra.properties");
                metadata.setTime(0L);
                output.putNextEntry(metadata);
                output.write(extra.getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        write(repository, artifactPath + ".pom",
                "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">"
                        + "<modelVersion>4.0.0</modelVersion>"
                        + "<groupId>" + group + "</groupId>"
                        + "<artifactId>" + artifact + "</artifactId><version>" + version + "</version>"
                        + "</project>\n");
    }

    /** 使用 JDK 编译器生成真实 Java 8 类，避免手写常量池掩盖类路径断言。 */
    private static byte[] compileMinimalClass(Path repository, String className) throws Exception {
        return compileMinimalClass(repository, className, 0);
    }

    private static byte[] compileMinimalClass(Path repository, String className, int generation) throws Exception {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new AssertionError("功能夹具需要完整 JDK 编译器");
        }
        int separator = className.lastIndexOf('.');
        String packageName = separator < 0 ? "" : className.substring(0, separator);
        String simpleName = separator < 0 ? className : className.substring(separator + 1);
        Path root = Files.createTempDirectory(repository, "taboolib-functional-compiler-");
        try {
            String sourceName = "src/" + className.replace('.', '/') + ".java";
            String source = (packageName.isEmpty() ? "" : "package " + packageName + ";\n")
                    + "public class " + simpleName + " { public static void init() {}"
                    + (generation == 0 ? "" : " public static final int GENERATION = " + generation + ";") + " }\n";
            write(root, sourceName, source);
            Path classes = root.resolve("classes");
            Files.createDirectories(classes);
            int exit = compiler.run(null, null, null, "-source", "8", "-target", "8", "-d",
                    classes.toString(), root.resolve(sourceName).toString());
            if (exit != 0) {
                throw new AssertionError("无法编译本地 Maven 夹具类：" + className);
            }
            return Files.readAllBytes(classes.resolve(className.replace('.', '/') + ".class"));
        } finally {
            try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }

    static String readJarText(JarFile file, String name) throws Exception {
        JarEntry entry = file.getJarEntry(name);
        if (entry == null) {
            throw new AssertionError("JAR 缺少条目：" + name);
        }
        try (java.io.InputStream input = file.getInputStream(entry);
             java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int size;
            while ((size = input.read(buffer)) != -1) {
                output.write(buffer, 0, size);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String buildScript(String description, String classifier) {
        return "plugins { id 'java-library'; id 'top.wcpe.taboolib' }\n"
                + "group = 'fixture'; version = '1.0'\n"
                + "taboolib {\n"
                + "    " + classifier + "\n"
                + "    relocate 'fixture.before', 'fixture.after'\n"
                + "    env { install('platform-bukkit') }\n"
                + "    version { taboolib = null; coroutines = null; skipKotlinRelocate = true; skipTabooLibRelocate = true }\n"
                + "    description { desc('" + description + "') }\n"
                + "}\n"
                + "dependencies { taboo project(':library') }\n"
                + "afterEvaluate { configurations.compileOnly.dependencies.clear() }\n"
                + "tasks.named('jar') { dependsOn(':library:jar') }\n";
    }

    static BuildResult run(Path root, String... tasks) {
        String[] arguments = Arrays.copyOf(tasks, tasks.length + 6);
        arguments[tasks.length] = "--configuration-cache";
        arguments[tasks.length + 1] = "--configuration-cache-problems=fail";
        arguments[tasks.length + 2] = "--build-cache";
        arguments[tasks.length + 3] = "--stacktrace";
        arguments[tasks.length + 4] = "--console=plain";
        arguments[tasks.length + 5] = "--offline";
        BuildResult result = GradleRunner.create().withProjectDir(root.toFile())
                .withPluginClasspath().withArguments(arguments).build();
        try {
            Files.write(root.resolve("run-" + System.nanoTime() + ".log"), result.getOutput().getBytes(StandardCharsets.UTF_8));
        } catch (Exception error) {
            throw new AssertionError("无法保存回归日志", error);
        }
        return result;
    }

    static void requireOutcome(BuildResult result, String task, TaskOutcome expected) {
        require(result.task(task) != null && result.task(task).getOutcome() == expected,
                task + " 应为 " + expected + "，实际为 " + (result.task(task) == null ? "未运行" : result.task(task).getOutcome()), result);
    }

    static void require(boolean condition, String message, BuildResult result) {
        if (!condition) {
            throw new AssertionError(message + "\n" + result.getOutput());
        }
    }

    private static void requireEntry(Path path, String name, String expected) throws Exception {
        try (JarFile file = new JarFile(path.toFile())) {
            if (file.getJarEntry(name) == null) {
                throw new AssertionError("JAR 缺少条目：" + name);
            }
            byte[] content;
            try (java.io.InputStream input = file.getInputStream(file.getJarEntry(name));
                 java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int size;
                while ((size = input.read(buffer)) != -1) {
                    output.write(buffer, 0, size);
                }
                content = output.toByteArray();
            }
            if (!new String(content, StandardCharsets.UTF_8).contains(expected)) {
                throw new AssertionError("JAR 条目内容不匹配：" + name);
            }
        }
    }

    private static void requireRelocatedClass(Path jar) throws Exception {
        try (java.net.URLClassLoader loader = new java.net.URLClassLoader(
                new java.net.URL[]{jar.toUri().toURL()}, null)) {
            Object value = loader.loadClass("fixture.after.Example").getMethod("value").invoke(null);
            if (!"正常重定位".equals(value)) {
                throw new AssertionError("重定位后类的真实调用结果不正确");
            }
        }
    }

    private static void requireRawJar(Path jar) throws Exception {
        try (JarFile file = new JarFile(jar.toFile())) {
            if (file.getJarEntry("plugin.yml") != null || file.getJarEntry("fixture/after/Example.class") != null
                    || file.getJarEntry("fixture/before/Example.class") == null) {
                throw new AssertionError("禁用或排除 taboolibMainTask 后必须保留原始 jar");
            }
        }
    }

    static void write(Path root, String name, String content) throws Exception {
        Path path = root.resolve(name);
        Files.createDirectories(path.getParent());
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }
}
