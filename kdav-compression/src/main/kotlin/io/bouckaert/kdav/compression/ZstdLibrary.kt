package io.bouckaert.kdav.compression

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

/**
 * The functions of libzstd that are needed here. All are in its
 * [stable interface](https://facebook.github.io/zstd/zstd_manual.html) since version 1.4.
 */
internal class ZstdLibrary private constructor(private val library: SymbolLookup) {
    private val linker = Linker.nativeLinker()
    private val createEncoder = function("ZSTD_createCCtx", ADDRESS)
    private val setEncoderParameter =
        function("ZSTD_CCtx_setParameter", JAVA_LONG, ADDRESS, JAVA_INT, JAVA_INT)
    private val setSize = function("ZSTD_CCtx_setPledgedSrcSize", JAVA_LONG, ADDRESS, JAVA_LONG)
    private val compress = function("ZSTD_compressStream2", JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, JAVA_INT)
    private val freeEncoder = function("ZSTD_freeCCtx", JAVA_LONG, ADDRESS)
    private val createDecoder = function("ZSTD_createDCtx", ADDRESS)
    private val setDecoderParameter =
        function("ZSTD_DCtx_setParameter", JAVA_LONG, ADDRESS, JAVA_INT, JAVA_INT)
    private val decompress = function("ZSTD_decompressStream", JAVA_LONG, ADDRESS, ADDRESS, ADDRESS)
    private val freeDecoder = function("ZSTD_freeDCtx", JAVA_LONG, ADDRESS)
    private val isError = function("ZSTD_isError", JAVA_INT, JAVA_LONG)
    private val allocate = function("malloc", ADDRESS, JAVA_LONG)
    private val free = linker.downcallHandle(find("free"), FunctionDescriptor.ofVoid(ADDRESS))

    private fun function(name: String, result: MemoryLayout, vararg parameters: MemoryLayout): MethodHandle =
        linker.downcallHandle(find(name), FunctionDescriptor.of(result, *parameters))

    private fun find(name: String): MemorySegment =
        library.find(name).or { linker.defaultLookup().find(name) }.orElseThrow()

    /** Starts to compress something that has this [size], if that is known. */
    fun createEncoder(size: Long?): MemorySegment {
        val context = created(createEncoder.invoke() as MemorySegment)
        checked(setEncoderParameter.invoke(context, ENCODER_LEVEL, LEVEL) as Long)
        checked(setEncoderParameter.invoke(context, ENCODER_WINDOW, WINDOW) as Long)
        // With this, it needs less memory for something small.
        if (size != null) checked(setSize.invoke(context, size) as Long)
        return context
    }

    /** Returns 0 if everything that the [step] asks for has been written. */
    fun compress(context: MemorySegment, output: MemorySegment, input: MemorySegment, step: Step): Long =
        checked(compress.invoke(context, output, input, step.ordinal) as Long) // libzstd has the same numbers for them

    fun freeEncoder(context: MemorySegment) {
        freeEncoder.invoke(context) as Long
    }

    fun createDecoder(): MemorySegment {
        val context = created(createDecoder.invoke() as MemorySegment)
        checked(setDecoderParameter.invoke(context, DECODER_MAX_WINDOW, MAX_WINDOW) as Long)
        return context
    }

    /** Returns 0 at the end of a frame, if everything has been written. */
    fun decompress(context: MemorySegment, output: MemorySegment, input: MemorySegment): Long {
        val result = decompress.invoke(context, output, input) as Long
        if (isError(result)) throw CorruptContentException("The content is not valid zstd: error ${-result}")
        return result
    }

    fun freeDecoder(context: MemorySegment) {
        freeDecoder.invoke(context) as Long
    }

    /** Java's own ways to get memory would free it later, or hold up all threads to do that. */
    fun allocate(size: Long): MemorySegment = created(allocate.invoke(size) as MemorySegment).reinterpret(size)

    fun free(memory: MemorySegment) {
        free.invoke(memory)
    }

    private fun created(pointer: MemorySegment): MemorySegment =
        pointer.also { if (it == MemorySegment.NULL) throw OutOfMemoryError("There is no memory for libzstd") }

    private fun checked(result: Long): Long =
        result.also { check(!isError(it)) { "libzstd has failed: error ${-it}" } }

    private fun isError(result: Long): Boolean = isError.invoke(result) as Int != 0

    companion object {
        private const val ENCODER_LEVEL = 100
        private const val ENCODER_WINDOW = 101
        private const val DECODER_MAX_WINDOW = 100

        /**
         * The fastest of the usual ones, so that this is never slower than the network. The default is 3, which takes
         * more than twice as long for text and saves a tenth more. For XML, there is no difference.
         */
        private const val LEVEL = 1

        /**
         * How far back it looks for something that repeats, as a power of two: 512 KiB. Both sides need that much
         * for each thing that is under way. Four times as much would save only a few percent more.
         */
        private const val WINDOW = 19

        /** RFC 9659 section 3: nobody may need more than 8 MiB, and everybody has to accept so much. */
        private const val MAX_WINDOW = 23

        /** Null if this computer does not have it, or if Java may not use it. */
        val installed: ZstdLibrary? = load("libzstd.so.1")

        val required: ZstdLibrary get() = checkNotNull(installed) { "libzstd is not installed" }

        fun load(name: String): ZstdLibrary? = try {
            ZstdLibrary(SymbolLookup.libraryLookup(name, Arena.global()))
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalCallerException) { // without --enable-native-access, at some time in the future
            null
        } catch (_: NoSuchElementException) { // too old
            null
        }
    }
}
