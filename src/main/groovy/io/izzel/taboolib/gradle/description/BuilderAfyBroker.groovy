package io.izzel.taboolib.gradle.description

class BuilderAfyBroker extends Builder {

    @Override
    byte[] build(Description description, String projectName, String projectGroup, String projectVersion, boolean skipTabooLibRelocate) {
        String main = skipTabooLibRelocate ? 'taboolib.platform.AfyBrokerPlugin' : "${projectGroup}.taboolib.platform.AfyBrokerPlugin"
        return buildWithMain(description, projectName, projectVersion, main)
    }

    byte[] buildWithMain(Description description, String projectName, String projectVersion, String main) {
        def body = startBukkitFile()
        body += "name: ${description.name ?: projectName}"
        body += "main: ${main}"
        body += "version: ${projectVersion}"
        writeLine(body)
        // authors
        def con = description.con.contributors.collect { it.name }.join(', ')
        write(body, con, 'author')
        writeLine(body)
        // dependency
        writeList(body, description.dep.dependencies
                .findAll { it.with == null || it.with.equalsIgnoreCase('afybroker') }
                .findAll { it.forceDepend() }
                .collect { it.name }, 'depends')
        writeList(body, description.dep.dependencies
                .findAll { it.with == null || it.with.equalsIgnoreCase('afybroker') }
                .findAll { it.optional }
                .collect { it.name }, 'softDepends')
        writeLine(body)
        // custom nodes
        description.bungeeNodes.each {
            if (it.value instanceof List) {
                writeList(body, it.value, it.key)
            } else {
                write(body, it.value, it.key)
            }
        }
        return bytes(body)
    }
}
