package app.hoshino.harness.phone

/** Reads the AAPT2 XmlNode protobuf in an Android App Bundle's base module. */
internal object BundleManifest {
    data class Info(val packageId: String, val version: String, val versionCode: String, val permissions: List<String>)
    private data class Field(val tag: Int, val bytes: ByteArray? = null, val number: Long? = null)

    fun read(bytes: ByteArray): Info {
        require(bytes.size in 1..1_048_576)
        val manifest = element(bytes)
        require(manifest.first == "manifest")
        val attributes = manifest.second
        val permissions = fields(manifest.third).filter { it.tag == 5 }.mapNotNull { field ->
            val node = element(requireNotNull(field.bytes))
            if (node.first.startsWith("uses-permission")) node.second["name"] else null
        }.distinct().sorted()
        val packageId = attributes["package"] ?: error("Package id is missing")
        require(AppTweaks.validPackage(packageId))
        return Info(packageId, attributes["versionName"].orEmpty(), attributes["versionCode"].orEmpty(), permissions)
    }

    private fun element(bytes: ByteArray): Triple<String, Map<String, String>, ByteArray> {
        val data = fields(bytes).firstOrNull { it.tag == 1 }?.bytes ?: return Triple("", emptyMap(), byteArrayOf())
        val rows = fields(data)
        fun text(fields: List<Field>, tag: Int) = fields.firstOrNull { it.tag == tag }?.bytes?.decodeToString()
        val attributes = rows.filter { it.tag == 4 }.mapNotNull { row ->
            val attrs = fields(requireNotNull(row.bytes))
            val name = text(attrs, 2) ?: return@mapNotNull null
            val value = text(attrs, 3) ?: attrs.firstOrNull { it.tag == 6 }?.bytes?.let(::compiledValue).orEmpty()
            name to value.take(300)
        }.toMap()
        return Triple(text(rows, 3).orEmpty(), attributes, data)
    }

    private fun compiledValue(bytes: ByteArray): String = fields(bytes).firstNotNullOfOrNull { item ->
        when (item.tag) {
            2, 3 -> item.bytes?.let(::fields)?.firstOrNull { it.tag == 1 }?.bytes?.decodeToString()
            7 -> item.bytes?.let(::fields)?.firstOrNull { it.tag == 6 || it.tag == 7 }?.number?.toString()
            else -> null
        }
    }.orEmpty()

    private fun fields(bytes: ByteArray): List<Field> {
        var offset = 0
        fun varint(): Long {
            var value = 0L
            repeat(10) { i ->
                require(offset < bytes.size)
                val octet = bytes[offset++].toInt() and 255
                require(i < 9 || octet <= 1)
                value = value or ((octet and 127).toLong() shl (7 * i))
                if (octet and 128 == 0) return value
            }
            error("Invalid protobuf varint")
        }
        fun skip(count: Long) {
            require(count in 0..(bytes.size - offset).toLong())
            offset += count.toInt()
        }
        val result = mutableListOf<Field>()
        while (offset < bytes.size) {
            require(result.size < 10_000)
            val key = varint()
            require(key in 8..0xffff_ffffL)
            val tag = (key ushr 3).toInt()
            val field = when ((key and 7).toInt()) {
                0 -> Field(tag, number = varint())
                1 -> { skip(8); Field(tag) }
                2 -> {
                    val length = varint()
                    val payload = offset
                    skip(length)
                    Field(tag, bytes.copyOfRange(payload, offset))
                }
                5 -> { skip(4); Field(tag) }
                else -> error("Invalid protobuf field")
            }
            result.add(field)
        }
        return result
    }
}
