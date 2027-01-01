package io.izzel.taboolib.gradle

import io.izzel.taboolib.gradle.description.Platforms
import org.gradle.api.GradleException
import org.gradle.api.InvalidUserDataException
import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.artifacts.repositories.MavenArtifactRepository
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.provider.Provider
import org.gradle.api.file.RegularFile
import org.gradle.api.tasks.TaskProvider
import org.gradle.api.tasks.PathSensitivity
import org.gradle.jvm.tasks.Jar
import org.jetbrains.kotlin.gradle.plugin.KotlinPluginWrapperKt

/**
 * TabooLib 构建插件。
 *
 * 全流程不使用 `afterEvaluate` / `gradle.projectsEvaluated`：
 * - `afterEvaluate` 在按需配置（`org.gradle.configureondemand=true`）下会对已求值的工程抛
 *   "cannot be executed in the current context"，同时也是配置缓存的经典障碍；
 * - `gradle.projectsEvaluated` 是构建监听器，属于配置缓存要求里的禁止项。
 *
 * 替代思路是「能惰性的一律惰性」：所有会读取 `taboolib { }` 的取值点都改为 `Provider`，
 * 由 Gradle 在需要的那一刻求值 —— 依赖集合被观察时、任务输入快照时、任务动作执行时。
 * 这些时机都晚于用户脚本，因此拿得到最终配置。
 *
 * 特别注意一个坑：**不能**在 `jar.configure { }` 里直接快照扩展。
 * `jar` 可能被用户在脚本里提前实例化（`tasks.jar { manifest { ... } }`），
 * 那一刻 `taboolib { }` 尚未执行，快照到的会是默认值 —— 产物缺 plugin.yml、
 * 类也没被重定位，且不报错（静默失效）。因此取值一律经 [TabooLibRelocationSource]。
 *
 * 另外为 `subproject = true` 的模块提供精简路径：这类模块会被内联进主插件，
 * 自己既不产出插件 jar 也不做重定位，因此只保留依赖注入与 `taboo` 内联，
 * 不再挂重定位动作，也不声明重定位相关的输入输出。
 */
class TabooLibPlugin implements Plugin<Project> {

    /** 兼容任务名：历史入口，`-x` 与直接按名调用都要继续可用。 */
    static final String MAIN_TASK_NAME = 'taboolibMainTask'

    @Override
    void apply(Project project) {
        // 集中仓库模式的项目必须在应用插件之前决定是否允许项目仓库。
        def defaults = project.extensions.findByType(TabooLibSettingsPlugin.ProjectDefaults)
        if (!defaults?.centralRepositories &&
                project.providers.gradleProperty('taboolib.projectRepositories').getOrElse('true').toBoolean()) {
            registerRepositories(project)
        }

        // 注册扩展
        def tabooExt = project.extensions.create('taboolib', TabooLibExtension)

        // 「构建 API 产物」判定：startParameter 在整次构建内不可变，配置期读取即可，
        // 而请求的任务名本身就是配置缓存键的一部分，不会跨调用串味。
        String apiPath = project.path == ':' ? ':taboolibBuildApi' : project.path + ':taboolibBuildApi'
        def api = project.gradle.startParameter.taskNames.any {
            it == 'taboolibBuildApi' || it == apiPath || it == apiPath.substring(1)
        }

        // 注册配置
        def taboo = project.configurations.maybeCreate('taboo')
        def include = project.configurations.maybeCreate('include')

        tabooExt.attachDependencies(project.dependencies)
        defaults?.configure(tabooExt)
        registerAuxiliaryTasks(project, tabooExt)
        installDependencies(project, tabooExt, taboo, include, api)
        wireJarAndRelocation(project, tabooExt, taboo, api)
    }

