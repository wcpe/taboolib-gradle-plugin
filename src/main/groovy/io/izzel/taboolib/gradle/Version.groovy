package io.izzel.taboolib.gradle


import org.jetbrains.annotations.Nullable
import org.gradle.api.provider.Provider
import org.gradle.api.InvalidUserDataException

class Version {

    /** 共享包的默认编译基线。运行库版本由提供者管理，独立包和回退包保留原来的默认值。 */
    static final String PROVIDER_KOTLIN = '2.3.21'
    static final String PROVIDER_COROUTINES = '1.8.1'

    /** Coroutines 版本 */
    @Nullable
    String coroutines = "1.7.3"

    private boolean coroutinesConfigured
    private Provider<String> frameworkProvider
    private Provider<String> coroutinesProvider

    void useFramework(Provider<String> value) { frameworkProvider = value }

    String getTaboolib() { frameworkProvider == null ? this.@taboolib : frameworkProvider.orNull }

    void setTaboolib(String value) {
        frameworkProvider = null
        this.@taboolib = value
    }

    void useCoroutines(Provider<String> value) {
        coroutinesConfigured = true
        coroutinesProvider = value
    }

    @Nullable
    String getCoroutines() { coroutinesProvider == null ? this.@coroutines : coroutinesProvider.orNull }

    /** jar 提前实例化时属性可能还未设置，依赖解析时再要求显式传入的 Provider 有值。 */
    void validateProviders() {
        if (frameworkProvider != null && !frameworkProvider.present) {
            throw new InvalidUserDataException('[TabooLib] frameworkVersion 的 Provider 尚未设置')
        }
        if (coroutinesProvider != null && !coroutinesProvider.present) {
            throw new InvalidUserDataException('[TabooLib] coroutinesVersion 的 Provider 尚未设置，自行管理协程请显式传入 null')
        }
    }

    void setCoroutines(@Nullable String value) {
        coroutinesProvider = null
        this.@coroutines = value
        coroutinesConfigured = true
    }

    boolean usesProviderRuntime(Env env) {
        // 自建提供者保留 taboolib.* 并内嵌模块，使用相同包名但仍须自行准备依赖。
        return !skipKotlinRelocate && !env.sharedTabooLibFallback &&
                (env.sharedTabooLib || env.providerRole || (env.bundleModules && skipTabooLibRelocate))
    }

    /** 在工程完成配置后选取版本。显式 null 表示由调用方管理协程。 */
    @Nullable
    String effectiveCoroutines(Env env) {
        return !coroutinesConfigured && usesProviderRuntime(env) ? PROVIDER_COROUTINES : getCoroutines()
    }

    /** TabooLib 版本 */
    @Nullable
    String taboolib = null

    /** 跳过 Kotlin */
    boolean skipKotlin = false

    /** 跳过 Kotlin 重定向 */
    boolean skipKotlinRelocate = false

    /** 跳过 TabooLib 重定向 */
    boolean skipTabooLibRelocate = false

    /** 跳过版本描述文件 */
    boolean skipVersionFile = false

    /** 跳过平台描述文件 */
    boolean skipPlatformFile = false
}
