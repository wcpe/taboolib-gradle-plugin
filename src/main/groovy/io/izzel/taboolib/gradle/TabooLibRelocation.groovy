package io.izzel.taboolib.gradle

import io.izzel.taboolib.gradle.description.Builder
import io.izzel.taboolib.gradle.description.Description
import io.izzel.taboolib.gradle.description.Platforms
import org.gradle.api.InvalidUserDataException
import org.gradle.api.logging.Logger
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.commons.ClassRemapper

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.jar.JarEntry
import java.util.jar.JarFile

/** 重定位配置与处理器只持普通数据，可安全保存到 Gradle 配置缓存。 */
class TabooLibRelocation implements Serializable {

    private static final List<Platforms> SHARED_ENTRY_PLATFORMS = [
            Platforms.BUKKIT, Platforms.BUNGEE, Platforms.VELOCITY, Platforms.AFYBROKER
    ].asImmutable()

    static boolean hasSharedEntry(Platforms platform) {
        return SHARED_ENTRY_PLATFORMS.contains(platform)
    }

    boolean enabled = true

    boolean excluded = false

    File inJar

    /** 默认输入随归档 Provider 刷新；仅兼容任务 setter 标记为显式覆盖。 */
    boolean explicitInJar

    Map<String, String> relocations

    String classifier

    boolean api

    boolean subproject

    List<String> exclude

    boolean skipVersionFile

    boolean skipPlatformFile

    Set<String> modules

    Description pluginDescription

    boolean envDebug

    boolean forceDownloadInDev

    String envRepoCentral

    String envRepoTabooLib

    String envFileLibs

    String envFileAssets

    boolean bundleModules

    Map<String, String> bundledInits

    boolean sharedTabooLib

    /** 共享失败回退内嵌：保留框架与模块字节，描述文件用 softdepend 引用提供者 */
    boolean sharedTabooLibFallback

    /** 共享模式提供者插件名（瘦产物 depend / 回退产物 softdepend 的注入目标） */
    String sharedTabooLibProviderName = 'TabooLib'

    boolean enableLegacyDependencyResolver

    boolean enableIsolatedClassloader

    boolean disableOnSkippedVersion

    boolean disableOnUnsupportedVersion

    boolean disableWhenPrimitiveLoaderError

    boolean skipKotlin

    String coroutinesVersion

    String taboolibVersion

    boolean skipKotlinRelocate

    boolean skipTabooLibRelocate

    String kotlinVersion

    boolean deleteCode

    String projectName

    String projectGroup

    String relocationRoot

    String projectVersion

    /** 所有会改变最终产物的配置都属于 jar 输入，包含平台描述和重定位规则顺序。 */
    Map<String, Object> getInputProperties() {
        return [
                enabled: enabled,
                excluded: excluded,
                // 是否显式覆盖输入决定 inJar 是否跟随归档，必须进入指纹，不能只依赖文件变化推断
                explicitInJar: explicitInJar,
                relocations: relocations.collect { key, value -> [key, value] },
                classifier: classifier,
                api: api,
                subproject: subproject,
                exclude: exclude,
                skipVersionFile: skipVersionFile,
                skipPlatformFile: skipPlatformFile,
                modules: modules,
                envDebug: envDebug,
                forceDownloadInDev: forceDownloadInDev,
                envRepoCentral: envRepoCentral,
                envRepoTabooLib: envRepoTabooLib,
                envFileLibs: envFileLibs,
                envFileAssets: envFileAssets,
                bundleModules: bundleModules,
                bundledInits: bundledInits == null ? null : bundledInits.collect { k, v -> [k, v] },
                sharedTabooLib: sharedTabooLib,
                sharedTabooLibFallback: sharedTabooLibFallback,
                sharedTabooLibProviderName: sharedTabooLibProviderName,
                enableLegacyDependencyResolver: enableLegacyDependencyResolver,
                enableIsolatedClassloader: enableIsolatedClassloader,
                disableOnSkippedVersion: disableOnSkippedVersion,
                disableOnUnsupportedVersion: disableOnUnsupportedVersion,
                disableWhenPrimitiveLoaderError: disableWhenPrimitiveLoaderError,
                skipKotlin: skipKotlin,
                coroutinesVersion: coroutinesVersion,
                taboolibVersion: taboolibVersion,
                skipKotlinRelocate: skipKotlinRelocate,
                skipTabooLibRelocate: skipTabooLibRelocate,
                kotlinVersion: kotlinVersion,
                deleteCode: deleteCode,
                projectName: projectName,
                projectGroup: projectGroup,
                projectVersion: projectVersion,
                platformDescriptions: buildPlatformFiles().collectEntries { path, bytes ->
                    [(path): new String(bytes, StandardCharsets.UTF_8)]
                }
        ]
    }

