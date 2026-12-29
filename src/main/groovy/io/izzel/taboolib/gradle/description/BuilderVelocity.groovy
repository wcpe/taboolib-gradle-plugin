package io.izzel.taboolib.gradle.description

import com.google.gson.JsonArray
import com.google.gson.JsonObject

class BuilderVelocity extends Builder {

    @Override
    byte[] build(Description description, String projectName, String projectGroup, String projectVersion, boolean skipTabooLibRelocate) {
        String main = skipTabooLibRelocate ? 'taboolib.platform.VelocityPlugin' : "${projectGroup}.taboolib.platform.VelocityPlugin"
        return buildWithMain(description, projectName, projectVersion, main, null, false)
    }

    byte[] buildWithMain(Description description, String projectName, String projectVersion, String main,
                         String sharedProvider, boolean fallback) {
        def info = new JsonObject()
        String name = description.name ?: projectName
        info.addProperty('id', sharedProvider ? name.toLowerCase(Locale.ROOT) : name.toLowerCase())
        info.addProperty('name', name)
        info.addProperty('main', main)
        info.addProperty('version', projectVersion)
        // 作者
        def con = description.con.contributors.collect { it.name }
        writeList(info, con, 'authors')
        // Velocity 依赖使用小写插件标识。只转换提供者，保留用户为其他平台配置的插件名。
        String providerId = sharedProvider?.trim()?.toLowerCase(Locale.ROOT)
        boolean providerAdded = false
        def dependencies = new JsonArray()
        description.dep.dependencies.findAll { it.with == null || it.with.equalsIgnoreCase('velocity') }.each { dep ->
            String id = dep.name
            if (providerId && providerId.equalsIgnoreCase(id)) {
                if (providerAdded) {
                    return
                }
                providerAdded = true
                id = providerId
            }
            dependencies.add(dependency(id, dep.optional))
        }
        // 用户显式限定 Bukkit 依赖时，通用注入会按名字跳过，此处补齐 Velocity 的声明。
        if (providerId && !providerAdded) {
            dependencies.add(dependency(providerId, fallback))
        }
        if (description.dep.dependencies.size() > 0 || dependencies.size() > 0) {
            info.add('dependencies', dependencies)
        }
        return bytes(info)
    }

    private static JsonObject dependency(String id, boolean optional) {
        def value = new JsonObject()
        value.addProperty('id', id)
        value.addProperty('optional', optional)
        return value
    }
}
