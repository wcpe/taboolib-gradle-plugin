//file:noinspection unused
package io.izzel.taboolib.gradle

import org.gradle.api.InvalidUserDataException

class Env {

    /** 构建期模块解析、仓库过滤和缓存刷新统一使用此分组。 */
    static final String MODULE_GROUP = 'top.wcpe.taboolib'

    /** 调试模式 */
    boolean debug = false

    /** 开发模式强制下载 */
    boolean forceDownloadInDev = true

    /** 中央仓库地址 */
    String repoCentral = "https://maven.aliyun.com/repository/central"

    /**
     * TabooLib 仓库地址：**仅**作为运行期自举下载的仓库，会被写进产物
     * `META-INF/taboolib/env.properties` 的 `repo-taboolib`。
     *
     * 独立分组的框架模块发布在 WCPE 仓库。运行期可以尝试多个仓库地址，
     * 但不会因此切换模块的 Maven 分组。
     *
     * 注意：这个值**不能**当作构建期唯一的 Gradle 仓库 —— 见 {@link #repoTabooLibUpstream}。
     */
    String repoTabooLib = "https://repo.wcpe.top/repository/maven-public/"

    /**
     * 构建期 Gradle 的 TabooLib 上游仓库，与 {@link #repoTabooLib} 是两件不同的事。
     *
     * NMS 平台工件（如 `ink.ptms.core:v12004:12004`、`v12110`）只发布在这里：
     * wcpe 私有仓库上它们**只有 POM 没有 jar**（POM 返回 200、`-universal.jar` 返回 404）。
     * 而 Gradle 只要在某个仓库取到了 metadata，就认定 artifact 属于该仓库、
     * **不会回退到下一个仓库**，于是把 wcpe 放在前面会让这类依赖直接解析失败
     * （报错只列出 wcpe 一个地址）。因此上游仓库必须排在 wcpe 之前。
     */
    String repoTabooLibUpstream = "https://repo.tabooproject.org/repository/releases"

    /**
     * WCPE 私有仓库在构建期接管的分组。
     *
     * 只让 wcpe 参与框架分组的解析，避免它在自己缺失的工件上
     * 「命中 metadata 却不提供 jar」而截断其它分组的回退路径。
     */
    String repoTabooLibGroup = MODULE_GROUP

    /** Library 文件 */
    String fileLibs = "libraries"

    /** Assets 文件 */
    String fileAssets = "assets"

    /** 启用隔离加载器（完全隔离模式）*/
    boolean enableIsolatedClassloader = false

    /** 非开发者模式下是否在被跳过版本上关闭插件 */
    boolean disableOnSkippedVersion = true

    /** 非开发者模式下是否在不支持版本上关闭插件 */
    boolean disableOnUnsupportedVersion = true

    /** 在原始加载器初始化失败时是否强制关闭服务器 */
    boolean disableWhenPrimitiveLoaderError = false

    /** 强制使用旧版依赖处理工具 */
    boolean enableLegacyDependencyResolver = false

    /** 安装模块 */
    Set<String> modules = ["common", "common-env", "common-util", "common-legacy-api", "common-platform-api", "common-reflex"]

    /**
     * 自打包模式：把 `modules` 中声明的 TabooLib 模块直接内嵌进插件 jar（随重定位一起改包名），
     * 运行期不再下载这些模块 jar，只有外部依赖（Kotlin、第三方库等）仍按需下载。
     *
     * 产物里会写入 `META-INF/taboolib/bundled.properties` 记录各模块的初始化入口，
     * 运行期（PrimitiveLoader）读到它后会跳过模块下载并直接调用内嵌的初始化方法。
     */
    boolean bundleModules = false
    private boolean bundleModulesExplicit
    private Set<PackagingMode> modes = Collections.emptySet()
    private boolean providerRole

    void selectPackaging(PackagingMode... requested) {
        if (!requested || requested.any { it == null }) {
            throw new InvalidUserDataException('[TabooLib] packaging 至少需要指定一种打包模式')
        }
        def selected = EnumSet.copyOf(requested.toList())
        if (selected.size() > 1 && selected.contains(PackagingMode.ON_DEMAND)) {
            throw new InvalidUserDataException('[TabooLib] ON_DEMAND 仅支持单包，可同时构建 SHARED 和 EMBEDDED')
        }
        modes = Collections.unmodifiableSet(selected)
    }

    boolean isDualPackaging() { modes.size() == 2 }

    boolean isProviderRole() { providerRole }

    void useProviderRole(boolean value) { providerRole = value }

