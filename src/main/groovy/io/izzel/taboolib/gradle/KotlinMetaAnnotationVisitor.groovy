package io.izzel.taboolib.gradle

import org.objectweb.asm.AnnotationVisitor
import org.objectweb.asm.Opcodes

class KotlinMetaAnnotationVisitor extends AnnotationVisitor {

    // 配置缓存兼容：不再持有 Project / TabooLibExtension，仅保留所需的标量值
    String projectGroup

    Map<String, String> relocations

    KotlinMetaAnnotationVisitor(AnnotationVisitor annotationVisitor, String projectGroup, Map<String, String> relocations) {
        super(Opcodes.ASM9, annotationVisitor)
        this.projectGroup = projectGroup
        this.relocations = relocations
    }

    /** 共享框架保留原包名，仅映射 d2 的运行库描述符，不修改 d1 的序列化数据。 */
    static AnnotationVisitor shared(AnnotationVisitor delegate, RelocateRemapper mapping) {
        return new AnnotationVisitor(Opcodes.ASM9, delegate) {
            @Override
            AnnotationVisitor visitArray(String name) {
                def array = super.visitArray(name)
                if (name != 'd2' || array == null) return array
                return new AnnotationVisitor(Opcodes.ASM9, array) {
                    @Override
                    void visit(String key, Object value) {
                        if (value instanceof String && value.contains('Lkotlin')) {
                            value = value.replaceAll('L(kotlin(?:x/coroutines)?/[^;]+);') { match, type ->
                                'L' + mapping.map(type) + ';'
                            }
                        }
                        super.visit(key, value)
                    }
                }
            }
        }
    }

    @Override
    void visit(String name, Object value) {
        if (value instanceof String) {
            def group = projectGroup.replace('.', '/')
            def rep = value.replace("Ltaboolib", "L$group/taboolib")
            relocations.each { k, v ->
                rep = rep.replace("L${k.replace('.', '/')}", "L${v.replace('.', '/')}")
            }
            super.visit(name, rep)
        } else {
            super.visit(name, value)
        }
    }

    @Override
    AnnotationVisitor visitArray(String name) {
        return new KotlinMetaAnnotationVisitor(super.visitArray(name), projectGroup, relocations)
    }
}
