package io.bouckaert.kdav.compression

/** A way to compress what is sent over HTTP (RFC 9110 section 8.4.1). The best comes first. */
public enum class Coding(
    /** Its name in headers. */
    public val label: String,
) {
    /** RFC 8878. This needs the library libzstd, which nearly every Linux has. */
    Zstd("zstd"),

    /** RFC 1952. */
    Gzip("gzip"),
    ;

    /**
     * What kdav calls a part of a file in the headers `Range` and `Content-Range` if that part is compressed by itself.
     * The numbers there are those of the file. For the usual unit, `bytes`, they would have to be those of the
     * compressed file (RFC 9110 section 14.1.2), and nobody can know what is at any place in that without reading all
     * that comes before.
     */
    public val rangeUnit: String get() = "kdav-$label"

    /** Starts to compress something that has this [size] in bytes, or null if nobody knows yet. */
    public fun encoder(size: Long? = null): Encoder = when (this) {
        Zstd -> ZstdEncoder(ZstdLibrary.required, size)
        Gzip -> GzipEncoder()
    }

    /** Starts to undo this. */
    public fun decoder(): Decoder = when (this) {
        Zstd -> ZstdDecoder(ZstdLibrary.required)
        Gzip -> GzipDecoder()
    }

    public companion object {
        /** Those that work on this computer, the best first. */
        public val available: List<Coding> = entries.filter { it != Zstd || ZstdLibrary.installed != null }

        /** The one that a header calls [name], if it works on this computer. */
        public fun find(name: String): Coding? {
            val label = if (name.equals("x-gzip", ignoreCase = true)) Gzip.label else name // RFC 9110 section 8.4.1.3
            return available.find { it.label.equals(label, ignoreCase = true) }
        }
    }
}