    boolean hasPackaging() { !modes.empty }

    boolean getBundleModules() {
        return providerRole || (modes.empty ? bundleModules : modes.size() == 1 && modes.contains(PackagingMode.EMBEDDED))
    }

    boolean isBundleModules() {
        return getBundleModules()
    }

    void setBundleModules(boolean value) {
        bundleModulesExplicit = true
        bundleModules = value
    }

    /**
     * 共享 TabooLib 模式：TabooLib 模块不再内嵌进插件 jar（仅编译期可见），运行期由单独的
     * TabooLib 提供者插件（taboolib.* 原包名）提供；本插件代码对 taboolib.* 的引用也不重定位。
     *
     * 默认启用。仅声明 `bundleModules = true` 且未显式设置本开关时，自动按自打包模式处理，
     * 以兼容独立包/提供者工程；显式同时开启 sharedTabooLib 与 bundleModules 则报错。
     */
    boolean sharedTabooLib = true

    /** 是否由用户显式设置过共享开关，用于区分默认值与显式互斥配置。 */
    private boolean sharedTabooLibExplicit = false

    boolean getSharedTabooLib() {
        if (providerRole) return false
        if (!modes.empty) return modes.contains(PackagingMode.SHARED)
        if (bundleModules && !sharedTabooLibExplicit) {
            return false
        }
        return sharedTabooLib
    }

    boolean isSharedTabooLib() {
        return getSharedTabooLib()
    }

    void setSharedTabooLib(boolean value) {
        sharedTabooLib = value
        sharedTabooLibExplicit = true
    }

    /**
     * 共享失败回退内嵌：与 sharedTabooLib 搭配使用。
     *
     * 为 true 时产物按传统方式保留核心模块并在运行期补齐其余模块，生成的描述文件用 softdepend
     * 而非 depend 引用提供者——没有提供者时插件自我托管正常运行（降级的是内存占用，
     * 不是正确性）。注意 Paper 类解析「自身 jar 优先」的语义决定：即便提供者存在，
     * 内嵌字节也必然优先，跨插件共享不会发生——本选项的意义是纯回退保障，不是共享。
     *
     * 为 false（默认）时产物是瘦消费者：不含框架字节，依赖提供者插件先加载，
     * 生成的描述文件用 depend 强制加载顺序，运行期经 shared-compat 校验版本一致性。
     */
    boolean sharedTabooLibFallback = false

    boolean getSharedTabooLibFallback() {
        return sharedTabooLibFallback
    }

    boolean isSharedTabooLibFallback() {
        return sharedTabooLibFallback
    }

    void setSharedTabooLibFallback(boolean value) {
        sharedTabooLibFallback = value
    }

    /**
     * 共享模式提供者插件名：瘦消费者生成的描述文件按此名字注入依赖声明
     * （瘦产物 depend、回退产物 softdepend）。默认 TabooLib（对应官方/常见提供者插件名）。
     */
    String sharedTabooLibProviderName = 'TabooLib'

    String getSharedTabooLibProviderName() {
        return sharedTabooLibProviderName
    }

    void setSharedTabooLibProviderName(String value) {
        sharedTabooLibProviderName = value
    }

    /** 只在解析依赖或打包时校验最终值，允许分多次配置环境。 */
    void validatePackaging() {
        boolean effectiveShared = getSharedTabooLib()
        if (providerRole && !modes.empty) {
            throw new InvalidUserDataException('[TabooLib] PROVIDER 角色已负责内嵌框架，不能设置 packaging')
        }
        if (providerRole || !modes.empty) {
            if ((sharedTabooLibExplicit && sharedTabooLib != effectiveShared) ||
                    (bundleModulesExplicit && bundleModules != getBundleModules()) || sharedTabooLibFallback) {
                throw new InvalidUserDataException('[TabooLib] 打包模式与旧配置冲突，请检查 sharedTabooLib、bundleModules 和 sharedTabooLibFallback')
            }
        }
        if (effectiveShared && getBundleModules()) {
            throw new InvalidUserDataException('[TabooLib] sharedTabooLib 与 bundleModules 不能同时启用')
        }
        if (sharedTabooLibFallback && !effectiveShared) {
            throw new InvalidUserDataException('[TabooLib] sharedTabooLibFallback 需要启用 sharedTabooLib')
        }
    }

    /** 安装模块 */
    def install(Object... name) {
        name.each {
            if (it instanceof String[]) modules.addAll(it)
            else modules += it.toString()
        }
    }
}