    File getOutputJar() {
        File input = inJar
        if (input == null) {
            throw new IllegalStateException("[TabooLib] 重定位输入 inJar 尚未确定，无法计算产物路径")
        }
        String fileName = input.name
        String suffix = classifier == null ? "" : "-" + classifier
        int index = fileName.lastIndexOf('.')
        // 显式 inJar 允许任意外部文件；无扩展名时直接追加后缀，避免 substring(0, -1) 抛异常
        String name = index < 0 ? fileName + suffix : fileName.substring(0, index) + suffix + fileName.substring(index)
        return new File(input.parentFile, name)
    }

    private Map<String, byte[]> buildPlatformFiles() {
        if (skipPlatformFile || subproject || !enabled || excluded) {
            return [:]
        }
        injectSharedProviderDependency()
        return Platforms.values().findAll { modules.contains(it.module) }.collectEntries { platform ->
            // 共享模式的入口必须由消费者自己的类加载器定义。任务输入和产物使用同一份描述符。
            byte[] bytes
            if (sharedTabooLib && platform == Platforms.VELOCITY) {
                bytes = platform.builder.buildWithMain(pluginDescription, projectName, projectVersion, sharedMainClass(platform),
                        sharedTabooLibProviderName, sharedTabooLibFallback)
            } else if (sharedTabooLib && SHARED_ENTRY_PLATFORMS.contains(platform)) {
                bytes = platform.builder.buildWithMain(pluginDescription, projectName, projectVersion, sharedMainClass(platform))
            } else {
                // 自定义 rootPackage 时入口必须指向重定位后的类，不能继续使用原 group。
                String group = !skipTabooLibRelocate && hasSharedEntry(platform) ? relocationRoot : projectGroup
                bytes = platform.builder.build(pluginDescription, projectName, group, projectVersion, skipTabooLibRelocate)
            }
            [(platform.file): bytes]
        }
    }

    /**
     * 共享模式依赖注入：把对提供者插件的依赖声明并入插件描述。
     *
     * Paper 的类解析顺序（父级 → 自身 jar → 插件组）决定：
     * 瘦消费者（不含框架字节）在提供者加载之前实例化必然 NoClassDefFoundError，
     * 必须用 depend 强制加载顺序；回退变体自带核心引导、可自行下载其余模块，
     * 用 softdepend 仅为确定性（有提供者时先加载它，行为更一致）。
     *
     * 注入幂等（按名字查重），用户显式声明过同名依赖时尊重用户配置不重复注入。
     */
    private void injectSharedProviderDependency() {
        if (!sharedTabooLib || pluginDescription == null) {
            return
        }
        String provider = (sharedTabooLibProviderName ?: 'TabooLib').trim()
        if (provider.isEmpty()) {
            return
        }
        def existing = pluginDescription.dep.dependencies.findAll { it.name == provider }
        if (existing.any { it.with == null }) {
            return
        }
        if (!existing) {
            pluginDescription.dep.name(provider).optional(sharedTabooLibFallback)
            return
        }
        // 针对单个平台的显式依赖只覆盖该平台，其余入口仍需各自的加载顺序。
        for (Platforms platform : SHARED_ENTRY_PLATFORMS) {
            if (modules.contains(platform.module) && !existing.any { it.with.equalsIgnoreCase(platform.key) }) {
                pluginDescription.dep.name(provider).with(platform.key.toLowerCase(Locale.ROOT)).optional(sharedTabooLibFallback)
            }
        }
    }

    /** 只有瘦消费者跳过下载并排除重复的运行库实现。 */
    boolean sharesKotlinRuntime() {
        return sharedTabooLib && usesSharedKotlinPackages()
    }

    /** 自建提供者和瘦消费者需要把相同的运行库引用写入字节码。 */
    boolean usesSharedKotlinPackages() {
        return !skipKotlinRelocate && kotlinVersion && !sharedTabooLibFallback &&
                (sharedTabooLib || (bundleModules && skipTabooLibRelocate))
    }

