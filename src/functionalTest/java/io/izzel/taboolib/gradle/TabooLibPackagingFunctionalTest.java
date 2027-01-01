package io.izzel.taboolib.gradle;

import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.yaml.snakeyaml.Yaml;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.jar.JarFile;

import static io.izzel.taboolib.gradle.TabooLibCacheFunctionalTest.*;

/** 使用真实消费构建检查最终描述、入口、工程依赖以及可恢复的任务输出。 */
final class TabooLibPackagingFunctionalTest {

    static void runAll(Path parent) throws Exception {
        Path repository = parent.resolve("dual-repo");
        writeExternalIocMavenArtifact(repository);
        writeExternalMavenArtifact(repository, "com.mojang", "datafixerupper", "4.0.26", "fixture.DataFixer", null);
        String settings = "buildCache { local { directory = file('local-cache') } }\n"
                + "dependencyResolutionManagement {\n"
                + "    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)\n"
                + "    repositories { maven { url = uri('" + repository.toUri() + "') } }\n}\n";
        singleProject(parent.resolve("双包 example"), settings);
        compositeBuild(parent.resolve("composite"), settings);
    }

    private static final String PROPERTIES = "taboolib.projectRepositories=false\n"
            + "org.gradle.jvmargs=-Xmx512m -Dfile.encoding=UTF-8\norg.gradle.workers.max=2\n";

