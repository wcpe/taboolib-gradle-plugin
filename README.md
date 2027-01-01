# TabooLib Gradle Plugin (Fix)

此分支为 Gradle 9 兼容性修复版本，发布在 WCPE Maven 仓库。

## 按项目结构选择 DSL

本分支新增配置尚未进入正式版。查字段、默认值和旧版写法请看 [Gradle DSL 参考](docs/gradle-dsl.md)。按项目结构接入或用本地 `includeBuild` 试用，请看[单模块、多模块和复合构建示例](docs/gradle-projects.md)。

- 单项目或已有 `buildSrc`、`build-logic` 时，可以继续使用 `top.wcpe.taboolib` 项目插件。用 `role` 声明库和主插件，在项目中读取版本目录和 Gradle 属性。
- 希望集中管理多个模块时，可在 `settings.gradle.kts` 应用 `top.wcpe.taboolib.settings`。用 `defaults` 声明公共版本和能力，用 `library`、`plugin` 和 `provider` 选择具体项目。聚合根无需应用项目插件。
- 用 `embedProjects(":api", ":core")` 内联同一构建内的项目，用 `embed("example:common:1.0")` 让 Gradle 解析外部坐标或替换为独立构建。已有 `taboo` 声明继续生效。
- 同一装配模块可用 `packaging(SHARED, EMBEDDED)` 一次构建两种包。未选择新模式的旧项目沿用原打包方式。

## 已发布版本的构件仓库

