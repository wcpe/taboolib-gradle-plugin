# 在不同 Gradle 工程中配置 TabooLib

以下写法面向本分支，已发布的 3.1.0 仍使用旧 DSL。各配置项、默认值和旧版对应关系见 [Gradle DSL 参考](gradle-dsl.md)。试用本地源码时，在消费工程的 `settings.gradle.kts` 最前面加入以下声明，并将路径换成这份插件源码的目录。已有 `pluginManagement` 时合入原块。

```kotlin
pluginManagement {
    includeBuild("../taboolib-gradle-plugin")
}
```

下面的项目插件和设置插件均由这个构建提供。使用仓库发布件时，改为在插件仓库中声明对应版本。Gradle 插件版本与框架版本独立。

## 选入口

| 工程 | 配置位置 | 如何复用 |
| --- | --- | --- |
| 单模块，根项目本身就是插件 | `build.gradle.kts` | 直接使用项目插件 |
| 多模块，根项目只负责聚合 | `settings.gradle.kts` | 可选的设置插件按路径指定库、提供者和装配项目 |
| 多个独立发行的插件 | 各自的构建脚本 | 设置层给默认值，各项目覆盖名称、平台和产物选择 |
| 已有 `buildSrc` 或 `build-logic` | 约定插件 | 复用项目 DSL，不要求额外应用设置插件 |
| 复合构建 | 各自的设置脚本 | 用模块坐标关联独立构建，公共规则通过约定插件复用 |

每个构建只管理自己的项目。不要通过父构建遍历子项目或读取另一个构建的任务和输出目录。

## 单模块

在应用 Java、Java Library 或 Kotlin/JVM 的项目中配置项目插件。这里以 Java 为例。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

plugins {
    java
    id("top.wcpe.taboolib")
}

group = "example.server"
version = "1.0.0"

taboolib {
    frameworkVersion = "6.5.1"
    coroutinesVersion = "1.8.1"
    install(Basic, Bukkit, BukkitUtil)
    packaging(SHARED, EMBEDDED)

    plugin {
        name = "Example"
        description = "示例插件"
        authors("开发组")
        dependencies { required("CoreLib") }
        bukkit {
            apiVersion = "1.21"
            dependencies { optional("PlaceholderAPI", "Vault") }
        }
    }
}
```

省略 `packaging` 时沿用旧默认值，生成共享版。项目名默认取当前项目名，版本取 Gradle 的 `project.version`。单模块无需设置插件。

## 多模块与复合构建

例如同一仓库的 `:api`、`:domain:core`、`:platform:server`、`:platform:proxy` 和 `:tools`，另有一个独立仓库 `../common`。设置插件只自动应用到显式选择的项目。下列示例写在 **settings.gradle.kts**。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

plugins { id("top.wcpe.taboolib.settings") }

rootProject.name = "example"
include(":api", ":domain:core", ":platform:server", ":platform:proxy", ":tools")
includeBuild("../common")

taboolib {
    defaults {
        frameworkVersion = "6.5.1"
        coroutinesVersion = "1.8.1"
        install(Basic)
        packaging(SHARED, EMBEDDED)
    }

    library(":domain:core")

    plugin(":platform:server") {
        install(Bukkit, BukkitUtil)
        embedProjects(":api", ":domain:core")
        embed("example:common:1.0")
    }

    plugin(":platform:proxy") {
        install(Velocity)
        packaging(SHARED)
        embedProjects(":api")
    }
}
```

- `:api`、`:tools` 和聚合根可以只使用普通 Gradle 插件。只有需要 TabooLib 编译环境的库才需声明 `library`。库本身不重定位，也不生成平台入口。
- 选择项目后仍由各模块声明自己的 Java 或 Kotlin 编译插件、组名和版本。设置层不会把所有子模块强制转换成 Java 工程。
- `defaults` 的版本、提供者名和模块先应用，再应用指定路径的配置，最后由项目自己的脚本补充。多次 `install` 按顺序追加并去重。标量和多次 `packaging` 以后一次为准。公共打包选择只作用于 `plugin(...)`，不会传给 `library(...)` 和 `provider(...)`。
- `embedProjects` 使用本构建的 Gradle 项目依赖。`embed` 接受外部坐标。上例中独立构建的项目需声明 `group = "example"` 且项目名为 `common`，或在 `includeBuild` 中显式配置 `dependencySubstitution`。不包含独立构建时，同一个坐标可以从 Maven 仓库解析。
- `embedProjects` 和 `embed` 使用已有的 `taboo` 依赖语义，依赖同时进入编译类路径和产物。已声明 `dependencies { taboo(...) }` 的项目不必重复声明。仅编译期和测试依赖仍用 Gradle 的 `compileOnly`、`testImplementation` 等配置。
- 不要把 `includeBuild` 的目录名当作当前构建的项目路径。独立构建不继承调用方的设置 DSL、版本目录或项目仓库。它也需要打包时，在自己的构建中应用项目插件或相同的约定插件。
- 如果只使用 `defaults`，它也会应用于在当前构建中自行应用项目插件的项目。没有显式声明为装配项目时不继承公共打包选择。

服务器模块的 **platform/server/build.gradle.kts** 可以只保留局部配置。

```kotlin
plugins { java }

group = "example.server"
version = "1.0.0"

taboolib {
    plugin {
        name = "ExampleServer"
        authors("开发组")
    }
}
```

同一个项目不要在设置插件和项目脚本中重复请求不同版本的 TabooLib 构建插件。仅构建服务器时执行 `./gradlew :platform:server:build`。在聚合根执行 `./gradlew build` 时，Gradle 按本构建的任务选择规则执行。独立构建只会执行所需的依赖任务，若需编排另一个独立构建的完整发行，使用 Gradle 的 `gradle.includedBuild("common").task(":build")`。

