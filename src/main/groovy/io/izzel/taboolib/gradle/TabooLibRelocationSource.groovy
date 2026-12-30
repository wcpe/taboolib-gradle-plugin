package io.izzel.taboolib.gradle

import io.izzel.taboolib.gradle.description.Description
import org.gradle.api.InvalidUserDataException
import org.gradle.api.provider.Provider

/**
 * [TabooLibRelocation] 的延迟填充来源。
 *
 * 存在的理由：插件不能再用 `afterEvaluate` 等用户脚本执行完再取值，而
 * `jar` 任务有可能在用户脚本里被提前实例化（`tasks.jar { manifest { ... } }` 之类），
 * 此时 `taboolib { }` 还没执行，直接快照到的是默认值 —— 表现为产物里没有 plugin.yml、
 * 类也没被重定位（静默失效，比报错更糟）。
 *
 * 所以取值点被推迟到「真正需要的那一刻」：
 * - [TabooLibRelocationInputs] 在任务输入快照时读；
 * - [TabooLibRelocationFiles] 在文件集合求值时读；
 * - [TabooLibRelocateAction] 在任务动作执行时读。
 *
 * 每个字段都用一个 [Provider] 承载，值在被 `get()` 时才求值，因此不管
 * `jar` 何时被实例化，读到的都是用户脚本执行后的最终配置。
 *
 * 本类只持有可序列化的 `Provider`，不持有 `Project` / `Task`，可安全进入配置缓存。
 */
class TabooLibRelocationSource implements Serializable {

    /** 是否为 api 构建（由命令行请求的任务名决定，配置期常量） */
    private final boolean api

    private final Provider<String> taboolibVersion
    private final Provider<String> coroutinesVersion
    private final Provider<String> classifier
    private final Provider<Boolean> subproject
    private final Provider<Boolean> skipVersionFile
    private final Provider<Boolean> skipPlatformFile
    private final Provider<Boolean> skipKotlin
    private final Provider<Boolean> skipKotlinRelocate
    private final Provider<Boolean> skipTabooLibRelocate
    private final Provider<Boolean> deleteCode
    private final Provider<String> projectName
    private final Provider<String> projectGroup
    private final Provider<String> projectVersion
    private final Provider<String> kotlinVersion
    private final Provider<String> rootPackage
    private final Provider<File> inJar

    private final Provider<Map<String, String>> userRelocations
    private final Provider<List<String>> exclude
    private final Provider<Set<String>> modules
    private final Provider<Description> pluginDescription

    private final Provider<Boolean> envDebug
    private final Provider<Boolean> forceDownloadInDev
    private final Provider<Boolean> enableLegacyDependencyResolver
    private final Provider<Boolean> enableIsolatedClassloader
    private final Provider<Boolean> disableOnSkippedVersion
    private final Provider<Boolean> disableOnUnsupportedVersion
    private final Provider<Boolean> disableWhenPrimitiveLoaderError
    private final Provider<String> envRepoCentral
    private final Provider<String> envRepoTabooLib
    private final Provider<String> envFileLibs
    private final Provider<String> envFileAssets

    /** 自打包模式：把 TabooLib 模块内嵌进插件 jar，运行期不再下载 */
    private final Provider<Boolean> bundleModules
    /** 内嵌模块的初始化入口（main 类 -> main-method） */
    private final Provider<Map<String, String>> bundledInits
    /** 共享 TabooLib 模式：模块不内嵌，由外部 TabooLib 提供者插件提供 */
    private final Provider<Boolean> sharedTabooLib
    /** 共享失败回退内嵌：保留框架与模块字节，提供者缺席时自我托管 */
    private final Provider<Boolean> sharedTabooLibFallback
    /** 共享模式提供者插件名 */
    private final Provider<String> sharedTabooLibProviderName