    private static void registerRepositories(Project project) {
        def env = new Env()
        def repositories = project.repositories
        // 保留使用者已声明的仓库顺序与过滤规则，避免覆盖平台仓库和企业镜像。
        def existing = repositories.withType(MavenArtifactRepository).collect {
            it.url?.toString()?.replaceAll('/+$', '')
        }
        if (!existing.contains(env.repoTabooLibUpstream.replaceAll('/+$', ''))) {
            repositories.maven { url = project.uri(env.repoTabooLibUpstream) }
        }
        if (!existing.contains(env.repoTabooLib.replaceAll('/+$', ''))) {
            repositories.maven {
                url = project.uri(env.repoTabooLib)
                content { includeGroup(env.repoTabooLibGroup) }
            }
        }
        if (!existing.contains('https://repo.spongepowered.org/maven')) {
            repositories.maven {
                url = project.uri('https://repo.spongepowered.org/maven')
                // 不向 Sponge 请求 IoC 和其他业务依赖，网络故障时也不会阻断后续仓库。
                content { includeGroupByRegex('org[.]spongepowered([.].*)?') }
            }
        }
    }

    /**
     * 注册 `taboolibRefreshDependencies` 与 `taboolibBuildApi` 两个兼容入口。
     *
     * 两者原本在 apply 期就 eager 创建，这里改为惰性注册：任务只在真正被调用时才实例化，
     * 也让 `taboolibBuildApi` 的 `dependsOn(build)` 不必在配置期解析 `build`。
     */
    private static void registerAuxiliaryTasks(Project project, TabooLibExtension tabooExt) {
        // 注册任务 - 刷新依赖
        // 用独立任务类型而不是 doLast 闭包：闭包会捕获脚本对象，配置缓存会判失败。
        project.tasks.register('taboolibRefreshDependencies', TabooLibRefreshDependenciesTask) { TabooLibRefreshDependenciesTask task ->
            task.group = "taboolib"
            // 版本号要等用户脚本执行后才可知，用 Property 延续惰性，同时保证可被配置缓存序列化。
            task.taboolibVersion.convention(project.provider { tabooExt.version.taboolib })
        }

        // 注册任务 - 构建 API 版本
        // `build` 来自 base 插件，用 withPlugin 保证它已存在再接线（内联工程可以没有 base，
        // 原实现靠 try/catch 吞掉同样的场景）。
        def buildApiTask = project.tasks.register('taboolibBuildApi') { task ->
            task.group = "taboolib"
        }
        project.pluginManager.withPlugin('base') {
            buildApiTask.configure { task ->
                task.dependsOn(project.tasks.named('build'))
            }
        }
    }

