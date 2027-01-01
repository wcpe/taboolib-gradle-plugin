package io.izzel.taboolib.gradle

/** 一个产物只使用一种模式。共享和内嵌可以在同一次构建中分别输出。 */
enum PackagingMode {
    SHARED, EMBEDDED, ON_DEMAND
}
