package io.izzel.taboolib.gradle

import org.gradle.api.Action
import org.gradle.api.Task
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider

import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * jar 的末尾动作仅保存配置数据，不捕获 Project 或其他任务。
 *
 * 执行前先同步扩展配置（见 [TabooLibRelocationSource]），使产物元数据
 * 一定来自用户脚本执行后的最终值。
 */
class TabooLibRelocateAction implements Action<Task>, Serializable {

    private final TabooLibRelocation configuration

    private final TabooLibRelocationSource source

    private final Provider<RegularFile> original
    private final boolean embedded

    TabooLibRelocateAction(TabooLibRelocation configuration, TabooLibRelocationSource source,
                          Provider<RegularFile> original = null, boolean embedded = false) {
        this.embedded = embedded
        this.original = original
        this.configuration = configuration
        this.source = source
    }

    @Override
    void execute(Task task) {
        source.applyTo(configuration)
        if (embedded) {
            configuration.relocate(task.logger, original.get().asFile)
            return
        }
        // 此时 Jar 的内容、用户的 from 和清单都已就绪，尚未移除共享运行库或重写类名。
        if (original?.present) {
            def target = original.get().asFile.toPath()
            Files.createDirectories(target.parent)
            Files.copy(configuration.inJar.toPath(), target, StandardCopyOption.REPLACE_EXISTING)
        }
        configuration.relocate(task.logger)
    }
}