    /**
     * 依赖注入：全部通过 `Provider` 惰性求值。
     *
     * 原先这些赋值位于 `afterEvaluate` 里，目的是读到用户在 `taboolib { }` 中设置的值。
     * `Configuration.dependencies.addAllLater(Provider)` 让依赖集合在被真正解析 / 观察时才求值，
     * 求值时机同样晚于用户脚本，但不再是「配置期末尾」这个隐式钩子 —— 后者正是按需配置下抛
     * "cannot be executed in the current context" 与配置缓存失配的来源。
     */
    private static void installDependencies(Project project, TabooLibExtension tabooExt,
                                          taboo, include, boolean api) {
        // TabooLib 模块按「是否为必要模块」分流：
        // - api 构建 或（必要模块 且 不是子模块）→ taboo（会内联进产物）
        // - 其余 → compileOnly + testImplementation（仅编译期可见）
        //
        // `taboo` 用 `withDependencies` 而不是 `addAllLater`：前者在解析前把内置模块
        // **追加到用户依赖之后**，与 `afterEvaluate` 时代的位置一致；后者会把惰性依赖
        // 排到用户依赖之前，虽然内容相同但会改变 `jar` 的条目顺序（产物字节随之变化）。
        //
        // ## Isolated Projects 兼容（2026-11 改造）
        //
        // 关键：下面所有 `project.provider { … }` 的闭包**都不再引用 `project`**。
        // IP 下 Gradle 会检查延迟闭包体内的跨项目访问；即使闭包属于本项目，
        // 只要在延迟求值时还持有 Project 引用并调用其方法（`project.dependencies` 等），
        // 就会被计为 configuration-cache problem。
        //
        // 做法：把需要的 `DependencyHandler` 在**配置期**取出来（此时访问本项目完全合法），
        // 闭包只捕获这个 Handler 与纯数据（版本号、模块名列表），不捕获 Project。
        def dependencyHandler = project.dependencies

        taboo.withDependencies(new TabooLibTabooDependenciesAction(project.provider {
            taboolibModuleDependencies(dependencyHandler, tabooExt, api, true)
        }))

        project.pluginManager.withPlugin('java') {
            // 继承 "taboo", "include" 配置
            project.configurations.implementation.extendsFrom(taboo, include)

            // 自动引入 com.mojang:datafixerupper:4.0.26
            // 常量依赖不含扩展读取，保持原来的配置期注入即可。
            project.dependencies.add('compileOnly', 'com.mojang:datafixerupper:4.0.26')

            // 自动引入协程：compileOnly 与 testImplementation 各一份
            project.configurations.compileOnly.dependencies.addAllLater(project.provider {
                coroutinesDependency(dependencyHandler, tabooExt)
            })
            project.configurations.testImplementation.dependencies.addAllLater(project.provider {
                coroutinesDependency(dependencyHandler, tabooExt)
            })

            // 自动引入仅编译期可见的 TabooLib 模块
            project.configurations.compileOnly.dependencies.addAllLater(project.provider {
                taboolibModuleDependencies(dependencyHandler, tabooExt, api, false)
            })
            project.configurations.testImplementation.dependencies.addAllLater(project.provider {
                taboolibModuleDependencies(dependencyHandler, tabooExt, api, false)
            })
        }
    }

    /** 协程依赖：版本为 null（用户显式关闭）时返回空表，等价于「不注入」。
     *
     * 第一个参数是 `DependencyHandler` 而不是 `Project`：本方法只会在延迟 provider 里被调用，
     * 而 IP 下闭包持有 Project 引用会被判跨项目访问（详见 installDependencies 的注释）。
     */
    private static List coroutinesDependency(Object dependencyHandler, TabooLibExtension tabooExt) {
        String coroutines = tabooExt.version.effectiveCoroutines(tabooExt.env)
        if (coroutines == null) {
            return []
        }
        return [dependencyHandler.create('org.jetbrains.kotlinx:kotlinx-coroutines-core:' + coroutines)]
    }

    /**
     * 计算需要注入的 TabooLib 模块依赖。
     *
     * 只在依赖集合被观察时调用，因此读到的 `taboolib { }` 配置一定已经完成。
     *
     * @param forTaboo `true` 取「内联进产物」的那一组，`false` 取「仅编译期」的那一组
     */
    private static List taboolibModuleDependencies(Object dependencyHandler, TabooLibExtension tabooExt,
                                                   boolean api, boolean forTaboo, boolean embedded = false) {
        Env env = tabooExt.env
        tabooExt.validatePackaging()
        String version = tabooExt.version.taboolib
        if (version == null) {
            return []
        }
        // 瘦消费者只编译可见；回退变体仍按传统方式内嵌核心模块。
        boolean slim = !embedded && env.sharedTabooLib && !env.sharedTabooLibFallback
        // 仅自打包需要把隐式平台实现一起内嵌，其余模式仍由运行期按清单补齐。
        boolean bundle = embedded || env.bundleModules
        def modules = bundle ? TabooLibRelocation.withPlatformImplementations(env.modules) : env.modules
        return modules.findAll { String module ->
            boolean inline = !slim && (api || bundle || (isCoreModule(module) && !tabooExt.subproject))
            return inline == forTaboo
        }.collect { String module ->
            dependencyHandler.create("${Env.MODULE_GROUP}:${module}:${version}")
        }
    }

