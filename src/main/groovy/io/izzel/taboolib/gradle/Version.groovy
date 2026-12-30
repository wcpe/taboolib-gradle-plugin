package io.izzel.taboolib.gradle


import org.jetbrains.annotations.Nullable

class Version {

    /** 共享包的默认编译基线。运行库版本由提供者管理，独立包和回退包保留原来的默认值。 */
    static final String PROVIDER_KOTLIN = '2.3.21'
    static final String PROVIDER_COROUTINES = '1.8.1'

    /** Coroutines 版本 */
    @Nullable
    String coroutines = "1.7.3"

    private boolean coroutinesConfigured

    void setCoroutines(@Nullable String value) {
        this.@coroutines = value
        coroutinesConfigured = true
    }

    boolean usesProviderRuntime(Env env) {
        // 自建提供者保留 taboolib.* 并内嵌模块，使用相同包名但仍须自行准备依赖。
        return !skipKotlinRelocate && !env.sharedTabooLibFallback &&
                (env.sharedTabooLib || (env.bundleModules && skipTabooLibRelocate))
    }

    /** 在工程完成配置后选取版本。显式 null 表示由调用方管理协程。 */
    @Nullable
    String effectiveCoroutines(Env env) {
        return !coroutinesConfigured && usesProviderRuntime(env) ? PROVIDER_COROUTINES : coroutines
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