[3.1.0 正式版](https://github.com/wcpe/taboolib-gradle-plugin/releases/tag/v3.1.0) 使用插件 ID `top.wcpe.taboolib`，实现构件 `top.wcpe.taboolib:taboolib-gradle-plugin:3.1.0`，插件标记 `top.wcpe.taboolib:top.wcpe.taboolib.gradle.plugin:3.1.0`。框架模块同组、独立版本，例如 `top.wcpe.taboolib:common:6.5.1`。

新插件不回退到 `io.izzel.taboolib` 分组。旧工程可继续使用旧 ID `io.izzel.taboolib` 和对应的 `2.0.39-wcpe.N` 系列插件，已发布版本见 [Releases](https://github.com/wcpe/taboolib-gradle-plugin/releases/latest)。

## 3.1.0 引用方式

在 `settings.gradle.kts` 中添加插件仓库：

```kotlin
pluginManagement {
    repositories {
        maven("https://maven.wcpe.top/repository/maven-releases/")
        gradlePluginPortal()
    }
}
```

在已有 Kotlin/JVM 工程的 `build.gradle.kts` 中应用新 ID。DSL 导入不变，仍须用 `version.taboolib` 显式指定框架版本：

```kotlin
import io.izzel.taboolib.gradle.*

plugins { id("top.wcpe.taboolib") version "3.1.0" }

taboolib {
    env { install(Basic, Bukkit) }
    version {
        taboolib = "6.5.1"
        coroutines = "1.8.1"
    }
}
```

**默认构建共享瘦包**（`sharedTabooLib = true`）。`env` 中的 `sharedTabooLib` 与 `bundleModules` 互斥；仅声明 `bundleModules = true` 且未显式设置 `sharedTabooLib` 时自动按独立包处理：

| 产物 | 在上述示例中追加的设置 | Bukkit 行为 |
|---|---|---|
| 共享瘦包（默认） | 不追加任何设置，或 `env { sharedTabooLib = true }` | 不含框架字节，保留模块声明和原包名。强依赖提供者（默认 `TabooLib`，可用 `env.sharedTabooLibProviderName` 改名），运行库由提供者统一加载。 |
| 独立包 | `env { bundleModules = true }` | 内嵌所选框架模块，默认重定位，无需提供者。 |
| 提供者 | 在独立包的 `version` 块内加 `skipTabooLibRelocate = true` | 保留 `taboolib.*` 供共享，插件名须与消费者配置一致。 |
| 传统按需下载 | `env { sharedTabooLib = false }` | 关闭共享，沿用运行期按需下载模块的非共享模式。 |
| 回退变体 | 在共享瘦包的 `env` 块内加 `sharedTabooLibFallback = true` | 软依赖提供者，自带引导代码并自托管，不等于全量内嵌，仍可能下载模块。 |

显式同时设置 `sharedTabooLib = true` 与 `bundleModules = true` 会报错；`sharedTabooLibFallback` 必须搭配共享模式（显式关闭共享后单独开启会报错）。各模式的第三方依赖都可能需要联网下载。每个需要共享框架的进程都需安装一份[提供者插件](https://github.com/wcpe/taboolib/blob/main/docs/provider.md)。从框架 6.4.7 起，Bukkit（含 Folia）、BungeeCord、Velocity 和 AfyBroker 共用一份 `TabooLibProvider-<版本>.jar`。

### 共享运行库的包名和升级

**首次迁移要同步升级构建插件和提供者。** 旧版 3.0.2 / 6.4.7 组合生成带版本的包名，例如 `kotlin2321`。改用固定包名时，请用新版构建插件重打所有引用旧包名的共享消费者，停服后一并更换 Provider 和消费者。只换其中一侧可能在插件启用或执行挂起函数时缺类。

启用 Kotlin 重定位的共享瘦包和自建提供者在 `META-INF/taboolib/version.properties` 写入 `kotlin-relocation=shared`。字节码中的 Kotlin 和协程引用使用 `taboolib.kotlin.*` 与 `taboolib.kotlinx.coroutines.*`。共享瘦包排除这两套包名下的运行库实现并关闭自行下载，自建提供者保留自己的下载策略。

共享工程默认使用协程 `1.8.1` 作为编译和测试依赖。显式选择旧版协程或较旧的 Kotlin/JVM 编译器仍会生成相同的共享包名。版本文件记录编译基线，实际版本由提供者决定。升级运行库时，若消费者使用的框架接口、Kotlin 与协程 API 仍保持二进制兼容，可直接保留消费者 JAR。请用实际调用和回调验证兼容性。

独立内嵌、按需加载及回退包继续使用版本化包名，例如 `kotlin2321` 与 `kotlin2321x.coroutines173`，协程默认仍为 `1.7.3`。关闭 Kotlin 重定位时保留原包名与下载设置，显式设置 `coroutines = null` 表示由工程自行管理协程。`kotlin/Metadata` 等原包名注解保持不变。

自动生成平台描述符时，每个共享消费者都拥有自己的引导类。Bukkit 和 Folia 使用 `__TabooLibMain` 后缀，依赖 `TabooLib`。Velocity 使用 `__TabooLibVelocityMain` 后缀，注入代理、日志和数据目录，依赖 ID 为 `taboolib`。已有业务类可以继续命名为 `插件名Plugin`。若重定位后仍与引导类同名，构建会报告冲突路径。

从构建插件 3.0.2 起，BungeeCord 和 AfyBroker 共享消费者也会自动生成独立入口。选择 `install(Basic, BungeeCord)` 时，`bungee.yml` 指向 `__TabooLibBungeeMain` 入口。选择 `install(Basic, AfyBroker)` 时，`broker.yml` 指向 `__TabooLibAfyBrokerMain` 入口。两者都默认声明 `depends: [TabooLib]`，回退包使用 `softDepends`。同一工程安装多个平台时，每个平台生成自己的入口。

设置 `skipPlatformFile = true` 后，插件需自行提供入口和描述符。使用 3.0.1 向通用 Provider 迁移时，BungeeCord 或 AfyBroker 共享消费者应在自己的 JAR 内提供继承 `taboolib.platform.BungeePlugin` 或 `taboolib.platform.AfyBrokerPlugin` 的无参入口子类。Velocity 共享包应在 `velocity-plugin.json` 中声明必需依赖 `{"id":"taboolib","optional":false}`，且入口继承 `taboolib.platform.VelocityPlugin`。

## 版本说明

- 构建优先采用 `-Pversion`；否则使用当前提交的 `vX.Y.Z` 标签（可带预发布后缀，去掉 `v`），或由最近有效标签、提交距离和短哈希推导开发版。无有效标签时使用开发版本，不再手改 `gradle.properties`。
- 快照由 PR 自动发布到 `maven-snapshots` 并上传插件产物；快照版本优先使用手动输入，否则从最近的有效 `vX.Y.Z` 标签推导并追加 `-SNAPSHOT`，暂无有效标签时使用 `3.0.0-SNAPSHOT`。
- 正式发布仅在推送有效版本标签（例如 `v3.0.0`）时触发；普通提交只做验证与快照发布。框架另行发布，不随本插件发布提供者。

发布前先确认目标提交在 `main` 的「构建与缓存回归」通过，再为同一提交创建并推送版本 tag。该 CI 在 Gradle 9.9.3 上运行 `build validatePlugins`，其中 `build` → `check` 包含 `functionalTest`。tag 发布工作流会复用同一套验证，通过后才发布 Maven，Maven 发布成功后才创建 GitHub Release。所有 GitHub Release 命令明确使用当前 fork 仓库，且仅为已有 tag 创建 Release。

本次变更见 [CHANGELOG.md](CHANGELOG.md)。正式发布后还需回读实现 JAR、POM/GMM、源码与文档 JAR 及插件 marker POM，确认远端制品完整，再让下游切换正式坐标。

## 构建缓存与回归验证

重定位和描述文件生成由 `jar` 任务在打包末尾完成。`jar.archiveFile` 仍指向配置的最终产物（默认在 `build/libs`），`taboolibMainTask` 保留为依赖 `jar` 的兼容入口，其原有配置属性仍然生效。指定 `classifier` 时额外产物也由 `jar` 跟踪；不应再通过其他任务覆写这些输出。默认重定位输入随 `jar.archiveFile` 的最终归档名和目录变化；若通过 `taboolibMainTask.inJar` 显式指定外部 File，则保留该覆盖，设置回 null 可恢复默认输入。显式输入且 classifier 为空时仍原位重写输入；要保留原始输入应设置非空 classifier。

显式设置 `taboolibMainTask.enabled = false` 或通过 `-x taboolibMainTask` 排除任务时，仍保留原始 JAR；开关也参与缓存键。排除选择器在配置期使用当前 Gradle 的 `NameMatcher` 匹配任务名与路径缩写，执行期不查询任务图。此 fork 定位为 Gradle 9 兼容修复，CI 回归覆盖 Gradle 9.9.3，不据此新增其他 Gradle 版本的支持承诺。

所有影响产物的 TabooLib 配置（包括平台描述、重定位规则顺序和 `DeleteCode`）纳入 `jar` 输入，ZIP 条目顺序和时间戳固定。启用 `--build-cache` 后支持任务缓存；同一工程重复构建支持 `UP-TO-DATE`，`--configuration-cache-problems=fail` 用于严格验证配置缓存兼容性。

`DeleteCode` 按**存在性**启用：`-PDeleteCode=false`、Gradle 属性文件的 `DeleteCode=false` 或当前项目 `extra` 的 `DeleteCode=false` 仍会擦除方法体，值不是布尔开关。本补丁起，无论是否开启 Isolated Projects，都只读取当前项目 extra 与 Gradle 属性，不再隐式继承父项目 extra；原来只在父项目 extra 上声明的消费者应改用 `-PDeleteCode`、Gradle 属性文件，或在应用插件的项目自身声明。当前项目晚于 jar 实例化设置的 extra 仍由惰性取值读取。

运行真实消费工程回归：

```powershell
.\gradlew.bat functionalTest validatePlugins --configuration-cache --configuration-cache-problems=fail --max-workers=2
```

回归覆盖单模块、设置插件、构建约定、版本目录、复合构建依赖替换、共享与内嵌双包、依赖内联、可加载字节码重定位、二次构建、删除输出后的缓存恢复、描述及依赖变更、分类产物和损坏字节码后的恢复。测试只使用 Gradle 自带 TestKit，过程证据写入 `.tmp/cache-functional-test/`。

本地验证可用独立版本坐标发布，不覆盖正式发行版本：

```powershell
.\gradlew.bat publishToMavenLocal '-Pversion=3.0.0-local-test'
```

下游在插件仓库中启用 `mavenLocal()` 并选用该测试版本后，分别运行首次、重复和缓存恢复构建。