## 已有约定插件和版本目录

保留已有的 `buildSrc` 或通过 `pluginManagement.includeBuild("build-logic")` 引入的构建逻辑。将构建插件实现 `top.wcpe.taboolib:taboolib-gradle-plugin:<构建插件版本>` 放在约定插件的 `implementation` 类路径。下面的预编译脚本配置所有使用它的库模块。

```kotlin
import io.izzel.taboolib.gradle.*

plugins {
    java
    id("top.wcpe.taboolib")
}

configure<TabooLibExtension> {
    role = ProjectRole.LIBRARY
    frameworkVersion(providers.gradleProperty("taboolibVersion"))
    install(Basic)
}
```

在消费工程的 `gradle.properties` 中定义 `taboolibVersion`。最终装配模块应用上述约定后设置 `role = ProjectRole.PLUGIN`。如果使用版本目录，也可以在项目脚本中写以下配置。

```kotlin
import io.izzel.taboolib.gradle.*
import io.izzel.taboolib.gradle.PackagingMode.*

taboolib {
    role = ProjectRole.PLUGIN
    frameworkVersion(libs.versions.taboolib)
    coroutinesVersion(libs.versions.coroutines)
    install(Bukkit)
    packaging(SHARED, EMBEDDED)
    embedProjects(":domain:core")
    embed(libs.common)
}
```

此例假设项目的版本目录定义了对应别名。约定插件所在的独立构建有自己的版本目录，不能直接在它的预编译脚本里假设存在消费工程的 `libs`。如果使用设置层统一声明角色，可让约定插件只管理编译工具链和仓库，避免覆盖角色。

## 仓库管理

默认注册顺序为上游平台仓库、限定框架分组的 WCPE 仓库及限定 Sponge 分组的仓库。已有相同地址时保留现有配置。

使用 `RepositoriesMode.FAIL_ON_PROJECT_REPOS` 或 `PREFER_SETTINGS` 的工程，在设置层的 `dependencyResolutionManagement.repositories` 声明所需仓库。应用设置插件时会自动跳过项目仓库注册。仅应用项目插件时，在对应构建的 `gradle.properties` 写入 `taboolib.projectRepositories=false`。此值须在项目插件应用前确定。插件解析的 `pluginManagement.repositories`、项目依赖仓库与运行期下载仓库各自独立。

## 验证配置缓存

在使用插件的构建根目录连续执行两次 `./gradlew build --configuration-cache --configuration-cache-problems=fail`。第二次应复用配置缓存。直接通过 `includeBuild` 引入本插件源码时，本仓库的 `gradle.properties` 仅关闭 Kotlin 1.9.24 的构建性能统计，避免它注册与 Gradle 9.9.3 配置缓存不兼容的任务监听器。使用发布件的业务项目无需复制这项设置。

## 产物和兼容性

| 配置 | 行为 |
| --- | --- |
| `packaging(SHARED)` | 生成共享主包，自动追加 Provider 依赖 |
| `packaging(EMBEDDED)` | 主包内嵌框架及所需平台实现 |
| `packaging(ON_DEMAND)` | 主包保留引导，启动时按需加载模块 |
| `packaging(SHARED, EMBEDDED)` | 主包为共享版，第二个包默认追加 `-embedded` |
| `role = ProjectRole.LIBRARY` | 作为可被其他项目引用的库，兼容旧 `subproject = true` |
| `role = ProjectRole.PROVIDER` | 自建提供者，内嵌模块并保留框架原包名 |

双包只需一个装配项目。执行 `./gradlew build` 或 Windows 的 `.\gradlew.bat build`，输出位于装配模块的 `build/libs/`。两个文件只能选一个部署。切换模式或归档名后建议用 `clean build` 清理之前的产物。

- `jar` 保留原主包和 `archiveFile`。双包时它还会在 `build/intermediates/taboolib/` 保存重定位之前的输入。
- `taboolibEmbeddedJar` 从原始内容生成独立内嵌包。依赖和重定位配置独立，避免把共享描述带进内嵌包。
- `assemble` 收集两个产物，`check` 接入 `verifyTabooLibPackaging`。`build` 使用同一张任务图，公共编译和测试只执行一次。
- `taboolibMainTask`、`taboolibBuildApi`、旧版 `env`、`version`、`description`、`relocate` 和 `exclude` 仍可使用。旧回退模式保留现有开关。双包不能使用显式外部 `inJar`、旧额外 `classifier`、手动声明的 Provider 依赖或关闭框架重定位。
- 在 `jar.from` 中追加的文件和清单会进入两个包。只对最终主包进行的自定义后处理不会自动移植到另一个包，可通过 `tasks.named<Zip>("taboolibEmbeddedJar").flatMap { it.archiveFile }` 获取内嵌产物。

下面的配置均可按需选用。

```kotlin
taboolib {
    providerName = "TabooLib"
    artifacts {
        shared { classifier = "shared" }
        embedded { classifier = "standalone" }
    }
    runtime {
        debug = false
        isolatedClassLoader = false
        directories { libraries = "libraries" }
        repositories { central = "https://repo.maven.apache.org/maven2/" }
    }
    relocation {
        rootPackage = "example.server"
        relocate("example.lib", "example.server.libs")
    }
    metadata {
        generatePlatformFiles = true
        generateVersionFile = true
    }
}
```

运行库仍由共享模式和内嵌模式分别映射到固定包名和版本化包名。双包共用一个编译环境，默认使用共享模式的协程基线。显式传 `coroutinesVersion = null` 继续表示由项目管理协程。平台声明可使用 `bukkit`、`bungeeCord`、`velocity`、`afyBroker` 等独立块。配置文件的生成能力取决于所安装的平台模块。
