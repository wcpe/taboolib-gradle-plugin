package io.izzel.taboolib.gradle

import org.gradle.api.Action
import org.gradle.api.InvalidUserDataException

/** 归档名的其他部分均沿用 jar 任务的约定。 */
class ArtifactSpec {
    final Output shared = new Output()
    final Output embedded = new Output()

    void shared(Action<? super Output> action) { action.execute(shared) }
    void embedded(Action<? super Output> action) { action.execute(embedded) }

    static class Output {
        String classifier

        void setClassifier(String value) {
            if (!value?.trim() || value != value.trim() || value.find(/[\\\/:*?"<>|\p{Cntrl}]/)) {
                throw new InvalidUserDataException('[TabooLib] classifier 必须是有效的非空文件名片段')
            }
            this.@classifier = value
        }
    }
}
