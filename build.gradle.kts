import org.gradle.api.publish.maven.tasks.PublishToMavenRepository
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("groovy")
    `maven-publish`
    id("java-gradle-plugin")
    id("com.gradle.plugin-publish") version "2.0.0"
    kotlin("jvm") version "1.9.24" // Keep this for compatibility
}

// 只接受 vX.Y.Z 和点分预发布标签；纯数字段不允许前导零。
val numberPart = "(?:0|[1-9][0-9]*)"
val prereleasePart = "(?:$numberPart|[0-9]*[A-Za-z-][A-Za-z0-9-]*)"
val releaseTag = Regex("""v$numberPart\.$numberPart\.$numberPart(?:-$prereleasePart(?:\.$prereleasePart)*)?""")

fun git(vararg args: String): String? {
    if (!rootDir.resolve(".git").exists()) return null
    return try {
        val output = providers.exec {
            commandLine("git", *args)
            isIgnoreExitValue = true
        }
        if (output.result.get().exitValue == 0) output.standardOutput.asText.get().trim().ifEmpty { null } else null
    } catch (_: GradleException) {
        null
    }
}

fun versionTags(filter: String) = git("tag", "--list", "v*", filter, "HEAD").orEmpty().lines().filter { releaseTag.matches(it) }

// 显式版本优先；非标签提交从最近的有效标签追加提交距离和短哈希。
val headTags = versionTags("--points-at")
val resolvedVersion = providers.gradleProperty("version").orNull?.trim()?.takeIf { it.isNotEmpty() }
    ?: headTags.firstOrNull()?.drop(1)
    ?: versionTags("--merged").takeIf { it.isNotEmpty() }?.let { tags ->
        git("describe", "--tags", "--long", "--abbrev=7", *tags.map { "--match=$it" }.toTypedArray())?.drop(1)
    } ?: "0.0.0-dev"

version = resolvedVersion
tasks.withType<PublishToMavenRepository>().configureEach {
    val tags = headTags
    doFirst {
        val versionText = publication.version
        check(repository.url.scheme == "file" || versionText.endsWith("-SNAPSHOT") || "v$versionText" in tags) {
            "远程发布要求当前提交带有与发布版本一致的有效标签：v$versionText（快照版本除外）"
        }
    }
}
if ("v$resolvedVersion" !in headTags) {
    tasks.matching { it.name == "publishPlugins" }.configureEach {
        doFirst { error("远程发布要求当前提交带有与发布版本一致的有效标签") }
    }
}

configurations {
    create("embed") {
        implementation.get().extendsFrom(this)
    }
}

val kotlinPluginTestRuntime by configurations.creating
val functionalTestSourceSet = sourceSets.create("functionalTest")

repositories {
    mavenLocal()
    mavenCentral()
}

dependencies {
    compileOnly(gradleApi())
    compileOnly(localGroovy())
    compileOnly("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.24")
    "embed"("org.ow2.asm:asm:9.9")
    "embed"("org.ow2.asm:asm-commons:9.9")
    val gson = "com.google.code.gson:gson:2.9.0"
    "embed"(gson)
    "embed"(kotlin("stdlib"))
    add(functionalTestSourceSet.implementationConfigurationName, gradleTestKit())
    add(functionalTestSourceSet.implementationConfigurationName, gson)
    add(functionalTestSourceSet.implementationConfigurationName, "org.yaml:snakeyaml:2.2")
    kotlinPluginTestRuntime("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.24")
}

tasks.pluginUnderTestMetadata {
    pluginClasspath.from(kotlinPluginTestRuntime)
}

// 使用 Gradle 自带 TestKit 执行真实消费工程，避免为了构建回归额外引入测试框架。
val functionalTest by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "验证 TabooLib 下游配置缓存、任务缓存和产物稳定性"
    dependsOn(functionalTestSourceSet.classesTaskName, tasks.pluginUnderTestMetadata)
    classpath = functionalTestSourceSet.runtimeClasspath
    mainClass.set("io.izzel.taboolib.gradle.TabooLibCacheFunctionalTest")
    args(providers.systemProperty("taboolib.functionalTest.directory")
        .getOrElse(layout.projectDirectory.dir(".tmp/cache-functional-test").asFile.absolutePath))
    args(providers.systemProperty("taboolib.functionalTest.only").getOrElse(""))
    maxHeapSize = "512m"
    jvmArgs("-Dfile.encoding=UTF-8")
}

tasks.check {
    dependsOn(functionalTest)
}

tasks.jar {
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(configurations.getByName("embed").map { if (it.isDirectory) it else zipTree(it) })
}

gradlePlugin {
    testSourceSets(functionalTestSourceSet)
    website.set("https://github.com/wcpe/taboolib-gradle-plugin")
    vcsUrl.set("https://github.com/wcpe/taboolib-gradle-plugin")

    plugins {
        create("taboolibSettings") {
            id = "top.wcpe.taboolib.settings"
            displayName = "TabooLib 多项目配置"
            description = "按 Gradle 项目路径声明 TabooLib 公共约定、模块角色和依赖"
            implementationClass = "io.izzel.taboolib.gradle.TabooLibSettingsPlugin"
            tags.set(listOf("taboolib", "minecraft", "settings"))
        }
        create("taboolib") {
            id = "top.wcpe.taboolib"
            displayName = "TabooLib Gradle Plugin"
            description = "TabooLib Gradle Plugin"
            implementationClass = "io.izzel.taboolib.gradle.TabooLibPlugin"
            tags.set(listOf("taboolib", "bukkit", "minecraft"))
        }
    }
}

publishing {
    repositories {
        maven {
            credentials {
                // 与框架使用相同的发布凭据属性名。
                username = project.findProperty("wcpeUsername").toString()
                password = project.findProperty("wcpePassword").toString()
            }
            authentication {
                create<BasicAuthentication>("basic")
            }
            val releasesRepoUrl = uri("https://maven.wcpe.top/repository/maven-releases/")
            val snapshotsRepoUrl = uri("https://maven.wcpe.top/repository/maven-snapshots/")
            url = if (version.toString().endsWith("SNAPSHOT")) snapshotsRepoUrl else releasesRepoUrl
        }
        mavenLocal()
    }
    // 不手动创建 publication：com.gradle.plugin-publish 已自动生成 pluginMaven publication
    // （artifactId = 项目名 taboolib-gradle-plugin）和 taboolibPluginMarkerMaven publication
    // （artifactId = top.wcpe.taboolib.gradle.plugin）。手动创建会与 pluginMaven 坐标重叠，
    // 导致两者发布到同一路径时 release 仓库拒绝覆盖。
}

// 产物和功能夹具均为 UTF-8；不能依赖 Windows 默认 GBK（否则中文源码先于回归编译失败）。
tasks.withType<JavaCompile>().configureEach { options.encoding = "UTF-8" }
tasks.withType<GroovyCompile>().configureEach { groovyOptions.encoding = "UTF-8" }

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        freeCompilerArgs.add("-Xskip-metadata-version-check")
    }
}

tasks.processResources {
    // 只保留 java-gradle-plugin 为当前插件 ID 生成的描述符。
    exclude("META-INF/gradle-plugins/io.izzel.taboolib.properties")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}