    /**
     * jar 任务接线与重定位挂载。
     *
     * `taboolibMainTask` 与其 `dependsOn(jar)` 保持与历史一致的形态，
     * 重定位的输入输出与末尾动作则在配置期一次性挂好 —— 是否真正生效由
     * [TabooLibRelocation] 里的 `subproject` / `enabled` / `excluded` 在取值时决定。
     * 这样既不需要延后配置，也不需要在 `jar.configure` 里读扩展。
     */
    private static void wireJarAndRelocation(Project project, TabooLibExtension tabooExt, taboo, boolean api) {
        // 配置对象由插件提前建好：`jar` 需要它在配置期挂输入/动作，而那个时点
        // `taboolibMainTask` 可能不该被实例化（subproject 模块）。两者共享同一实例，
        // 因此 `-x` / `enabled = false` / 属性读写双向可见，语义与原先完全一致。
        TabooLibRelocation relocationConfiguration = new TabooLibRelocation()

        def tabooTask = project.tasks.register(MAIN_TASK_NAME, TabooLibMainTask) { TabooLibMainTask task ->
            task.group = "taboolib"
            task.adoptRelocationConfiguration(relocationConfiguration)
        }

        project.pluginManager.withPlugin('java') {
            def jarTaskProvider = project.tasks.named('jar', Jar)

            if (!api) {
                tabooExt.whenArtifactsConfigured {
                    jarTaskProvider.configure { Jar jar ->
                        jar.archiveClassifier.convention(project.provider { tabooExt.primaryClassifier() ?: '' })
                    }
                }
            }
            def dual = project.provider {
                tabooExt.validatePackaging()
                if (api || !tabooExt.env.dualPackaging) return false
                // enabled 可能通过兼容任务的惰性配置改变，只对实际双包项目实现该任务。
                if (!tabooTask.get().enabled || relocationConfiguration.excluded) return false
                if (relocationConfiguration.explicitInJar) {
                    throw new InvalidUserDataException('[TabooLib] 双包不能同时指定外部 inJar，请通过 jar.from 添加原始内容')
                }
                true
            }
            def intermediate = project.layout.buildDirectory.file('intermediates/taboolib/original.jar')
            def original = project.provider { dual.get() ? intermediate.get() : null }

            // 兼容入口：直接按名调用 taboolibMainTask 时也要先产出 jar。
            tabooTask.configure { TabooLibMainTask task ->
                task.dependsOn(jarTaskProvider)
            }

            jarTaskProvider.configure { Jar task ->
                // 内联 taboo 依赖：用 Provider 包装配置的解析，推迟到任务依赖确定之后。
                // 之前是 task.from(taboo.collect { ... })——Groovy collect 会立即调用
                // Configuration.iterator() 触发 cross-project resolve，强制提前 evaluate
                // 所有 taboo(project(":...")) 引用的上游子项目。Gradle 9 严格的
                // DefaultMutationGuard 会因此拒绝部分子项目（如 PublishingPlugin
                // 想注册 afterEvaluate 监听器，但目标 project 已配置完成）。
                // 工程依赖和复合构建替换都由配置提供生产任务，不能只传解压后的文件路径。
                task.dependsOn(taboo)
                task.from(project.provider {
                    taboo.collect { // 在这里打包 "taboo" 依赖
                        // 不要用 File.isDirectory() 判断：那是一次文件系统探测，会让每个依赖产物的
                        // 路径（各子项目 build/libs/*.jsr）登记为 Gradle 配置缓存输入 —— 任一模块
                        // 重新构建都会令配置缓存条目失效，导致每次构建都重新配置整个工程。
                        // 改按扩展名判断：jar 展开内容，其余（目录 / 其它文件）原样收集。
                        // it.name 是纯字符串、zipTree/files 都是惰性文件树，均不触发 stat。
                        if (it.name.endsWith(".jar")) {
                            project.zipTree(it)
                        } else {
                            project.files(it)
                        }
                    }
                })
                task.duplicatesStrategy = DuplicatesStrategy.EXCLUDE
                // 确定性产物设置与历史一致，保证既有产物字节不变。
                task.preserveFileTimestamps = false
                task.reproducibleFileOrder = true
                if (api) {
                    task.getArchiveClassifier().set("api")
                }

                TabooLibRelocationSource source = relocationSource(project, tabooExt, task, api)
                // 先按当前值填一次，让 `subproject` 等判定在配置期就能反映脚本已设置的部分；
                // 若脚本稍后才设置，取值点的 [TabooLibRelocationSource.applyTo] 会再次覆盖。
                source.applyTo(relocationConfiguration, false)

                // 排除选择器允许任务名缩写（如 `-x taboolibM`）。该判定只读 startParameter
                // 与任务名集合，属于配置期常量，结果作为可缓存的布尔输入进入重定位配置。
                relocationConfiguration.excluded = TabooLibTaskExclusions.isExcluded(project, MAIN_TASK_NAME)

                // 自身归档是路径值，不是额外 producer 依赖；map 会禁止 jar 完成前读值。
                def archiveLocation = task.archiveFile
                Provider<File> archiveFile = project.providers.provider { archiveLocation.get().asFile }
                task.inputs.property('taboolib', project.providers.provider(new TabooLibRelocationInputs(relocationConfiguration, source)))
                task.inputs.files(project.providers.provider(new TabooLibRelocationFiles(relocationConfiguration, source, archiveFile, true)))
                        .withPropertyName('taboolibExternalInput').withPathSensitivity(PathSensitivity.NAME_ONLY)
                task.outputs.files(project.providers.provider(new TabooLibRelocationFiles(relocationConfiguration, source, archiveFile, false)))
                        .withPropertyName('taboolibAdditionalOutput')
                task.outputs.cacheIf('TabooLib 重定位与元数据已声明为 jar 输入') { true }

                // jar 负责主产物和可选的原始输入：重定位放在 jar 末尾，Gradle 保存的是
                // 已重定位产物的快照；兼容任务保留入口和配置属性，但不再二次改写输出。
                //
                // finalizer 用 Provider 表达条件：空列表 = 不加这条边。Provider 在任务图构建期求值，
                // 那时 `taboolib { subproject }` 必然已定，因此 subproject 模块**不会**被拉进
                // finalizer 边（`taboolibMainTask` 也不会因此被实例化）。
                def mainTaskRef = tabooTask
                task.finalizedBy(project.provider {
                    tabooExt.subproject ? [] : [mainTaskRef.get()]
                })
                task.inputs.property('taboolibDualPackaging', dual)
                task.outputs.files(project.provider { dual.get() ? [intermediate.get().asFile] : [] })
                        .withPropertyName('taboolibOriginal')
                task.doLast(new TabooLibRelocateAction(relocationConfiguration, source, original))
            }

            wireEmbedded(project, tabooExt, jarTaskProvider, dual, intermediate, taboo)
        }
    }

