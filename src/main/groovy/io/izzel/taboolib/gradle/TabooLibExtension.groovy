//file:noinspection unused
package io.izzel.taboolib.gradle

import groovy.transform.Canonical
import io.izzel.taboolib.gradle.description.Description
import org.gradle.api.Action
import org.gradle.api.InvalidUserDataException
import org.gradle.api.provider.Provider
import org.gradle.api.model.ObjectFactory
import org.gradle.api.artifacts.dsl.DependencyHandler
import javax.inject.Inject

@Canonical
class TabooLibExtension {

    /**
     * 是否为子模块（不进行重定向，不产生描述文件）
     */
    boolean subproject = false

    /** 描述文件 */
    Description des = new Description()

    /** 环境文件 */
    Env env = new Env()

    /** 版本文件 */
    Version version = new Version()

    /** 排除文件 */
    List<String> exclude = []

    /** 重定向 */
    Map<String, String> relocation = new LinkedHashMap<>()

    /** 根包名 */
    String rootPackage = null

    /** 分类 */
    String classifier = null

    /** 排除文件 */
    def exclude(String match) {
        exclude += match
    }

    /** 重定向 */
    def relocate(String pre, String post) {
        relocation[pre] = post
    }

    /** 描述文件构造器 */
    def description(Action<? super Description> action) {
        action.execute(des)
    }

    /** 环境文件构造器 */
    def env(Action<? super Env> action) {
        action.execute(env)
    }

    /** 版本文件构造器 */
    def version(Action<? super Version> action) {
        action.execute(version)
    }

    private ArtifactSpec outputs
    private Action<ArtifactSpec> configureClassifier
    private DependencyHandler dependencyHandler

    void attachDependencies(DependencyHandler handler) { dependencyHandler = handler }

    /** 同一构建内只传路径，无需读取其他项目的任务或源码目录。 */
    void embedProjects(String... paths) {
        for (String path : paths) {
            dependencyHandler.add('taboo', dependencyHandler.project(path))
        }
    }

    /** 接受普通依赖记法及版本目录条目，复合构建替换交给 Gradle 处理。 */
    void embed(Object... dependencies) {
        for (Object dependency : dependencies) dependencyHandler.add('taboo', dependency)
    }


    // 使用 Gradle 装饰的配置对象，使 Groovy 闭包与 Kotlin Action 具有相同的接收者。
    @Inject
    protected ObjectFactory getObjects() { throw new UnsupportedOperationException() }

    String getFrameworkVersion() { version.taboolib }
    void setFrameworkVersion(String value) { version.taboolib = value }
    void frameworkVersion(Provider<String> value) { version.useFramework(value) }

    String getCoroutinesVersion() { version.effectiveCoroutines(env) }
    void setCoroutinesVersion(String value) { version.coroutines = value }
    void coroutinesVersion(Provider<String> value) { version.useCoroutines(value) }

    String getProviderName() { env.sharedTabooLibProviderName }
    void setProviderName(String value) { env.sharedTabooLibProviderName = value }

    ProjectRole getRole() {
        subproject ? ProjectRole.LIBRARY : (env.providerRole ? ProjectRole.PROVIDER : ProjectRole.PLUGIN)
    }

    void setRole(ProjectRole value) {
        subproject = value == ProjectRole.LIBRARY
        env.useProviderRole(value == ProjectRole.PROVIDER)
    }

    void packaging(PackagingMode... modes) { env.selectPackaging(modes) }
    void install(Object... names) { env.install(*names) }
    void plugin(Action<? super PluginSpec> action) { action.execute(objects.newInstance(PluginSpec, des)) }
    void runtime(Action<? super RuntimeSpec> action) { action.execute(objects.newInstance(RuntimeSpec, env, version)) }
    void relocation(Action<? super RelocationSpec> action) { action.execute(new RelocationSpec(this)) }
    void metadata(Action<? super MetadataSpec> action) { action.execute(new MetadataSpec(version)) }
    void artifacts(Action<? super ArtifactSpec> action) {
        if (outputs == null) {
            outputs = objects.newInstance(ArtifactSpec)
            configureClassifier?.execute(outputs)
        }
        action.execute(outputs)
    }

    /** 仅显式使用 artifacts 时设置分类约定，保留旧工程先于插件声明的归档默认值。 */
    void whenArtifactsConfigured(Action<ArtifactSpec> action) {
        if (outputs == null) configureClassifier = action
        else action.execute(outputs)
    }

    String primaryClassifier() {
        if (env.sharedTabooLib) return outputs?.shared?.classifier
        return env.bundleModules ? outputs?.embedded?.classifier : null
    }

    String embeddedClassifier() { outputs?.embedded?.classifier ?: 'embedded' }

    /** 约定插件可以先写默认值，最终校验延迟至依赖解析或任务图求值。 */
    void validatePackaging() {
        env.validatePackaging()
        version.validateProviders()
        if (subproject && (env.hasPackaging() || env.providerRole)) {
            throw new InvalidUserDataException('[TabooLib] LIBRARY 不输出插件，请在最终装配项目配置 packaging')
        }
        if (!env.dualPackaging) return
        if (!version.taboolib?.trim()) {
            throw new InvalidUserDataException('[TabooLib] 同时构建共享和内嵌包需要指定 frameworkVersion')
        }
        if (env.modules.empty) {
            throw new InvalidUserDataException('[TabooLib] 双包至少需要一个框架模块')
        }
        if (classifier != null || version.skipTabooLibRelocate) {
            throw new InvalidUserDataException('[TabooLib] 双包不能使用旧 classifier 或关闭框架重定位，请使用 artifacts 配置分类')
        }
        if (outputs?.shared?.classifier?.equalsIgnoreCase(embeddedClassifier())) {
            throw new InvalidUserDataException('[TabooLib] 共享和内嵌包的 classifier 不能相同')
        }
        String provider = env.sharedTabooLibProviderName?.trim() ?: 'TabooLib'
        if (des.dep.dependencies.any { provider.equalsIgnoreCase(it.name) }) {
            throw new InvalidUserDataException("[TabooLib] 双包的提供者依赖由共享包自动注入，请移除手动声明的 ${provider}")
        }
    }
}