    /**
     * 原始归档保留了用户的清单、资源顺序及依赖覆盖规则。内嵌依赖按 Gradle 解析顺序展开，
     * 新增内容放在其下一个已有条目前；没有后继的内容按原顺序追加。重名条目始终由原始归档提供。
     */
    private static void visitInputs(File jar, File original, Closure visit) {
        new JarFile(jar).withCloseable { dependencies ->
            if (original == null) {
                dependencies.entries().each { visit(dependencies, it) }
                return
            }
            new JarFile(original).withCloseable { base ->
                Map<String, List<JarEntry>> before = [:]
                List<JarEntry> pending = []
                dependencies.entries().each { JarEntry entry ->
                    if (!base.getJarEntry(entry.name)) {
                        pending.add(entry)
                    } else if (!entry.directory && entry.name != 'META-INF/MANIFEST.MF' && !pending.empty) {
                        before[entry.name] = pending
                        pending = []
                    }
                }
                base.entries().each { JarEntry entry ->
                    before[entry.name]?.each { visit(dependencies, it) }
                    visit(base, entry)
                }
                pending.each { visit(dependencies, it) }
            }
        }
    }

    void relocate(Logger logger, File original = null) {
        if (subproject || !enabled || excluded) {
            return
        }
        def totalStart = System.currentTimeMillis()
        // 配置
        def mapping = relocations.collectEntries { [(it.key.replace('.', '/')), it.value.replace('.', '/')] }
        def remapper = new RelocateRemapper(relocations, mapping as Map<String, String>)
        boolean sharedPackages = usesSharedKotlinPackages()
        String kotlinPackage = sharesKotlinRuntime() ? mapping['kotlin/'] : null
        String coroutinesPackage = kotlinPackage && coroutinesVersion ? mapping['kotlinx/coroutines/'] : null

        // 文件
        def outJar = outputJar
        def tempOut1 = Files.createTempFile(outJar.parentFile.toPath(), "taboolib-", ".jar").toFile()

        // 并行处理 class 文件
        def nThreads = Runtime.getRuntime().availableProcessors()
        def pool = Executors.newFixedThreadPool(nThreads)
        def classCount = 0
        def resourceCount = 0
        try {
            // 收集处理结果（已预压缩），保持顺序
            def results = new ArrayList<Map<String, Object>>()
            def readStart = System.currentTimeMillis()
            def futures = new ArrayList<Future>()
            visitInputs(inJar, original) { JarFile jarFile, JarEntry jarEntry ->
                def path = jarEntry.name
                // 忽略用户定义的文件
                if (exclude.stream().any { String e -> path.startsWith(e) }) {
                    return
                }
                // 共享运行库只由提供者定义。排除原始和已重定位的副本，保留原包名注解和手动管理的依赖。
                if (kotlinPackage && (path.startsWith('kotlin') || path.startsWith('taboolib/kotlin'))) {
                    String mapped = remapper.map(path)
                    if (mapped.startsWith(kotlinPackage) || (coroutinesPackage && mapped.startsWith(coroutinesPackage))) {
                        return
                    }
                }
                // 预读字节，避免线程间共享 JarFile InputStream
                def bytes = jarFile.getInputStream(jarEntry).withCloseable { it.bytes }
                if (path.endsWith(".class")) {
                    classCount++
                    futures.add(pool.submit({
                        // 每个线程创建独立的 remapper 和 visitor
                        def threadRemapper = new RelocateRemapper(relocations, mapping as Map<String, String>)
                        def reader = new ClassReader(bytes)
                        def writer = new ClassWriter(0)
                        def visitor = new TabooLibClassVisitor(writer, deleteCode, skipTabooLibRelocate, relocations, projectName, projectVersion, projectGroup, api)
                        if (sharedPackages) visitor.sharedKotlinRemapper = threadRemapper
                        def rem = new ClassRemapper(visitor, threadRemapper)
                        threadRemapper.remapper = rem
                        reader.accept(rem, 0)
                        // 并行完成 ASM 重写 + 压缩，写入阶段无需再压缩
                        // 用类名显式限定，避免闭包内被 Gradle 任务动态方法分发拦截
                        return TabooLibRelocation.toDeflatedEntry(threadRemapper.map(path), writer.toByteArray())
                    } as Callable<Map<String, Object>>))
                } else {
                    resourceCount++
                    // 非 class 文件也提交到线程池并行压缩
                    futures.add(pool.submit({
                        return TabooLibRelocation.toDeflatedEntry(remapper.map(path), bytes)
                    } as Callable<Map<String, Object>>))
                }
            }
            // 按输入条目顺序收集，不能按线程完成先后写 ZIP。
            futures.each { results.add(it.get() as Map<String, Object>) }
            def asmTime = System.currentTimeMillis() - readStart
            // 串行写入 jar（条目已预压缩，写入阶段为纯 IO）
            def writeStart = System.currentTimeMillis()
            // 描述文件
            def extraEntries = new ArrayList<>()
            if (!skipVersionFile) {
                extraEntries.add(TabooLibRelocation.toDeflatedEntry("META-INF/taboolib/env.properties", buildEnv()))
                extraEntries.add(TabooLibRelocation.toDeflatedEntry("META-INF/taboolib/version.properties", buildVersion()))
            }
            // 插件文件
            def platformFiles = buildPlatformFiles()
            platformFiles.each { path, bytes ->
                extraEntries.add(TabooLibRelocation.toDeflatedEntry(path, bytes))
            }
            for (Platforms platform : SHARED_ENTRY_PLATFORMS) {
                if (!sharedTabooLib || !platformFiles.containsKey(platform.file)) {
                    continue
                }
                String path = sharedMainClass(platform).replace('.', '/') + '.class'
                def mainEntry = TabooLibRelocation.toDeflatedEntry(path, buildSharedMainClass(platform))
                // 检查重定位后的路径，防止写入时按首条去重吞掉入口。原位重复打包允许相同字节。
                if (results.any { it.name == path && !Arrays.equals(it.data as byte[], mainEntry.data as byte[]) }) {
                    throw new InvalidUserDataException("[TabooLib] 共享 ${platform.key} 入口与已有类冲突：${path}，请调整类名或重定位规则")
                }
                extraEntries.add(mainEntry)
            }
            if (bundleModules) {
                // 自打包模式：记录内嵌模块的初始化入口，运行期据此跳过模块下载并调用这些方法
                extraEntries.add(TabooLibRelocation.toDeflatedEntry("META-INF/taboolib/bundled.properties", buildBundled()))
            }
            TabooLibRelocation.writeJar(tempOut1, results, extraEntries)
            def writeTime = System.currentTimeMillis() - writeStart
            def totalTime = System.currentTimeMillis() - totalStart
            Files.copy(tempOut1.toPath(), outJar.toPath(), StandardCopyOption.REPLACE_EXISTING)
            logger.lifecycle("[TabooLib] 已重定位 ${classCount} 个类、${resourceCount} 个资源；ASM ${asmTime}ms（${nThreads} 线程），写入 ${writeTime}ms，总计 ${totalTime}ms")
        } finally {
            pool.shutdownNow()
            Files.deleteIfExists(tempOut1.toPath())
        }
    }