    private static void singleProject(Path root, String settings) throws Exception {
        write(root, "settings.gradle", "rootProject.name='example'\n" + settings);
        write(root, "gradle.properties", PROPERTIES);
        String script = "import io.izzel.taboolib.gradle.PackagingMode\n"
                + "plugins { id 'java'; id 'top.wcpe.taboolib' }\n"
                + "group='fixture'; version='1.0'\n"
                + "tasks.named('jar').get().from('custom')\n"
                + "tasks.jar { manifest { attributes('Entry-Test': 'test') } }\n"
                + "dependencies { taboo 'top.wcpe.taboolib.ioc:taboolib-ioc:1.0' }\n"
                + "taboolib {\n"
                + "  frameworkVersion = '6.4.0'; coroutinesVersion = null\n"
                + "  packaging(PackagingMode.SHARED, PackagingMode.EMBEDDED)\n"
                + "  env.modules.clear(); install('platform-bukkit', 'fixture-module')\n"
                + "  plugin { name = 'Example'; description = '示例'; authors('测试')\n"
                + "    dependencies { required('CoreLib'); optional('Vault') }\n"
                + "    bukkit { apiVersion = '1.21'; dependencies { optional('LocalHook') } }\n"
                + "  }\n"
                + "  runtime { debug = true; directories { libraries = 'libs' } }\n"
                + "  relocation { relocate('top.wcpe.taboolib.ioc', 'fixture.ioc') }\n"
                + "}\n";
        write(root, "build.gradle", script);
        write(root, "custom/extra.txt", "业务资源");
        write(root, "src/main/java/fixture/Consumer.java",
                "package fixture; public class Consumer { public void start(){taboolib.module.fixture.Entry.init();} }");
        Path shared = root.resolve("build/libs/example-1.0.jar");
        Path embedded = root.resolve("build/libs/example-1.0-embedded.jar");
        BuildResult first = run(root, "build");
        requireOutcome(first, ":verifyTabooLibPackaging", TaskOutcome.SUCCESS);
        for (Path file : Arrays.asList(shared, embedded)) {
            boolean slim = file.equals(shared);
            try (JarFile jar = new JarFile(file.toFile())) {
                require("test".equals(jar.getManifest().getMainAttributes().getValue("Entry-Test")), "清单丢失", first);
                require("业务资源".equals(readJarText(jar, "extra.txt")), "自定义资源丢失", first);
                requireJarEntry(jar, "fixture/ioc/bean/BeanContainer.class");
                requireJarEntry(jar, "fixture/Consumer.class");
                Map<?, ?> plugin = new Yaml().load(readJarText(jar, "plugin.yml"));
                require((slim ? Arrays.asList("CoreLib", "TabooLib") : Collections.singletonList("CoreLib"))
                        .equals(plugin.get("depend")), "提供者依赖串入其他产物", first);
                require(Arrays.asList("Vault", "LocalHook").equals(plugin.get("softdepend")), "平台软依赖错误", first);
                require("Example".equals(plugin.get("name")) && "1.21".equals(String.valueOf(plugin.get("api-version")))
                        && "示例".equals(plugin.get("description")), "插件信息错误", first);
                requireJarEntry(jar, plugin.get("main").toString().replace('.', '/') + ".class");
                require("libs".equals(readJarProperties(jar, "env").getProperty("file-libs")), "运行目录错误", first);
                require(slim == "shared".equals(readJarProperties(jar, "version").getProperty("kotlin-relocation")),
                        "运行库策略错误", first);
                require(slim == (jar.getJarEntry("fixture/taboolib/platform/BukkitPlugin.class") == null),
                        "共享包内出现框架或内嵌包缺少框架", first);
                if (!slim) {
                    require("init".equals(readJarProperties(jar, "bundled").getProperty("platform.impl.BukkitPlatform")),
                            "缺失隐式平台实现的初始化入口", first);
                    try (URLClassLoader loader = new URLClassLoader(new URL[]{file.toUri().toURL()}, null)) {
                        Class<?> type = loader.loadClass("fixture.Consumer");
                        type.getMethod("start").invoke(type.getConstructor().newInstance());
                    }
                }
            }
        }
        BuildResult second = run(root, "build");
        requireOutcome(second, ":jar", TaskOutcome.UP_TO_DATE);
        requireOutcome(second, ":taboolibEmbeddedJar", TaskOutcome.UP_TO_DATE);
        byte[] initial = Files.readAllBytes(embedded);
        Files.delete(embedded);
        BuildResult restored = run(root, "build");
        requireOutcome(restored, ":jar", TaskOutcome.UP_TO_DATE);
        requireOutcome(restored, ":taboolibEmbeddedJar", TaskOutcome.FROM_CACHE);
        require(Arrays.equals(initial, Files.readAllBytes(embedded)), "内嵌缓存恢复后内容改变", restored);
        byte[] originalShared = Files.readAllBytes(shared);
        run(root, "clean");
        BuildResult cleanBuild = run(root, "build");
        requireOutcome(cleanBuild, ":jar", TaskOutcome.FROM_CACHE);
        requireOutcome(cleanBuild, ":taboolibEmbeddedJar", TaskOutcome.FROM_CACHE);
        require(Arrays.equals(initial, Files.readAllBytes(embedded)), "完整缓存恢复后内嵌包内容改变", cleanBuild);
        BuildResult forced = run(root, "assemble", "--rerun-tasks");
        require(Arrays.equals(originalShared, Files.readAllBytes(shared))
                        && Arrays.equals(initial, Files.readAllBytes(embedded)), "强制重建改变了产物", forced);

        String both = "packaging(PackagingMode.SHARED, PackagingMode.EMBEDDED)";
        write(root, "build.gradle", script.replace(both, "packaging(PackagingMode.SHARED)"));
        BuildResult slim = run(root, "clean", "build");
        require(slim.task(":taboolibEmbeddedJar") == null && !Files.exists(embedded)
                && Arrays.equals(originalShared, Files.readAllBytes(shared)), "共享单包与双包模式不一致", slim);

        write(root, "build.gradle", script.replace(both, "packaging(PackagingMode.EMBEDDED)"));
        BuildResult full = run(root, "clean", "build");
        try (JarFile jar = new JarFile(shared.toFile())) {
            require(full.task(":taboolibEmbeddedJar") == null && jar.getJarEntry("META-INF/taboolib/bundled.properties") != null,
                    "内嵌单包应保留主归档名称", full);
        }

        write(root, "build.gradle", script.replace(both, "packaging(PackagingMode.ON_DEMAND)"));
        run(root, "clean", "assemble");
        try (JarFile jar = new JarFile(shared.toFile())) {
            requireJarEntry(jar, "fixture/taboolib/platform/BukkitPlugin.class");
            require(jar.getJarEntry("META-INF/taboolib/bundled.properties") == null, "按需下载包不应声明完整内嵌", full);
        }

        write(root, "build.gradle", script.replace(both, "role = io.izzel.taboolib.gradle.ProjectRole.PROVIDER"));
        BuildResult provider = run(root, "clean", "build");
        try (JarFile jar = new JarFile(shared.toFile())) {
            requireJarEntry(jar, "taboolib/platform/BukkitPlugin.class");
            requireJarEntry(jar, "META-INF/taboolib/bundled.properties");
            require("shared".equals(readJarProperties(jar, "version").getProperty("kotlin-relocation")),
                    "提供者没有保留共享运行库映射", provider);
        }

        write(root, "build.gradle", script + "tasks.jar { archiveFileName = '自定义.jar'; destinationDirectory = layout.buildDirectory.dir('产物') }\n"
                + "taboolib { relocation { rootPackage = 'custom.root' } }\n");
        BuildResult late = run(root, "clean", "check");
        Path custom = root.resolve("build/产物/自定义-embedded.jar");
        try (JarFile jar = new JarFile(custom.toFile())) {
            Map<?, ?> plugin = new Yaml().load(readJarText(jar, "plugin.yml"));
            require("custom.root.taboolib.platform.BukkitPlugin".equals(plugin.get("main")), "独立入口与重定位根包不符", late);
            requireJarEntry(jar, "custom/root/taboolib/platform/BukkitPlugin.class");
        }
        write(root, "build.gradle", script);
        BuildResult excluded = run(root, "clean", "build", "-x", "taboolibMainTask");
        require(excluded.task(":taboolibEmbeddedJar") == null && !Files.exists(embedded), "显式排除后仍生成副产物", excluded);
        try (JarFile jar = new JarFile(shared.toFile())) {
            require(jar.getJarEntry("plugin.yml") == null, "排除兼容任务后应保留原始归档", excluded);
        }
        for (String conflict : Arrays.asList(
                "env { bundleModules = true }",
                "env { sharedTabooLib = false }",
                "env { sharedTabooLibFallback = true }",
                "artifacts { shared { classifier='same' }; embedded { classifier='SAME' } }",
                "packaging(PackagingMode.SHARED, PackagingMode.ON_DEMAND)",
                "role = io.izzel.taboolib.gradle.ProjectRole.LIBRARY",
                "role = io.izzel.taboolib.gradle.ProjectRole.PROVIDER",
                "plugin { dependencies { required('TabooLib') } }")) {
            write(root, "build.gradle", script + "taboolib { " + conflict + " }\n");
            GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                    .withArguments("build", "--configuration-cache", "--configuration-cache-problems=fail", "--offline")
                    .buildAndFail();
        }
    }

