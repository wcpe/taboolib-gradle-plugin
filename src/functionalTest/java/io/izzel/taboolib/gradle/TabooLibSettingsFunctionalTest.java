package io.izzel.taboolib.gradle;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.jar.JarFile;

import static io.izzel.taboolib.gradle.TabooLibCacheFunctionalTest.*;

/** 从设置插件实际配置聚合根、多个装配模块和独立依赖构建。 */
final class TabooLibSettingsFunctionalTest {

    static void runAll(Path parent) throws Exception {
        Path root = parent.resolve("settings-dsl");
        Path repository = root.resolve("repo");
        writeExternalIocMavenArtifact(repository);
        writeExternalMavenArtifact(repository, "com.mojang", "datafixerupper", "4.0.26", "fixture.DataFixer", null);
        for (String name : Arrays.asList("common", "common-env", "common-util", "common-legacy-api",
                "common-platform-api", "common-reflex", "basic-configuration", "basic-submit-chain")) {
            writeExternalMavenArtifact(repository, "top.wcpe.taboolib", name, "6.4.0",
                    "taboolib.example." + name.replace('-', '_'), null);
        }
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx640m -Dfile.encoding=UTF-8\norg.gradle.workers.max=2\n");
        write(root, "settings.gradle.kts", "import io.izzel.taboolib.gradle.*\n"
                + "import io.izzel.taboolib.gradle.PackagingMode.*\n"
                + "plugins { id(\"top.wcpe.taboolib.settings\") }\n"
                + "rootProject.name = \"settings-dsl\"\n"
                + "include(\":api\", \":domain:core\", \":platform:server\", \":other\", \":tools\")\n"
                + "includeBuild(\"utility\")\n"
                + "dependencyResolutionManagement {\n"
                + "  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)\n"
                + "  repositories { maven { url = uri(\"repo\") } }\n"
                + "}\n"
                + "taboolib {\n"
                + "  defaults { frameworkVersion = \"6.4.0\"; coroutinesVersion = null; install(Basic); packaging(SHARED, EMBEDDED) }\n"
                + "  library(\":api\", \":domain:core\")\n"
                + "  plugin(\":platform:server\") {\n"
                + "    install(Bukkit); providerName = \"CentralProvider\"\n"
                + "    embedProjects(\":api\", \":domain:core\"); embed(\"fixture:utility:1.0\")\n"
                + "  }\n"
                + "  plugin(\":other\") { install(Bukkit); packaging(SHARED); providerName = \"OtherProvider\" }\n"
                + "}\n");
        write(root, "utility/settings.gradle", "rootProject.name='utility'\n");
        write(root, "utility/build.gradle", "plugins { id 'java-library' }; group='fixture'; version='1.0'\n");
        write(root, "utility/src/main/resources/utility.txt", "独立构建");
        String library = "plugins { id 'java-library' }\ngroup='fixture'; version='1.0'\n";
        for (String module : Arrays.asList("api", "domain/core", "tools")) {
            write(root, module + "/build.gradle", library);
            write(root, module + "/src/main/resources/" + module.replace('/', '-') + ".txt", module);
        }
        write(root, "other/build.gradle", library + "taboolib { plugin { name = 'Other' } }\n");
        write(root, "platform/server/build.gradle.kts", "plugins { java }\ngroup = \"fixture\"; version = \"1.0\"\n"
                + "taboolib {\n"
                + "  install(\"fixture-module\"); providerName = \"LocalOverride\"\n"
                + "  plugin { name = \"Gateway\"; authors(\"作者\") }\n"
                + "}\n");
        String ip = "-Dorg.gradle.unsafe.isolated-projects=true";
        BuildResult result = run(root, "build", "--parallel", ip);
        require(result.task(":jar") == null && result.task(":tools:taboolibMainTask") == null, "根或工具模块被自动装配", result);
        require(result.task(":domain:core:taboolibMainTask") == null, "库模块发生重定位", result);
        require(result.task(":other:taboolibEmbeddedJar") == null, "其他插件继承了双包选择", result);
        requireOutcome(result, ":platform:server:verifyTabooLibPackaging", TaskOutcome.SUCCESS);
        Path base = root.resolve("platform/server/build/libs/");
        for (String suffix : Arrays.asList("", "-embedded")) {
            try (JarFile jar = new JarFile(base.resolve("server-1.0" + suffix + ".jar").toFile())) {
                require("api".equals(readJarText(jar, "api.txt")), "API 内容丢失", result);
                require("domain/core".equals(readJarText(jar, "domain-core.txt")), "子模块内容丢失", result);
                require("独立构建".equals(readJarText(jar, "utility.txt")), "外部构建替换失败", result);
                Map<?, ?> plugin = new Yaml().load(readJarText(jar, "plugin.yml"));
                require("Gateway".equals(plugin.get("name")), "局部描述未生效", result);
                if (suffix.isEmpty()) {
                    require(Collections.singletonList("LocalOverride").equals(plugin.get("depend")), "局部提供者设置未生效", result);
                } else {
                    require(!plugin.containsKey("depend"), "共享声明污染独立产物", result);
                    requireJarEntry(jar, "fixture/taboolib/example/basic_configuration.class");
                    requireJarEntry(jar, "fixture/taboolib/module/fixture/Entry.class");
                }
            }
        }
        try (JarFile jar = new JarFile(root.resolve("other/build/libs/other-1.0.jar").toFile())) {
            Map<?, ?> plugin = new Yaml().load(readJarText(jar, "plugin.yml"));
            require(Collections.singletonList("OtherProvider").equals(plugin.get("depend")), "项目之间发生配置串用", result);
            require(jar.getEntry("utility.txt") == null, "依赖泄漏到另一个装配项目", result);
        }
        BuildResult again = run(root, "build", "--parallel", ip);
        requireOutcome(again, ":platform:server:jar", TaskOutcome.UP_TO_DATE);
        requireOutcome(again, ":platform:server:taboolibEmbeddedJar", TaskOutcome.UP_TO_DATE);
        buildSrc(parent.resolve("build-src"), repository);
        projectKotlinClasspath(parent.resolve("project-kotlin"));
        Files.delete(root.resolve("settings.gradle.kts"));
        write(root, "settings.gradle", "plugins { id 'top.wcpe.taboolib.settings' }\n"
                + "include 'api'\ntaboolib { library(':api'); plugin(':api') }\n");
        GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments("help", "--offline").buildAndFail();
    }

