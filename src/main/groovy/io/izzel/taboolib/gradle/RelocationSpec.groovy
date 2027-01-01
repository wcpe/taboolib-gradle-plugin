package io.izzel.taboolib.gradle

/** 只负责重定位配置，保留顶层 relocate 和 exclude 的原有顺序及匹配方式。 */
class RelocationSpec {
    private final TabooLibExtension extension

    RelocationSpec(TabooLibExtension extension) { this.extension = extension }

    String getRootPackage() { extension.rootPackage }
    void setRootPackage(String value) { extension.rootPackage = value }
    boolean getKotlin() { !extension.version.skipKotlinRelocate }
    void setKotlin(boolean value) { extension.version.skipKotlinRelocate = !value }
    boolean getTaboolib() { !extension.version.skipTabooLibRelocate }
    void setTaboolib(boolean value) { extension.version.skipTabooLibRelocate = !value }
    void relocate(String from, String to) { extension.relocate(from, to) }
    void exclude(String prefix) { extension.exclude(prefix) }
}
