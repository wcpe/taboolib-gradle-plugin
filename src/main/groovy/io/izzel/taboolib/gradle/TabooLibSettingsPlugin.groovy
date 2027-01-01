package io.izzel.taboolib.gradle

import org.gradle.api.InvalidUserDataException
import org.gradle.api.IsolatedAction
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.initialization.Settings
import org.gradle.api.initialization.resolve.RepositoriesMode

/** 可选的 Settings 入口。聚合根、独立构建和无关模块均不自动应用项目插件。 */
class TabooLibSettingsPlugin implements Plugin<Settings> {

    @Override
    void apply(Settings settings) {
        def spec = settings.extensions.create('taboolib', TabooLibSettingsExtension)
        settings.gradle.settingsEvaluated { current ->
            for (String path : spec.modules.keySet()) {
                if (current.findProject(path) == null) {
                    throw new InvalidUserDataException("[TabooLib] 当前构建中没有 ${path}，请先 include 项目。includeBuild 依赖请用 embed 指定坐标")
                }
            }
            boolean central = current.dependencyResolutionManagement.repositoriesMode.get() != RepositoriesMode.PREFER_PROJECT
            current.gradle.lifecycle.beforeProject(new ConfigureProject(spec.common, spec.modules, central))
        }
    }

    /** Gradle 为每个项目隔离此动作，模块间不共享可变的扩展或任务对象。 */
    static final class ConfigureProject implements IsolatedAction<Project> {
        private final TabooLibSettingsExtension.Defaults common
        private final Map<String, TabooLibSettingsExtension.Module> modules
        private final boolean central

        ConfigureProject(TabooLibSettingsExtension.Defaults common,
                         Map<String, TabooLibSettingsExtension.Module> modules, boolean central) {
            this.common = common
            this.modules = modules
            this.central = central
        }

        @Override
        void execute(Project project) {
            def module = modules[project.path]
            project.extensions.add('taboolibProjectDefaults', new ProjectDefaults(common, module, central))
            if (module != null) project.pluginManager.apply(TabooLibPlugin)
        }
    }

    static final class ProjectDefaults {
        final TabooLibSettingsExtension.Defaults common
        final TabooLibSettingsExtension.Module module
        final boolean centralRepositories

        ProjectDefaults(TabooLibSettingsExtension.Defaults common,
                        TabooLibSettingsExtension.Module module, boolean central) {
            this.common = common
            this.module = module
            this.centralRepositories = central
        }

        void configure(TabooLibExtension target) {
            // 公共打包方式只提供给声明为插件的项目，不能改变库、提供者或未选中的旧项目。
            common.applyTo(target, module?.role == ProjectRole.PLUGIN)
            module?.configure(target)
        }
    }
}
