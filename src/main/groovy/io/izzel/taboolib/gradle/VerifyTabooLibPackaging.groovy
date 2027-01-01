package io.izzel.taboolib.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault

import java.util.jar.JarFile

/** 只读取已完成的两个产物，不依赖本机命令或临时解压目录。 */
@DisableCachingByDefault(because = '只读校验，不生成额外产物')
abstract class VerifyTabooLibPackaging extends DefaultTask {
    @InputFile @PathSensitive(PathSensitivity.NONE)
    abstract RegularFileProperty getSharedJar()

    @InputFile @PathSensitive(PathSensitivity.NONE)
    abstract RegularFileProperty getEmbeddedJar()

    @Input abstract ListProperty<String> getPlatforms()
    @Input abstract MapProperty<String, String> getEntries()
    @Input abstract Property<String> getModuleList()
    @Input abstract Property<String> getFrameworkVersion()
    @Input abstract Property<Boolean> getHasVersion()
    @Input abstract Property<Boolean> getRelocateKotlin()

    @TaskAction
    void verify() {
        checkJar(sharedJar.get().asFile, true)
        checkJar(embeddedJar.get().asFile, false)
    }

    private void checkJar(File file, boolean shared) {
        new JarFile(file).withCloseable { jar ->
            def missing = platforms.get().findAll { jar.getJarEntry(it) == null }
            if (missing) throw new GradleException("[TabooLib] ${file.name} 缺少平台描述 ${missing}")
            entries.get().each { own, bundled ->
                if (!jar.getJarEntry(shared ? own : bundled) || jar.getJarEntry(shared ? bundled : own)) {
                    throw new GradleException("[TabooLib] ${file.name} 的平台入口与打包模式不符，应包含 ${shared ? own : bundled}")
                }
            }
            if ((jar.getJarEntry('META-INF/taboolib/bundled.properties') != null) == shared) {
                throw new GradleException("[TabooLib] ${file.name} 内嵌入口清单与打包模式不符")
            }
            if (hasVersion.get()) {
                def version = VerifyTabooLibPackaging.readProperties(jar, 'version')
                def env = VerifyTabooLibPackaging.readProperties(jar, 'env')
                if (version.getProperty('taboolib') != frameworkVersion.get() ||
                        env.getProperty(shared ? 'module' : 'bundled-modules') != moduleList.get() ||
                        version.getProperty('skip-taboolib-relocate') != String.valueOf(shared) ||
                        (relocateKotlin.get() && (version.getProperty('kotlin-relocation') == 'shared') != shared) ||
                        env.getProperty(shared ? 'bundled-modules' : 'module') != '') {
                    throw new GradleException("[TabooLib] ${file.name} 的运行库或模块清单与打包模式不符")
                }
            }
        }
    }

    private static Properties readProperties(JarFile jar, String name) {
        def entry = jar.getJarEntry("META-INF/taboolib/${name}.properties")
        if (!entry) throw new GradleException("[TabooLib] ${jar.name} 缺少 ${name}.properties")
        def result = new Properties()
        jar.getInputStream(entry).withReader('UTF-8') { result.load(it) }
        return result
    }
}
