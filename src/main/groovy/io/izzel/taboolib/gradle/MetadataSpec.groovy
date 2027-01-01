package io.izzel.taboolib.gradle

/** 控制生成的版本、运行环境及平台描述文件。 */
class MetadataSpec {
    private final Version version
    MetadataSpec(Version version) { this.version = version }

    boolean getGenerateVersionFile() { !version.skipVersionFile }
    void setGenerateVersionFile(boolean value) { version.skipVersionFile = !value }
    boolean getGeneratePlatformFiles() { !version.skipPlatformFile }
    void setGeneratePlatformFiles(boolean value) { version.skipPlatformFile = !value }
}
