package io.bouckaert.kdav.storage.linux

import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.invoke.MethodHandle

/** A function in the C library. */
internal fun nativeFunction(name: String, type: FunctionDescriptor, vararg options: Linker.Option): MethodHandle {
    val linker = Linker.nativeLinker()
    return linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), type, *options)
}