    /** 聚合根本身不应用框架插件，装配项目从普通子模块和独立构建各取一份依赖。 */
    private static void compositeBuild(Path root, String settings) throws Exception {
        write(root, "settings.gradle", "pluginManagement { includeBuild('build-logic') }\n"
                + "rootProject.name = 'composite'\ninclude 'services:logic', 'server:plugin'\n"
                + "includeBuild('common-build')\n" + settings);
        write(root, "gradle.properties", PROPERTIES);
        write(root, "gradle/libs.versions.toml", "[versions]\nframework = '6.4.0'\n[libraries]\nutility = 'fixture:common-build:1.0'\n");
        write(root, "build-logic/settings.gradle", "rootProject.name='build-logic'\n");
        write(root, "build-logic/build.gradle", "plugins { id 'java-gradle-plugin' }\n"
                + "gradlePlugin { plugins { fixture { id='fixture.conventions'; implementationClass='fixture.Conventions' } } }\n");
        write(root, "build-logic/src/main/java/fixture/Conventions.java",
                "package fixture; import org.gradle.api.*;\n"
                        + "public class Conventions implements Plugin<Project> { public void apply(Project p) {\n"
                        + "  p.getPluginManager().apply(\"java-library\"); p.setGroup(\"fixture\"); p.setVersion(\"1.0\");\n"
                        + "  p.getTasks().named(\"jar\").get();\n"
                        + "} }\n");
        write(root, "common-build/settings.gradle", "rootProject.name='common-build'\n");
        write(root, "common-build/build.gradle", "plugins { id 'java-library' }; group='fixture'; version='1.0'\n");
        write(root, "common-build/src/main/resources/composite.txt", "复合构建");
        write(root, "services/logic/build.gradle", "import io.izzel.taboolib.gradle.ProjectRole\n"
                + "plugins { id 'fixture.conventions'; id 'top.wcpe.taboolib' }\n"
                + "taboolib { role = ProjectRole.LIBRARY; coroutinesVersion = null }\n");
        write(root, "services/logic/src/main/resources/library.txt", "本地子工程");
        write(root, "server/plugin/build.gradle.kts", "import io.izzel.taboolib.gradle.*\n"
                + "import io.izzel.taboolib.gradle.PackagingMode.*\n"
                + "plugins { id(\"fixture.conventions\"); id(\"top.wcpe.taboolib\") }\n"
                + "tasks.named<Jar>(\"jar\") { archiveBaseName.set(\"suite\") }\n"
                + "taboolib {\n"
                + "  frameworkVersion(libs.versions.framework); coroutinesVersion = null\n"
                + "  embedProjects(\":services:logic\"); embed(libs.utility)\n"
                + "  role = ProjectRole.PLUGIN; packaging(EMBEDDED, SHARED)\n"
                + "  env.modules.clear(); install(Bukkit); providerName = \"RuntimeHub\"\n"
                + "  plugin { name = \"Suite\"; authors(\"示例\"); bukkit { dependencies { required(\"CoreLib\") } } }\n"
                + "  artifacts { shared { classifier = \"shared\" }; embedded { classifier = \"standalone\" } }\n"
                + "  runtime { onUnsupportedVersion = FailureAction.DISABLE_PLUGIN; repositories { central = \"https://example.org/\" } }\n"
                + "}\n");
        String command = ":server:plugin:build";
        BuildResult first = run(root, command, "--parallel", "--configure-on-demand");
        requireOutcome(first, ":server:plugin:verifyTabooLibPackaging", TaskOutcome.SUCCESS);
        require(first.task(":services:logic:taboolibMainTask") == null, "库模块不应执行入口生成", first);
        Path base = root.resolve("server/plugin/build/libs");
        for (String suffix : Arrays.asList("shared", "standalone")) {
            Path output = base.resolve("suite-1.0-" + suffix + ".jar");
            try (JarFile jar = new JarFile(output.toFile())) {
                require("本地子工程".equals(readJarText(jar, "library.txt")), "丢失子项目资源", first);
                require("复合构建".equals(readJarText(jar, "composite.txt")), "丢失外部构建资源", first);
                Map<?, ?> descriptor = new Yaml().load(readJarText(jar, "plugin.yml"));
                require((suffix.equals("shared") ? Arrays.asList("CoreLib", "RuntimeHub") : Collections.singletonList("CoreLib"))
                        .equals(descriptor.get("depend")), "复合构建的提供者依赖有误", first);
            }
        }
        BuildResult second = run(root, command, "--parallel", "--configure-on-demand");
        requireOutcome(second, ":server:plugin:jar", TaskOutcome.UP_TO_DATE);
        requireOutcome(second, ":server:plugin:taboolibEmbeddedJar", TaskOutcome.UP_TO_DATE);
        run(root, command, "--parallel", "-Dorg.gradle.unsafe.isolated-projects=true");
        write(root, "common-build/src/main/resources/composite.txt", "更新依赖");
        BuildResult changed = run(root, command, "--parallel", "--configure-on-demand");
        requireOutcome(changed, ":server:plugin:jar", TaskOutcome.SUCCESS);
        for (String suffix : Arrays.asList("shared", "standalone")) {
            try (JarFile jar = new JarFile(base.resolve("suite-1.0-" + suffix + ".jar").toFile())) {
                require("更新依赖".equals(readJarText(jar, "composite.txt")), "未感知外部构建的资源变化", changed);
            }
        }
    }
}