    private static void wireEmbedded(Project project, TabooLibExtension tabooExt,
                                     TaskProvider<Jar> jarTaskProvider, Provider<Boolean> dual,
                                     Provider<RegularFile> intermediate, def taboo) {
        // 让 Gradle 负责工程替换、变体选择和传递依赖排序。内嵌模块不会回流到共享包的配置。
        def handler = project.dependencies
        def modules = project.configurations.dependencyScope('taboolibEmbeddedModules') {
            it.dependencies.addAllLater(project.provider {
                dual.get() ? taboolibModuleDependencies(handler, tabooExt, false, true, true) : []
            })
        }
        def embeddedClasspath = project.configurations.resolvable('taboolibEmbeddedClasspath') {
            it.extendsFrom(taboo, modules.get())
        }
        // 独立任务只消费原始内容和框架模块，不读取或覆盖共享成品。
        def embeddedTask = project.tasks.register('taboolibEmbeddedJar', Zip) { Zip task ->
            task.group = 'taboolib'
            task.description = '从未重定位的业务内容构建独立内嵌包'
            task.onlyIf('已选择共享和内嵌双包') { dual.get() }
            task.dependsOn(jarTaskProvider)
            def primary = jarTaskProvider.get()
            task.destinationDirectory.set(primary.destinationDirectory)
            task.archiveExtension.set('jar')
            task.archiveClassifier.set(project.provider { tabooExt.embeddedClassifier() })
            task.archiveFileName.set(project.provider {
                String file = primary.archiveFileName.get()
                String stem = file.lastIndexOf('.') > 0 ? file.substring(0, file.lastIndexOf('.')) : file
                String primarySuffix = primary.archiveClassifier.orNull
                if (primarySuffix && stem.endsWith('-' + primarySuffix)) {
                    stem = stem.substring(0, stem.length() - primarySuffix.length() - 1)
                }
                String secondary = stem + '-' + tabooExt.embeddedClassifier() + '.jar'
                if (secondary.equalsIgnoreCase(file)) {
                    throw new InvalidUserDataException('[TabooLib] 共享和内嵌产物不能使用相同的文件名')
                }
                secondary
            })
            task.duplicatesStrategy = DuplicatesStrategy.EXCLUDE
            task.preserveFileTimestamps = false
            task.reproducibleFileOrder = true
            // 不能把主归档已排除的依赖资源重新引入内嵌包。
            task.exclude(primary.excludes)
            task.inputs.file(intermediate).withPropertyName('originalJar').withPathSensitivity(PathSensitivity.NONE)
            // 仅展开内联依赖，业务内容直接从原始归档读取，避免 zipTree 重排自定义资源。
            def files = embeddedClasspath.get()
            task.dependsOn(files)
            task.from(project.provider {
                files.collect { it.name.endsWith('.jar') ? project.zipTree(it) : project.files(it) }
            })
            def configuration = new TabooLibRelocation()
            def source = relocationSource(project, tabooExt, task, false, true)
            task.inputs.property('taboolib', project.providers.provider(new TabooLibRelocationInputs(configuration, source)))
            task.outputs.cacheIf('独立内嵌包的重定位输入已声明') { true }
            task.doLast(new TabooLibRelocateAction(configuration, source, intermediate, true))
        }

        def verification = project.tasks.register('verifyTabooLibPackaging', VerifyTabooLibPackaging) { task ->
            task.group = 'verification'
            task.description = '核对两个产物的入口、模块清单和运行库映射'
            task.onlyIf('已选择共享和内嵌双包') { dual.get() }
            task.sharedJar.set(jarTaskProvider.flatMap { it.archiveFile })
            task.embeddedJar.set(embeddedTask.flatMap { it.archiveFile })
            def requested = project.provider {
                tabooExt.version.skipPlatformFile ? [] : Platforms.values().findAll {
                    tabooExt.env.modules.contains(it.module)
                }
            }
            task.platforms.set(requested.map { it*.file })
            task.entries.set(project.provider {
                def model = new TabooLibRelocation(projectName: project.name, projectGroup: project.group.toString(),
                        pluginDescription: tabooExt.des)
                String root = relocationRoot(project, tabooExt).replace('.', '/')
                requested.get().findAll { TabooLibRelocation.hasSharedEntry(it) }.collectEntries { platform ->
                    String shared = model.sharedMainClass(platform).replace('.', '/') + '.class'
                    [(shared): root + '/taboolib/platform/' + platform.key + 'Plugin.class']
                }
            })
            task.moduleList.set(project.provider { TabooLibRelocation.moduleList(tabooExt.env.modules) })
            task.frameworkVersion.set(project.provider { tabooExt.version.taboolib })
            task.hasVersion.set(project.provider { !tabooExt.version.skipVersionFile })
            task.relocateKotlin.set(project.provider { !tabooExt.version.skipKotlinRelocate })
        }
        project.tasks.named('assemble').configure { task ->
            task.dependsOn(project.provider { dual.get() ? [embeddedTask] : [] })
        }
        project.tasks.named('check').configure { task ->
            task.dependsOn(project.provider { dual.get() ? [verification] : [] })
        }
    }

