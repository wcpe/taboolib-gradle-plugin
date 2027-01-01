package io.izzel.taboolib.gradle

import org.gradle.api.Action
import org.gradle.api.InvalidUserDataException

/** 只描述本次构建里的模块。独立构建通过坐标和 Gradle 的依赖替换关联。 */
class TabooLibSettingsExtension {
    final Defaults common = new Defaults()
    final Map<String, Module> modules = new LinkedHashMap<>()

    void defaults(Action<? super Defaults> action) { action.execute(common) }

    void library(String... paths) {
        for (String path : paths) select(path, ProjectRole.LIBRARY)
    }

    void library(String path, Action<? super Module> action) {
        action.execute(select(path, ProjectRole.LIBRARY))
    }

    void plugin(String path) { select(path, ProjectRole.PLUGIN) }
    void plugin(String path, Action<? super Module> action) {
        action.execute(select(path, ProjectRole.PLUGIN))
    }

    void provider(String path) { select(path, ProjectRole.PROVIDER) }
    void provider(String path, Action<? super Module> action) {
        action.execute(select(path, ProjectRole.PROVIDER))
    }

    private Module select(String path, ProjectRole role) {
        if (!path?.startsWith(':')) {
            throw new InvalidUserDataException("[TabooLib] 请使用当前构建的绝对项目路径，例如 :server:plugin，收到 ${path}")
        }
        Module module = modules.computeIfAbsent(path) { new Module(role) }
        if (module.role != role) {
            throw new InvalidUserDataException("[TabooLib] ${path} 已声明为 ${module.role}，不能同时声明为 ${role}")
        }
        return module
    }

    /** 在设置阶段展开模块别名，不保存脚本闭包、Project 或版本目录对象。 */
    static class Defaults implements Serializable {
        String frameworkVersion
        String coroutinesVersion
        String providerName
        private PackagingMode[] modes
        private boolean explicitCoroutines
        private final Set<String> installed = new LinkedHashSet<>()

        void setCoroutinesVersion(String value) {
            this.@coroutinesVersion = value
            explicitCoroutines = true
        }

        void packaging(PackagingMode... values) { modes = values }

        void install(Object... modules) {
            for (Object group : modules) {
                if (group instanceof String[]) installed.addAll(group as String[])
                else installed.add(group.toString())
            }
        }

        void applyTo(TabooLibExtension target, boolean usePackaging) {
            if (usePackaging && modes != null) target.packaging(*modes)
            if (frameworkVersion != null) target.frameworkVersion = frameworkVersion
            if (explicitCoroutines) target.coroutinesVersion = coroutinesVersion
            if (providerName != null) target.providerName = providerName
            target.env.modules.addAll(installed)
        }
    }

    static class Module extends Defaults {
        final ProjectRole role
        private final Set<String> projects = new LinkedHashSet<>()
        private final Set<String> coordinates = new LinkedHashSet<>()

        Module(ProjectRole role) { this.role = role }

        void embedProjects(String... paths) { projects.addAll(paths) }
        void embed(String... values) { coordinates.addAll(values) }

        void configure(TabooLibExtension target) {
            target.role = role
            applyTo(target, true)
            projects.each { target.embedProjects(it) }
            coordinates.each { target.embed(it) }
        }
    }
}
