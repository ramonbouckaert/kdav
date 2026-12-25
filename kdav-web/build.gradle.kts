import com.github.gradle.node.npm.task.NpmTask

plugins {
    base
    alias(libs.plugins.node)
}

node {
    version = libs.versions.node
    download = true // so that nobody has to install it
    npmInstallCommand = "ci" // exactly what package-lock.json says
}

val buildPage = tasks.register<NpmTask>("buildPage") {
    description = "Checks the types, and builds the page with Vite."
    group = LifecycleBasePlugin.BUILD_GROUP
    dependsOn(tasks.npmInstall)
    args = listOf("run", "build")
    inputs.files("index.html", "package.json", "package-lock.json", "tsconfig.json", "vite.config.ts")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src").withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(layout.buildDirectory.dir("dist"))
}

tasks.assemble {
    dependsOn(buildPage)
}

// kdav-core puts these files into its resources.
configurations.create("page") {
    isCanBeResolved = false
    outgoing.artifact(layout.buildDirectory.dir("dist")) { builtBy(buildPage) }
}