    /** 无 group 的独立产物也要使用合法的私有包名，避免出现前导点。 */
    private static String relocationRoot(Project project, TabooLibExtension extension) {
        if (extension.rootPackage) return extension.rootPackage
        String group = project.group.toString()
        if (!group && extension.env.hasPackaging()) {
            return 'plugin.' + project.name.replaceAll('[^A-Za-z0-9_]', '_').replaceFirst('^([0-9])', '_$1')
        }
        return group
    }

    /**
     * 构造延迟填充来源。
     *
     * 这里**只**创建 `Provider`，不读取任何 `taboolib { }` 的值，
     * 因此可以在 `jar.configure` 里安全调用（即使 `jar` 被脚本提前实例化）。
     */
    private static TabooLibRelocationSource relocationSource(Project project, TabooLibExtension tabooExt,
                                                             Zip jarTask, boolean api, boolean embedded = false) {
        def versions = tabooExt.version
        def environment = tabooExt.env
        def archiveLocation = jarTask.archiveFile
        // 保持存在性语义（false/null extra 也算存在），但不再沿 Project 动态属性链上溯。
        // extra 仍惰性读取，避免提前实例化 jar 时漏掉随后配置的本项目属性。
        def localExtra = project.extensions.extraProperties
        def gradleDeleteCode = project.providers.gradleProperty('DeleteCode')
        def deleteCode = project.providers.provider { localExtra.has('DeleteCode') || gradleDeleteCode.isPresent() }

        // 自打包模式：从各 TabooLib 模块 jar 的 extra.properties 读取初始化入口
        //
        // 注意：不能直接解析 `taboo` 配置——它可能包含 `taboo project(':x')` 这样的工程依赖，
        // 在配置期解析会迫使 Gradle 去配置上游子工程（曾实测触发「在配置期嵌套配置其它工程 →
        // kotlin.jvm 应用时 projectsEvaluated 非法上下文」而整构建失败）。
        // 因此这里另建一个只含 TabooLib 模块坐标的 detached configuration 来取 jar。
        def dependencyHandler = project.dependencies
        def bundleModules = project.provider { embedded || environment.bundleModules }
        def sharedTabooLib = project.provider { !embedded && environment.sharedTabooLib }
        def bundledModules = project.configurations.detachedConfiguration()
        bundledModules.transitive = false
        bundledModules.dependencies.addAllLater(project.provider {
            taboolibModuleDependencies(dependencyHandler, tabooExt, api, true, embedded)
        })
        // 任务输入、输出和末尾动作共用同一份入口清单。只在首次需要时解析，失败则中止打包。
        def bundledInits = project.objects.mapProperty(String, String)
        bundledInits.set(project.provider {
            tabooExt.validatePackaging()
            if (!bundleModules.get() || versions.taboolib == null) {
                return [:]
            }
            return readBundledInits(bundledModules.files)
        })
        bundledInits.finalizeValueOnRead()

        return new TabooLibRelocationSource(
                api,
                project.provider { versions.taboolib },
                project.provider { versions.effectiveCoroutines(environment) },
                project.provider { embedded ? null : tabooExt.classifier },
                project.provider { tabooExt.subproject },
                project.provider { versions.skipVersionFile },
                project.provider { versions.skipPlatformFile },
                project.provider { versions.skipKotlin },
                project.provider { versions.skipKotlinRelocate },
                project.provider { versions.skipTabooLibRelocate || environment.providerRole },
                deleteCode,
                project.provider { project.name },
                project.provider { project.group.toString() },
                project.provider { project.version.toString() },
                project.provider {
                    // 纯 Java 工程的构建类路径也可能带有 Kotlin 插件，不能用它推断消费者的运行库版本。
                    versions.usesProviderRuntime(environment) && !project.pluginManager.hasPlugin('org.jetbrains.kotlin.jvm')
                            ? Version.PROVIDER_KOTLIN : kotlinPluginVersion(project)
                },
                project.provider { relocationRoot(project, tabooExt) },
                project.provider { new LinkedHashMap<String, String>(tabooExt.relocation) },
                project.provider { new ArrayList<String>(tabooExt.exclude) },
                project.provider { new LinkedHashSet<String>(environment.modules) },
                project.provider { tabooExt.des },
                project.provider { environment.debug },
                project.provider { environment.forceDownloadInDev },
                project.provider { environment.enableLegacyDependencyResolver },
                project.provider { environment.enableIsolatedClassloader },
                project.provider { environment.disableOnSkippedVersion },
                project.provider { environment.disableOnUnsupportedVersion },
                project.provider { environment.disableWhenPrimitiveLoaderError },
                project.provider { environment.repoCentral },
                project.provider { environment.repoTabooLib },
                project.provider { environment.fileLibs },
                project.provider { environment.fileAssets },
                project.providers.provider { archiveLocation.get().asFile },
                bundleModules,
                bundledInits,
                sharedTabooLib,
                project.provider { environment.sharedTabooLibFallback },
                project.provider { environment.sharedTabooLibProviderName })
    }

