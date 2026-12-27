import com.github.gradle.node.npm.task.NpmTask

plugins {
    base
    `jvm-toolchains`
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

val installedServer = project(":kdav-server").layout.buildDirectory.dir("install/kdav-server")
val java = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(libs.versions.java.get()) }

val test = tasks.register<NpmTask>("test") {
    description = "Tests the page in browsers, with a real server."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    dependsOn(tasks.npmInstall, ":kdav-server:installDist")
    args = listOf("test")
    environment.put("JAVA_HOME", java.map { it.metadata.installationPath.asFile.path })
    inputs.files("package.json", "package-lock.json", "tsconfig.json", "playwright.config.ts")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("tests").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(installedServer).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.dir(layout.buildDirectory.dir("reports/playwright"))
}

tasks.check {
    dependsOn(test)
}

// kdav-core puts these files into its resources.
configurations.create("page") {
    isCanBeResolved = false
    outgoing.artifact(layout.buildDirectory.dir("dist")) { builtBy(buildPage) }
}