    TabooLibRelocationSource(boolean api,
                            Provider<String> taboolibVersion,
                            Provider<String> coroutinesVersion,
                            Provider<String> classifier,
                            Provider<Boolean> subproject,
                            Provider<Boolean> skipVersionFile,
                            Provider<Boolean> skipPlatformFile,
                            Provider<Boolean> skipKotlin,
                            Provider<Boolean> skipKotlinRelocate,
                            Provider<Boolean> skipTabooLibRelocate,
                            Provider<Boolean> deleteCode,
                            Provider<String> projectName,
                            Provider<String> projectGroup,
                            Provider<String> projectVersion,
                            Provider<String> kotlinVersion,
                            Provider<String> rootPackage,
                            Provider<Map<String, String>> userRelocations,
                            Provider<List<String>> exclude,
                            Provider<Set<String>> modules,
                            Provider<Description> pluginDescription,
                            Provider<Boolean> envDebug,
                            Provider<Boolean> forceDownloadInDev,
                            Provider<Boolean> enableLegacyDependencyResolver,
                            Provider<Boolean> enableIsolatedClassloader,
                            Provider<Boolean> disableOnSkippedVersion,
                            Provider<Boolean> disableOnUnsupportedVersion,
                            Provider<Boolean> disableWhenPrimitiveLoaderError,
                            Provider<String> envRepoCentral,
                            Provider<String> envRepoTabooLib,
                            Provider<String> envFileLibs,
                            Provider<String> envFileAssets,
                            Provider<File> inJar,
                            Provider<Boolean> bundleModules,
                            Provider<Map<String, String>> bundledInits,
                            Provider<Boolean> sharedTabooLib,
                            Provider<Boolean> sharedTabooLibFallback,
                            Provider<String> sharedTabooLibProviderName) {
        this.api = api
        this.taboolibVersion = taboolibVersion
        this.coroutinesVersion = coroutinesVersion
        this.classifier = classifier
        this.subproject = subproject
        this.skipVersionFile = skipVersionFile
        this.skipPlatformFile = skipPlatformFile
        this.skipKotlin = skipKotlin
        this.skipKotlinRelocate = skipKotlinRelocate
        this.skipTabooLibRelocate = skipTabooLibRelocate
        this.deleteCode = deleteCode
        this.projectName = projectName
        this.projectGroup = projectGroup
        this.projectVersion = projectVersion
        this.kotlinVersion = kotlinVersion
        this.rootPackage = rootPackage
        this.inJar = inJar
        this.userRelocations = userRelocations
        this.exclude = exclude
        this.modules = modules
        this.pluginDescription = pluginDescription
        this.envDebug = envDebug
        this.forceDownloadInDev = forceDownloadInDev
        this.enableLegacyDependencyResolver = enableLegacyDependencyResolver
        this.enableIsolatedClassloader = enableIsolatedClassloader
        this.disableOnSkippedVersion = disableOnSkippedVersion
        this.disableOnUnsupportedVersion = disableOnUnsupportedVersion
        this.disableWhenPrimitiveLoaderError = disableWhenPrimitiveLoaderError
        this.envRepoCentral = envRepoCentral
        this.envRepoTabooLib = envRepoTabooLib
        this.envFileLibs = envFileLibs
        this.envFileAssets = envFileAssets
        this.bundleModules = bundleModules
        this.bundledInits = bundledInits
        this.sharedTabooLib = sharedTabooLib
        this.sharedTabooLibFallback = sharedTabooLibFallback
        this.sharedTabooLibProviderName = sharedTabooLibProviderName
    }