    /**
     * 读取 Kotlin Gradle 插件版本。
     *
     * 对未应用 Kotlin 插件的工程（纯 Java 插件工程）取不到版本，返回 null；
     * 此时 `skipKotlinRelocate` 通常为 true，不会用到该值。
     */
    private static String kotlinPluginVersion(Project project) {
        // 设置插件和约定插件可能由不同类加载器加载。以目标项目实际应用的 Kotlin 插件为准。
        def kotlin = project.plugins.findPlugin('org.jetbrains.kotlin.jvm')
        if (kotlin != null) return kotlin.pluginVersion
        try {
            return KotlinPluginWrapperKt.getKotlinPluginVersion(project)
        } catch (Throwable ignored) {
            return null
        }
    }

    /** 没有入口文件的模块无需初始化；已声明的入口不能因读取失败或字段错误而被静默丢弃。 */
    private static Map<String, String> readBundledInits(Set<File> files) {
        Map<String, String> inits = new LinkedHashMap<>()
        String path = 'META-INF/taboolib/extra.properties'
        files.each { File file ->
            try {
                new java.util.zip.ZipFile(file).withCloseable { zip ->
                    def entry = zip.getEntry(path)
                    if (entry == null) {
                        return
                    }
                    Properties properties = new Properties()
                    zip.getInputStream(entry).withCloseable { properties.load(it) }
                    String method = properties.getProperty('main-method')?.trim()
                    def classes = properties.getProperty('main', '').split(',', -1).collect { it.trim() }
                    if (!method || classes.any { it.isEmpty() }) {
                        throw new GradleException("[TabooLib] ${file.name} 的 ${path} 必须声明非空的 main 和 main-method")
                    }
                    classes.each { String name ->
                        String previous = inits.put(name, method)
                        if (previous != null && previous != method) {
                            throw new GradleException("[TabooLib] ${file.name} 的 ${path} 与已有初始化入口冲突：${name}")
                        }
                    }
                }
            } catch (IOException | IllegalArgumentException ex) {
                throw new GradleException("[TabooLib] 无法读取 ${file.name} 的 ${path}", ex)
            }
        }
        return inits
    }

    /**
     * 是否为必要模块
     */
    static def isCoreModule(String module) {
        return module == "common" || module == "platform-application" || Platforms.values().any { p -> p.module == module }
    }
}