    /** buildSrc 提供通用约定，项目插件在脚本中应用，设置层只负责默认值。 */
    private static void buildSrc(Path root, Path repository) throws Exception {
        write(root, "settings.gradle", "plugins { id 'top.wcpe.taboolib.settings' }\n"
                + "rootProject.name='single'\n"
                + "dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)\n"
                + "  repositories { maven { url=uri('" + repository.toUri() + "') } } }\n"
                + "taboolib { defaults { frameworkVersion='6.4.0'; coroutinesVersion=null; install('platform-bukkit') } }\n");
        write(root, "gradle.properties", "org.gradle.jvmargs=-Xmx512m -Dfile.encoding=UTF-8\norg.gradle.workers.max=2\n");
        write(root, "buildSrc/build.gradle", "plugins { id 'java-gradle-plugin' }\n"
                + "gradlePlugin { plugins { convention { id='demo.base'; implementationClass='demo.Base' } } }\n");
        write(root, "buildSrc/src/main/java/demo/Base.java",
                "package demo; import org.gradle.api.*; public class Base implements Plugin<Project> {\n"
                        + " public void apply(Project p) { p.getPluginManager().apply(\"java\"); p.setGroup(\"demo\");"
                        + " p.setVersion(\"2.0\"); p.getTasks().named(\"jar\").get(); } }\n");
        write(root, "build.gradle", "plugins { id 'demo.base'; id 'top.wcpe.taboolib' }\n"
                + "taboolib { plugin { name = 'RootPlugin' }; install('fixture-module') }\n");
        BuildResult result = run(root, "build");
        require(result.task(":taboolibEmbeddedJar") == null, "旧工程默认构建应保留单包", result);
        try (JarFile jar = new JarFile(root.resolve("build/libs/single-2.0.jar").toFile())) {
            require("6.4.0".equals(readJarProperties(jar, "version").getProperty("taboolib")), "丢失设置层默认版本", result);
            requireJarEntry(jar, "demo/RootPlugin__TabooLibMain.class");
            require("fixture-module,platform-bukkit,platform-bukkit-impl".equals(readJarProperties(jar, "env").getProperty("module")),
                    "设置层和本地模块未合并", result);
        }
    }

    /** Kotlin 插件只出现在项目构建脚本的子类加载器，避免 TestKit 注入的父类路径掩盖错误。 */
    private static void projectKotlinClasspath(Path root) throws Exception {
        Properties metadata = new Properties();
        try (InputStream input = TabooLibSettingsFunctionalTest.class.getClassLoader()
                .getResourceAsStream("plugin-under-test-metadata.properties")) {
            metadata.load(input);
        }
        List<File> pluginClasspath = new ArrayList<>();
        List<String> kotlinClasspath = new ArrayList<>();
        for (String item : metadata.getProperty("implementation-classpath").split(Pattern.quote(File.pathSeparator))) {
            File file = new File(item);
            String name = file.getName();
            if ((name.startsWith("kotlin-") && !name.startsWith("kotlin-stdlib")) ||
                    name.startsWith("kotlinx-") || name.startsWith("trove4j-")) {
                kotlinClasspath.add("'" + file.toURI().toASCIIString().replace("'", "%27") + "'");
            } else {
                pluginClasspath.add(file);
            }
        }
        write(root, "settings.gradle", "plugins { id 'top.wcpe.taboolib.settings' }\n"
                + "rootProject.name='kotlin-consumer'\ninclude 'child'\n"
                + "taboolib { plugin(':child') { coroutinesVersion = null } }\n");
        write(root, "gradle.properties", "kotlin.stdlib.default.dependency=false\norg.gradle.workers.max=2\n");
        write(root, "child/build.gradle", "buildscript { dependencies { classpath files("
                + String.join(", ", kotlinClasspath) + ") } }\n"
                + "apply plugin: 'org.jetbrains.kotlin.jvm'\n"
                + "group='fixture'; version='1.0'\n"
                + "configurations.compileOnly.dependencies.clear()\n");
        write(root, "child/src/main/resources/fixture.txt", "独立类路径");
        // 这里仅验证插件类路径。Kotlin 1.9.24 的空编译任务开启配置缓存会要求额外的脚本编译器。
        BuildResult result = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath(pluginClasspath)
                .withArguments(":child:jar", "--no-configuration-cache", "--offline", "--stacktrace").build();
        try (JarFile file = new JarFile(root.resolve("child/build/libs/child-1.0.jar").toFile())) {
            Properties version = readJarProperties(file, "version");
            require("1.9.24".equals(version.getProperty("kotlin")) && "shared".equals(version.getProperty("kotlin-relocation")),
                    "没有读取目标模块的 Kotlin 插件版本", result);
        }
    }
}
