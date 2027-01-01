package io.izzel.taboolib.gradle

/** 角色由模块声明，和它位于根项目、子项目还是独立构建无关。 */
enum ProjectRole {
    PLUGIN, LIBRARY, PROVIDER
}
