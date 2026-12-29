package io.bouckaert.kdav

import java.nio.file.Path

/** Where storage tests run. It must be on ZFS: the tests fail rather than skip without it. */
public val testRoot: Path = Path.of(System.getenv("KDAV_TEST_ROOT") ?: "/kdavtest")
