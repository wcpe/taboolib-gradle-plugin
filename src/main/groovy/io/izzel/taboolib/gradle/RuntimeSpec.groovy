package io.izzel.taboolib.gradle

import javax.inject.Inject
import org.gradle.api.Action
import org.gradle.api.InvalidUserDataException

/** 只设置消费者的启动参数，不修改 Gradle 解析仓库。 */
class RuntimeSpec {
    private final Env env
    private final Version version

    @Inject
    RuntimeSpec(Env env, Version version) {
        this.env = env
        this.version = version
    }

    boolean getDebug() { env.debug }
    void setDebug(boolean value) { env.debug = value }
    boolean getForceDownloadInDev() { env.forceDownloadInDev }
    void setForceDownloadInDev(boolean value) { env.forceDownloadInDev = value }
    boolean getIsolatedClassLoader() { env.enableIsolatedClassloader }
    void setIsolatedClassLoader(boolean value) { env.enableIsolatedClassloader = value }
    boolean getLegacyDependencyResolver() { env.enableLegacyDependencyResolver }
    void setLegacyDependencyResolver(boolean value) { env.enableLegacyDependencyResolver = value }
    boolean getDownloadKotlin() { !version.skipKotlin }
    void setDownloadKotlin(boolean value) { version.skipKotlin = !value }

    FailureAction getOnUnsupportedVersion() { disablePolicy(env.disableOnUnsupportedVersion) }
    void setOnUnsupportedVersion(FailureAction action) { env.disableOnUnsupportedVersion = disablePlugin(action) }
    FailureAction getOnSkippedVersion() { disablePolicy(env.disableOnSkippedVersion) }
    void setOnSkippedVersion(FailureAction action) { env.disableOnSkippedVersion = disablePlugin(action) }
    FailureAction getOnLoaderError() {
        env.disableWhenPrimitiveLoaderError ? FailureAction.STOP_SERVER : FailureAction.CONTINUE
    }
    void setOnLoaderError(FailureAction action) {
        if (action == FailureAction.DISABLE_PLUGIN) {
            throw new InvalidUserDataException('[TabooLib] onLoaderError 仅支持 CONTINUE 或 STOP_SERVER')
        }
        env.disableWhenPrimitiveLoaderError = action == FailureAction.STOP_SERVER
    }

    private static FailureAction disablePolicy(boolean disable) {
        disable ? FailureAction.DISABLE_PLUGIN : FailureAction.CONTINUE
    }

    private static boolean disablePlugin(FailureAction value) {
        if (value == FailureAction.STOP_SERVER) {
            throw new InvalidUserDataException('[TabooLib] 版本检查仅支持 CONTINUE 或 DISABLE_PLUGIN')
        }
        value == FailureAction.DISABLE_PLUGIN
    }

    void repositories(Action<? super Repositories> action) { action.execute(new Repositories(env)) }
    void directories(Action<? super Directories> action) { action.execute(new Directories(env)) }

    static class Repositories {
        private final Env env
        Repositories(Env env) { this.env = env }
        String getCentral() { env.repoCentral }
        void setCentral(String url) { env.repoCentral = url }
        String getTaboolib() { env.repoTabooLib }
        void setTaboolib(String url) { env.repoTabooLib = url }
    }

    static class Directories {
        private final Env env
        Directories(Env env) { this.env = env }
        String getLibraries() { env.fileLibs }
        void setLibraries(String path) { env.fileLibs = path }
        String getAssets() { env.fileAssets }
        void setAssets(String path) { env.fileAssets = path }
    }
}