    /**
     * 将原始字节压缩为 zip DEFLATED 条目，并计算 CRC 与大小。
     * 压缩在并行线程池中完成，写入阶段只需顺序写出已压缩数据。
     */
    private static Map<String, Object> toDeflatedEntry(String name, byte[] data) {
        def deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            def baos = new ByteArrayOutputStream(Math.max(64, data.length >> 2))
            def buf = new byte[8192]
            while (!deflater.finished()) {
                int n = deflater.deflate(buf)
                if (n > 0) {
                    baos.write(buf, 0, n)
                }
            }
            def crc = new CRC32()
            crc.update(data)
            return [
                    name : name,
                    data : baos.toByteArray(),
                    crc  : crc.getValue(),
                    csize: (long) baos.size(),
                    usize: (long) data.length,
            ]
        } finally {
            deflater.end()
        }
    }

    /**
     * 手写 zip 容器，直接写入已预压缩的 DEFLATED 数据。
     * 相比 JarOutputStream：避免写入阶段串行压缩，并使用缓冲流减少 syscall。
     * 输出为标准 zip（DEFLATED 条目，已知大小，无数据描述符），行为与原实现兼容。
     */
    private static void writeJar(File file, List<Map<String, Object>> results, List<Map<String, Object>> extras) {
        // 去重，保留首次出现的条目（与原实现行为一致）
        def written = new HashSet<String>()
        def entries = new ArrayList<Map<String, Object>>()
        (results + extras).each { e ->
            if (written.add(e.name as String)) {
                entries.add(e)
            }
        }
        // 固定 DOS 时间戳 1980-01-01 00:00:00
        final int dosTime = 0x00210000
        final int gpf = 0x0800 // 文件名使用 UTF-8 编码
        new BufferedOutputStream(new FileOutputStream(file), 1 << 17).withCloseable { out ->
            // 中央目录缓冲
            def central = new ByteArrayOutputStream(1 << 16)
            long pos = 0
            entries.each { e ->
                byte[] nameBytes = (e.name as String).getBytes(StandardCharsets.UTF_8)
                byte[] data = e.data as byte[]
                long crc = e.crc as long
                long csize = e.csize as long
                long usize = e.usize as long
                long localHeaderOffset = pos
                // 本地文件头
                writeInt(out, 0x04034b50)
                writeShort(out, 20)
                writeShort(out, gpf)
                writeShort(out, 8) // DEFLATED
                writeInt(out, dosTime)
                writeInt(out, crc)
                writeInt(out, csize)
                writeInt(out, usize)
                writeShort(out, nameBytes.length)
                writeShort(out, 0) // extra
                out.write(nameBytes)
                out.write(data)
                pos = localHeaderOffset + 30 + nameBytes.length + csize
                // 中央目录记录
                writeInt(central, 0x02014b50)
                writeShort(central, 20)
                writeShort(central, 20)
                writeShort(central, gpf)
                writeShort(central, 8)
                writeInt(central, dosTime)
                writeInt(central, crc)
                writeInt(central, csize)
                writeInt(central, usize)
                writeShort(central, nameBytes.length)
                writeShort(central, 0) // extra
                writeShort(central, 0) // comment
                writeShort(central, 0) // disk number start
                writeShort(central, 0) // internal attrs
                writeInt(central, 0)   // external attrs
                writeInt(central, localHeaderOffset)
                central.write(nameBytes)
            }
            long cdOffset = pos
            byte[] cdBytes = central.toByteArray()
            out.write(cdBytes)
            // 结束中央目录记录
            writeInt(out, 0x06054b50)
            writeShort(out, 0)
            writeShort(out, 0)
            writeShort(out, entries.size())
            writeShort(out, entries.size())
            writeInt(out, cdBytes.length)
            writeInt(out, cdOffset)
            writeShort(out, 0) // comment
        }
    }

    private static void writeShort(OutputStream out, int v) {
        out.write(v & 0xff)
        out.write((v >>> 8) & 0xff)
    }

    private static void writeInt(OutputStream out, long v) {
        out.write((int) (v & 0xff))
        out.write((int) ((v >>> 8) & 0xff))
        out.write((int) ((v >>> 16) & 0xff))
        out.write((int) ((v >>> 24) & 0xff))
    }

    /** 自打包依赖与运行期清单共用同一补全规则，保留声明顺序且不修改用户的模块集合。 */
    static Set<String> withPlatformImplementations(Set<String> selected) {
        def result = new LinkedHashSet<String>(selected)
        Platforms.values().each { platform ->
            if (platform.hasImpl && selected.contains(platform.module)) {
                result.add(platform.module + '-impl')
            }
        }
        return result
    }

    static String moduleList(Set<String> modules) {
        def selected = new TreeSet<String>(withPlatformImplementations(modules))
        selected.removeIf { it.startsWith('common') }
        return selected.join(',')
    }

    byte[] buildEnv() {
        String selected = moduleList(modules)
        def file = Builder.startBukkitFile()
        file.addAll([
                "debug=" + envDebug,
                "force-download-in-dev=" + forceDownloadInDev,
                "repo-central=" + envRepoCentral,
                "repo-taboolib=" + envRepoTabooLib,
                "file-libs=" + envFileLibs,
                "file-assets=" + envFileAssets,
                "enable-legacy-dependency-resolver=" + enableLegacyDependencyResolver,
                "enable-isolated-classloader=" + enableIsolatedClassloader,
                "disable-on-skipped-version=" + disableOnSkippedVersion,
                "disable-on-unsupported-version=" + disableOnUnsupportedVersion,
                "disable-when-primitive-loader-error=" + disableWhenPrimitiveLoaderError,
                // 自打包模式：模块已内嵌进插件 jar，运行期不再下载。
                // 共享模式（瘦消费者）必须保留模块清单：共享框架下 PrimitiveSettings 全局只读
                // 提供者 jar 的配置，消费者的模块声明靠运行期模块补全机制（ensurePluginModules）
                // 按自己 jar 的这份清单兜底加载——清空它等于让消费者的额外模块静默缺失。
                "module=" + (bundleModules ? "" : selected),
                // 自打包提供者内嵌模块登记：共享框架下消费者按此清单跳过已内嵌模块，
                // 不再为探测这些模块而下载同名 JAR。
                "bundled-modules=" + (bundleModules ? selected : "")
        ])
        return file.join('\n').getBytes(StandardCharsets.UTF_8)
    }

    /**
     * 各平台的引导类分别命名，避免多平台产物中入口互相覆盖或与业务类 XxxPlugin 冲突。
     * 组名为空（未设置 group 的最小工程）时不能拼出前导点——那会产生非法类名，
     * Paper 加载时直接反射失败。
     */
    String sharedMainClass(Platforms platform = Platforms.BUKKIT) {
        String name = pluginDescription?.name ?: projectName
        String simple = (name ?: 'Plugin').replaceAll('[^A-Za-z0-9_]', '_')
        String group = (projectGroup ?: '').trim()
        String suffix = platform == Platforms.BUKKIT ? '__TabooLibMain' : "__TabooLib${platform.key}Main"
        return (group.isEmpty() ? '' : group + '.') + simple + suffix
    }

    /** Velocity 由 Guice 注入三个参数，其他平台均调用对应父类的无参构造。 */
    byte[] buildSharedMainClass(Platforms platform = Platforms.BUKKIT) {
        boolean velocity = platform == Platforms.VELOCITY
        String parent = "taboolib/platform/${platform.key}Plugin"
        String constructor = velocity
                ? '(Lcom/velocitypowered/api/proxy/ProxyServer;Lorg/slf4j/Logger;Ljava/nio/file/Path;)V'
                : '()V'
        String internal = sharedMainClass(platform).replace('.', '/')
        def cw = new ClassWriter(0)
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internal, null, parent, null)
        if (velocity) {
            // 父类按实际入口类上的注解认领插件上下文，插件标识必须与描述符一致。
            String name = pluginDescription?.name ?: projectName
            def plugin = cw.visitAnnotation('Lcom/velocitypowered/api/plugin/Plugin;', true)
            plugin.visit('id', name.toLowerCase(Locale.ROOT))
            plugin.visit('name', name)
            plugin.visit('version', projectVersion)
            plugin.visitEnd()
        }
        def mv = cw.visitMethod(Opcodes.ACC_PUBLIC, '<init>', constructor, null, null)
        if (velocity) {
            mv.visitAnnotation('Lcom/google/inject/Inject;', true).visitEnd()
            mv.visitParameterAnnotation(2, 'Lcom/velocitypowered/api/plugin/annotation/DataDirectory;', true).visitEnd()
        }
        mv.visitCode()
        int slots = velocity ? 4 : 1
        for (int i = 0; i < slots; i++) {
            mv.visitVarInsn(Opcodes.ALOAD, i)
        }
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, parent, '<init>', constructor, false)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(slots, slots)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    /**
     * 自打包模式下内嵌模块的初始化入口清单（每行 `mainClass=mainMethod`）。
     */
    byte[] buildBundled() {
        StringBuilder sb = new StringBuilder()
        if (bundledInits != null && !bundledInits.isEmpty()) {
            // 初始化顺序必须与运行期 loadAll 的模块加载顺序一致：
            // common-env（启动 Kotlin 环境）→ common-util → common-platform-api → 其余模块
            List<String> keys = new ArrayList<>(bundledInits.keySet())
            keys.sort({ String a, String b -> TabooLibRelocation.initPriority(a) <=> TabooLibRelocation.initPriority(b) } as Comparator)
            keys.each { String cls -> sb.append(cls).append('=').append(bundledInits.get(cls)).append('\n') }
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8)
    }

    /** 自打包模式下各内嵌模块初始化入口的优先级（小的先执行） */
    private static int initPriority(String cls) {
        if (cls == "common.env.RuntimeEnv") {
            return 0
        }
        if (cls.startsWith("common.inject.") || cls.startsWith("common.io.")) {
            return 1
        }
        if (cls.startsWith("common.platform.")) {
            return 2
        }
        if (cls.startsWith("module.nms.")) {
            return 3
        }
        return 10
    }

    byte[] buildVersion() {
        def file = Builder.startBukkitFile()
        // 共享瘦包保留编译版本，独立包还会使用版本号生成运行库包名。
        if (usesSharedKotlinPackages()) {
            file.add("kotlin-relocation=shared")
        }
        file.addAll([
                "kotlin=" + kotlinVersion,
                "kotlin-coroutines=" + coroutinesVersion,
                "taboolib=" + taboolibVersion,
                "skip-kotlin-download=" + skipKotlin,
                "skip-kotlin-relocate=" + skipKotlinRelocate,
                "skip-taboolib-relocate=" + skipTabooLibRelocate
        ])
        return file.join('\n').getBytes(StandardCharsets.UTF_8)
    }

    @Override
    String toString() {
        return "TabooLibRelocation{}";
    }
}
