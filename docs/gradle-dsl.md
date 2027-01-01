# TabooLib Gradle DSL 参考

本页按本分支的实现编写。**3.1.0 正式版支持旧 DSL**。使用新配置前，请按[工程接入指南](gradle-projects.md)引入本地构建，或使用含这些功能的构建插件版本。框架版本、Gradle 插件版本和业务插件版本分别管理。

## 从哪里开始

| 需要做的事 | 放在哪里 |
| --- | --- |
| 配置一个插件或库模块 | `build.gradle.kts` 中应用 `top.wcpe.taboolib` |
| 在聚合根声明多个模块的公共约定 | `settings.gradle.kts` 中应用 `top.wcpe.taboolib.settings` |
| 已有 `buildSrc` 或 `build-logic` | 约定插件里使用 `configure<TabooLibExtension> { ... }` |
| 接入其他独立构建 | `settings.gradle.kts` 中声明 `includeBuild`，依赖处写模块坐标 |

设置插件和项目插件都有名为 `taboolib` 的扩展。设置层描述项目关系，项目层配置实际产物。以下片段以 Kotlin DSL 为主。

## 项目层

在 `build.gradle.kts` 中可以从这份配置开始。示例假定已在 `pluginManagement` 中提供构建插件，且工程已配置所需的模块和编译依赖仓库。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

plugins {
    java
    id("top.wcpe.taboolib")
}

group = "org.example.server"
version = "1.0.0"

taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    packaging(SHARED, EMBEDDED)
    install(Basic, Bukkit, BukkitUtil)

    plugin {
        name = "Example"
        description = "示例插件"
        authors("开发组")
        dependencies { required("CoreLib") }
        bukkit {
            apiVersion = "1.21"
            dependencies { optional("PlaceholderAPI") }
        }
    }
}
```

| 项目层配置 | 用途与默认行为 |
| --- | --- |
| `frameworkVersion = "6.5.1"` | 框架模块版本。默认未设置，双包必须填写 |
| `frameworkVersion(libs.versions.taboolib)` | 延迟读取 `Provider<String>`，也可传 `providers.gradleProperty("taboolibVersion")` |
| `coroutinesVersion = "1.8.1"` | 协程编译版本。也支持 `coroutinesVersion(libs.versions.coroutines)`。显式赋 `null` 交给项目管理 |
| `role = ProjectRole.PLUGIN` | 默认业务插件。`LIBRARY` 为库模块，`PROVIDER` 为自建共享提供者 |
| `providerName = "TabooLib"` | 共享插件依赖的提供者名称，默认 `TabooLib` |
| `packaging(SHARED, EMBEDDED)` | 选择一个或两个产物，后一次调用覆盖前一次选择 |
| `install(Basic, Bukkit)` | 安装框架模块或模块组合，多次调用有序追加并去重，也可直接传模块名字符串 |
| `embedProjects(":api", ":domain:core")` | 内联同一构建中的项目依赖，不必再写同一条 `taboo(project(...))` |
| `embed("org.example:common:1.0")` | 内联依赖，由 Gradle 解析或替换为独立构建。项目层也支持 `embed(libs.common)` |
| `plugin { ... }` | 平台描述、作者和插件前置依赖 |
| `runtime { ... }` | 运行期下载、目录、隔离和失败处理 |
| `relocation { ... }` | 框架、Kotlin 与业务依赖的包名映射 |
| `metadata { ... }` | 控制元数据生成 |
| `artifacts { ... }` | 配置发行包分类名 |

### 模式与角色

| 选择 | 产物 | 旧写法 |
| --- | --- | --- |
| 省略或 `packaging(SHARED)` | 共享主包，依赖提供者 | `env { sharedTabooLib = true }` |
| `packaging(EMBEDDED)` | 主包独立内嵌框架，第三方库仍可能需要下载 | `env { bundleModules = true }` |
| `packaging(ON_DEMAND)` | 内置核心引导，运行时按需下载其他模块 | `env { sharedTabooLib = false }` |
| `packaging(SHARED, EMBEDDED)` | 默认主包为共享版，第二份以 `-embedded.jar` 结尾，安装时二选一 | 新增能力 |
| `role = ProjectRole.LIBRARY` | 库项目保留原始类名，不生成平台入口 | `subproject = true` |
| `role = ProjectRole.PROVIDER` | 自建提供者内嵌框架并保留原包名 | `env.bundleModules = true` 与 `version.skipTabooLibRelocate = true` |
| 历史回退模式 | 软依赖提供者，自带引导，仍可能下载其他模块 | `env { sharedTabooLib = true; sharedTabooLibFallback = true }` |

`ON_DEMAND` 只能单选。库和自建提供者不再指定 `packaging`。双包要求保留框架重定位，不能同时设置旧的额外 `classifier`、外部 `taboolibMainTask.inJar` 或手工声明提供者依赖。新旧模式开关显式冲突时构建会报错。未声明新模式的工程沿用旧行为。

### 平台描述

| 在 `plugin { ... }` 中调用 | 作用 |
| --- | --- |
| `name = "Example"` | 插件名，省略时使用当前 Gradle 项目名 |
| `description = "示例插件"`、`website = "https://example.org/"` | 简介和主页，按平台支持的字段写入 |
| `authors("作者甲", "作者乙")` | 追加作者 |
| `dependencies { required("CoreLib") }` | 必须已安装的插件 |
| `dependencies { optional("Vault", "PlaceholderAPI") }` | 可选插件 |
| `dependencies { loadBefore("OtherPlugin") }` | 需要本插件先加载的目标，限能表达该顺序的平台 |
| `bukkit { ... }`、`nukkit { ... }` | 可设置 `apiVersion`、`prefix`、`load` 和平台依赖。API 默认分别为 `1.13`、`1.0.0` |
| `bungeeCord { ... }`、`velocity { ... }`、`afyBroker { ... }` | 声明特定平台依赖，Velocity 使用插件 ID |
| `sponge7 { ... }`、`sponge8 { ... }`、`cloudNetV3 { ... }` | 对应既有描述生成器。不同格式支持的依赖字段不同 |
| `hytale { ... }` | 支持 `group`、`serverVersion`、`disabledByDefault`、`includesAssetPack` 及平台依赖 |

各平台的依赖能力以描述生成器为准。`loadBefore` 适用于 Bukkit、Nukkit 和 Hytale。在 Velocity 上只使用 `required`、`optional`，避免把加载顺序误写成硬依赖。Sponge 7 只有依赖和必需模组两种列表。CloudNetV3 的现有生成器不会把依赖数组写入最终文件。

平台配置块只限定描述范围，仍需通过 `install` 选择平台模块。Bukkit 和 Folia 共用 `bukkit`。共享专用入口覆盖 Bukkit、BungeeCord、Velocity、AfyBroker。声明插件依赖不会给编译类路径添加 Maven 构件。

### 运行参数

下表中的新名称都写在 `runtime { ... }` 中。默认值表示配置初值，最终行为还受打包模式约束。

| 新名称 | 默认值或可选值 | 旧名称 |
| --- | --- | --- |
| `debug` | `false` | `env.debug` |
| `forceDownloadInDev` | `true` | `env.forceDownloadInDev` |
| `isolatedClassLoader` | `false` | `env.enableIsolatedClassloader` |
| `legacyDependencyResolver` | `false` | `env.enableLegacyDependencyResolver` |
| `downloadKotlin` | `true`，共享消费者复用提供者时跳过下载 | 与 `version.skipKotlin` 取反 |
| `onUnsupportedVersion` | 默认 `FailureAction.DISABLE_PLUGIN`，也可 `CONTINUE` | `env.disableOnUnsupportedVersion` |
| `onSkippedVersion` | 默认 `FailureAction.DISABLE_PLUGIN`，也可 `CONTINUE` | `env.disableOnSkippedVersion` |
| `onLoaderError` | 默认 `FailureAction.CONTINUE`，也可 `STOP_SERVER` | `env.disableWhenPrimitiveLoaderError` |
| `repositories { central = "…" }` | `https://maven.aliyun.com/repository/central` | `env.repoCentral` |
| `repositories { taboolib = "…" }` | `https://repo.wcpe.top/repository/maven-public/` | `env.repoTabooLib` |
| `directories { libraries = "libraries" }` | `libraries` | `env.fileLibs` |
| `directories { assets = "assets" }` | `assets` | `env.fileAssets` |

