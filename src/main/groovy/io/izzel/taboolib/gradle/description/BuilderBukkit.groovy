package io.izzel.taboolib.gradle.description

class BuilderBukkit extends Builder {

    @Override
    byte[] build(Description description, String projectName, String projectGroup, String projectVersion, boolean skipTabooLibRelocate) {
        String main = skipTabooLibRelocate ? 'taboolib.platform.BukkitPlugin' : "${projectGroup}.taboolib.platform.BukkitPlugin"
        return buildWithMain(description, projectName, projectVersion, main)
    }

    @SuppressWarnings('GroovyAssignabilityCheck')
    byte[] buildWithMain(Description description, String projectName, String projectVersion, String main) {
        def body = startBukkitFile()
        body += "name: ${description.name ?: projectName}"
        body += "main: ${main}"
        body += "version: ${projectVersion}"
        write(body, description.lin.links['homepage'], 'website')

        // authors
        def con = description.con.contributors.collect { it.name }
        writeList(body, con, 'authors')

        // dependency
        writeList(body, description.dep.dependencies
                .findAll { it.with == null || it.with.equalsIgnoreCase('bukkit') }
                .findAll { it.forceDepend() }
                .collect { it.name }, 'depend')
        writeList(body, description.dep.dependencies
                .findAll { it.with == null || it.with.equalsIgnoreCase('bukkit') }
                .findAll { it.optional }
                .collect { it.name }, 'softdepend')
        writeList(body, description.dep.dependencies
                .findAll { it.with == null || it.with.equalsIgnoreCase('bukkit') }
                .findAll { it.loadbefore }
                .collect { it.name }, 'loadbefore')

        // custom nodes
        description.bukkitNodes.each {
            if (it.value instanceof List) {
                writeList(body, it.value, it.key)
            } else {
                write(body, it.value, it.key)
            }
        }

        // Folia
        body += "folia-supported: true"
        return bytes(body)
    }
}
