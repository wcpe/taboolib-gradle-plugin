package io.izzel.taboolib.gradle

/** 运行期已有的失败处理策略，具体选项受事件类型限制。 */
enum FailureAction {
    CONTINUE, DISABLE_PLUGIN, STOP_SERVER
}