`CONTINUE` 表示不触发对应的强制处理，不保证加载失败后仍能启用插件。共享消费者和提供者使用固定运行库包名时默认协程版本为 `1.8.1`，单独内嵌、按需和回退模式默认 `1.7.3`。双包共用一个编译环境，建议显式指定协程版本。

### 包名、元数据与归档

```kotlin
taboolib {
    relocation {
        rootPackage = "org.example.plugin"
        kotlin = true
        taboolib = true
        relocate("org.example.codec", "org.example.plugin.libs.codec")
        exclude("META-INF/example/")
    }
    metadata {
        generateVersionFile = true
        generatePlatformFiles = true
    }
    artifacts {
        shared { classifier = "shared" }
        embedded { classifier = "standalone" }
    }
}
```

- `rootPackage`、`relocate(from, to)`、`exclude(prefix)` 也能写在项目扩展顶层。排除规则按归档内路径前缀匹配。多条映射要注意顺序。
- `relocation.kotlin` 和 `relocation.taboolib` 默认开启，分别与旧版 `version.skipKotlinRelocate` 和 `version.skipTabooLibRelocate` 取反。共享模式保留框架原包名。
- `generateVersionFile` 同时控制 `version.properties` 与 `env.properties`。它和 `generatePlatformFiles` 分别与旧版 `version.skipVersionFile`、`version.skipPlatformFile` 取反。关闭后需自行保证所需元数据和入口存在。
- 双包默认沿用主 JAR 的归档名、输出目录，并为另一份追加 `embedded` 分类。分类不能为空、包含路径分隔符或仅大小写不同。单独内嵌时不自动添加后缀。

## 设置层

在 `settings.gradle.kts` 中用 `include` 声明本构建的项目，用 `includeBuild` 引入独立构建。下例假设独立仓库的项目坐标是 `org.example:common`。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

plugins { id("top.wcpe.taboolib.settings") }

include(":api", ":core", ":server", ":proxy")
includeBuild("../common")

taboolib {
    defaults {
        frameworkVersion = "6.5.1"
        coroutinesVersion = "1.8.1"
        install(Basic)
        packaging(SHARED, EMBEDDED)
    }
    library(":core")
    plugin(":server") {
        install(Bukkit)
        embedProjects(":api", ":core")
        embed("org.example:common:1.0")
    }
    plugin(":proxy") {
        install(Velocity)
        packaging(SHARED)
    }
}
```

| 入口 | 作用 |
| --- | --- |
| `defaults { ... }` | 公共 `frameworkVersion`、`coroutinesVersion`、`providerName`、`install(...)`、`packaging(...)` |
| `library(":a", ":b")`、`library(":a") { ... }` | 库模块，可单独设置版本和模块 |
| `plugin(":server") { ... }` | 业务装配模块，唯一继承公共打包选择的角色 |
| `provider(":runtime") { ... }` | 自建共享提供者，按提供者规则装配 |
| `embedProjects(...)`、`embed(...)` | 在具体路径块中使用，分别接受当前项目路径和外部依赖坐标字符串 |

配置先应用公共值，再应用路径块，最后应用模块自己的项目 DSL。模块声明追加去重，其余标量由后续设置覆盖。设置层读取 Gradle 属性时可用 `frameworkVersion = providers.gradleProperty("taboolibVersion").get()`。版本目录的 Provider 重载位于项目层。跨构建共享约定、集中仓库及构建缓存验证见[工程接入指南](gradle-projects.md)。

## 模块预设

下表列出 [ModuleName.kt](../src/main/kotlin/io/izzel/taboolib/gradle/ModuleName.kt) 的 36 个公开预设。能否解析具体构件取决于所选框架版本。原有大写常量见 [ModuleNameLegacy.kt](../src/main/kotlin/io/izzel/taboolib/gradle/ModuleNameLegacy.kt)。

| 范围 | 预设 |
| --- | --- |
| 平台 | `Bukkit`、`BungeeCord`、`Velocity`、`AfyBroker`、`App`、`Hytale` |
| 基础、文本与脚本 | `Basic`、`MinecraftChat`、`MinecraftEffect`、`CommandHelper`、`I18n`、`Kether`、`JavaScript`、`Jexl`、`Incision` |
| Bukkit | `BukkitFakeOp`、`BukkitHook`、`BukkitNavigation`、`BukkitUI`、`BukkitUtil`、`XSeries` |
| NMS | `BukkitNMS`、`BukkitNMSUtil`、`BukkitNMSItemTag`、`BukkitNMSDataSerializer`、`BukkitNMSEntityAI` |
| 数据与存储 | `Database`、`AlkaidRedis`、`IOC`、`LettuceRedis`、`DatabasePlayer`、`DatabasePlayerRedis`、`Ptc`、`PtcObject` |
| 统计与通信 | `Metrics`、`Porticus` |

`IOC` 对应框架的 `database-ioc`。外部的 `taboolibIoc { ... }` 与 `mcTestkit { ... }` 分别由独立的构建插件提供。

## Groovy DSL

Groovy 的 `build.gradle` 也使用同一组扩展。模块预设是 Kotlin 顶层常量，Groovy 脚本可直接传模块坐标中的模块名。下面的示例沿用设置脚本中的插件解析配置。

```groovy
import io.izzel.taboolib.gradle.PackagingMode