    /**
     * 把当前配置写进目标对象。
     *
     * 只在目标需要取值时调用，因此必须可重复执行（不累积状态）。
     * 刻意不碰 `enabled` 与 `excluded`：前者由 `Task.setEnabled` 维护，
     * 后者由排除选择器在配置期一次算定，两者都不属于扩展内容。
     *
     * 默认 `inJar` 每次跟随最终 archiveFile；显式任务 setter 覆盖不被默认值刷新。
     */
    void applyTo(TabooLibRelocation target, boolean resolveBundledInits = true) {
        String version = taboolibVersion.getOrNull()
        String coroutines = coroutinesVersion.getOrNull()
        boolean skipKotlinRelocateValue = skipKotlinRelocate.get()
        boolean sharedTabooLibValue = sharedTabooLib.get()
        // 共享模式下 taboolib 类由提供者插件按原包名提供，本插件不得把引用重定位到自己的前缀
        boolean skipTabooLibRelocateValue = skipTabooLibRelocate.get() || sharedTabooLibValue
        // 归一化后的 Kotlin 版本号用于重定位包名（去掉分隔符）
        String rawKotlinVersion = kotlinVersion.getOrNull()
        String compactKotlinVersion = rawKotlinVersion == null ? null : rawKotlinVersion.replaceAll("[._-]", "")

        target.classifier = classifier.getOrNull()
        target.api = api
        // 不能把首次填入的默认路径误认成显式值：下游可随后改归档名与输出目录。
        if (!target.explicitInJar) target.inJar = inJar.get()
        target.subproject = subproject.get()
        target.skipVersionFile = skipVersionFile.get()
        target.skipPlatformFile = skipPlatformFile.get()
        target.skipKotlinRelocate = skipKotlinRelocateValue
        target.skipTabooLibRelocate = skipTabooLibRelocateValue
        target.deleteCode = deleteCode.get()
        target.projectName = projectName.get()
        target.projectGroup = projectGroup.get()
        target.projectVersion = projectVersion.get()
        target.kotlinVersion = rawKotlinVersion
        target.exclude = exclude.get()
        target.modules = modules.get()
        target.pluginDescription = pluginDescription.get()

        target.envDebug = envDebug.get()
        target.forceDownloadInDev = forceDownloadInDev.get()
        target.enableLegacyDependencyResolver = enableLegacyDependencyResolver.get()
        target.enableIsolatedClassloader = enableIsolatedClassloader.get()
        target.disableOnSkippedVersion = disableOnSkippedVersion.get()
        target.disableOnUnsupportedVersion = disableOnUnsupportedVersion.get()
        target.disableWhenPrimitiveLoaderError = disableWhenPrimitiveLoaderError.get()
        target.envRepoCentral = envRepoCentral.get()
        target.envRepoTabooLib = envRepoTabooLib.get()
        target.envFileLibs = envFileLibs.get()
        target.envFileAssets = envFileAssets.get()
        target.bundleModules = bundleModules.get()
        // jar 刚创建时用户脚本可能还没写完，不应在首次填充时解析模块。
        target.bundledInits = resolveBundledInits ? bundledInits.get() : [:]
        target.sharedTabooLib = sharedTabooLibValue
        target.sharedTabooLibFallback = sharedTabooLibFallback.get()
        target.sharedTabooLibProviderName = sharedTabooLibProviderName.getOrNull()?.trim() ?: 'TabooLib'

        target.coroutinesVersion = coroutines
        target.taboolibVersion = version
        // jar 可能早于用户的配置块实例化，仅校验最终需要重定位的共享产物。
        if (resolveBundledInits && !target.subproject && target.enabled && !target.excluded &&
                sharedTabooLibValue && !target.sharedTabooLibFallback && !skipKotlinRelocateValue) {
            if (rawKotlinVersion != Version.PROVIDER_KOTLIN || (coroutines != null && coroutines != Version.PROVIDER_COROUTINES)) {
                throw new InvalidUserDataException("[TabooLib] 共享瘦包需要与提供者对齐：Kotlin ${Version.PROVIDER_KOTLIN}、协程 ${Version.PROVIDER_COROUTINES}，" +
                        "当前 Kotlin ${rawKotlinVersion}、协程 ${coroutines}。请对齐 Kotlin 插件并移除协程版本覆盖，或使用 sharedTabooLib = false 独立打包。")
            }
        }
        // 关闭重定位的消费者可能显式提供原包名运行库，不能强行禁用其下载策略。
        target.skipKotlin = skipKotlin.get() || target.sharesKotlinRuntime()

        // 重定向规则顺序必须与历史一致：先用用户声明的规则，再追加 TabooLib / Kotlin 规则。
        // 每次都重建 Map（而不是在原 Map 上追加），保证反复取用时结果不变。
        Map<String, String> relocations = new LinkedHashMap<>(userRelocations.get())
        if (!skipTabooLibRelocateValue) {
            String root = rootPackage.getOrNull() ?: projectGroup.get()
            relocations['taboolib'] = root + '.taboolib'
        }
        if (!skipKotlinRelocateValue && compactKotlinVersion != null) {
            relocations['kotlin.'] = 'kotlin' + compactKotlinVersion + '.'
            if (coroutines != null) {
                relocations['kotlinx.coroutines.'] = 'kotlin' + compactKotlinVersion +
                        'x.coroutines' + coroutines.replaceAll("[._-]", "") + '.'
            }
        }
        target.relocations = relocations
    }
}
