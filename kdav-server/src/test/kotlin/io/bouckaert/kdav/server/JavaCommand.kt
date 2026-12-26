package io.bouckaert.kdav.server

import java.lang.management.ManagementFactory
import java.nio.file.Path

/** Measures which code other processes run, like in the process of the tests. All add to the same report. */
private val coverageAgent = ManagementFactory.getRuntimeMXBean().inputArguments
    .filter { it.startsWith("-javaagent:") && "kover" in it }

/** The command that runs the function `main` of the class [main] in a process of its own. */
internal fun javaCommand(main: String, vararg arguments: String): List<String> =
    listOf(Path.of(System.getProperty("java.home"), "bin", "java").toString()) + coverageAgent +
        listOf("--enable-native-access=ALL-UNNAMED", "-cp", System.getProperty("java.class.path"), main) + arguments