plugins {
    id 'java'
    id 'top.wcpe.taboolib'
}

group = 'org.example.server'
version = '1.0.0'

taboolib {
    frameworkVersion = '6.5.1'
    coroutinesVersion = '1.8.1'
    install('basic-configuration', 'basic-submit-chain', 'platform-bukkit', 'platform-bukkit-impl')
    packaging(PackagingMode.SHARED, PackagingMode.EMBEDDED)
    plugin {
        name = 'Example'
        authors('开发组')
        dependencies { required('CoreLib') }
    }
}
```

## 旧项目和任务入口

- `version { taboolib = "6.5.1"; coroutines = "1.8.1" }` 对应两个顶层版本属性。`env.install(...)` 对应顶层 `install(...)`。`env.sharedTabooLibProviderName` 对应 `providerName`。
- `description { ... }` 中的 `name(...)`、`desc(...)`、`contributors { name(...) }`、`links { name("homepage").url(...) }` 分别对应 `plugin` 中的名称、描述、作者和主页。
- 原有 `description.dependencies` 可继续使用 `name(...)` 以及链式的 `optional`、`with`、`group`、`version`、`loadbefore`、`loadafter`、`mod`。各平台只写入支持的字段。旧版的 `load`、`prefix`、`bukkitApi`、`nukkitApi`、`hytaleGroup`、`hytaleServerVersion`、`hytaleDisabledByDefault` 和 `hytaleIncludesAssetPack` 仍可使用。
- `dependencies { taboo(...) }` 负责内联和编译可见性。`include(...)` 继承到 `implementation`。普通编译依赖仍用 Gradle 的 `compileOnly`、`implementation` 等声明。
- `taboolib.projectRepositories=false` 写在 `gradle.properties`，用于关闭自动注册项目仓库。构建插件解析用 `pluginManagement.repositories`，两种插件标记的分组分别是 `top.wcpe.taboolib` 和 `top.wcpe.taboolib.settings`。使用分组过滤时应放行所用标记和实现分组。运行期下载仓库另由 `runtime.repositories` 指定。
- `./gradlew build` 或 Windows 的 `.\gradlew.bat build` 运行构建。双包模式下 `jar` 生成主包，`taboolibEmbeddedJar` 生成内嵌包，`assemble` 聚合产物，`check` 运行 `verifyTabooLibPackaging`。
- `taboolibMainTask` 保留兼容入口。`taboolibBuildApi` 生成开发用 API 包。存在 `-PDeleteCode` 属性时启用删码，赋值为 `false` 也算存在。`taboolibRefreshDependencies` 会删除当前版本的本地框架模块缓存目录，按需使用。
