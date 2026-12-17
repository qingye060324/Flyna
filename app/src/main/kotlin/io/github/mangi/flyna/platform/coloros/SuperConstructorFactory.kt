package io.github.mangi.flyna.platform.coloros

import android.content.Context
import android.view.ViewGroup
import dalvik.system.InMemoryDexClassLoader
import java.io.ByteArrayOutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Collections
import java.util.WeakHashMap
import java.util.zip.Adler32

/**
 * R8 全程序内联可能抹除宿主自定义 View 的 `<init>(Context)` 构造器，只保留对其父类
 * `ViewGroup(Context, AttributeSet)` 的直接调用。此工厂在运行时生成极简 DEX，执行与宿主相同的指令序列。
 */
internal object SuperConstructorFactory {
    private const val FACTORY_BINARY_NAME = "io.github.mangi.flyna.generated.HostViewFactory"
    private const val FACTORY_DESCRIPTOR = "Lio/github/mangi/flyna/generated/HostViewFactory;"
    private const val OBJECT_DESCRIPTOR = "Ljava/lang/Object;"
    private const val CONTEXT_DESCRIPTOR = "Landroid/content/Context;"
    private const val ATTR_SET_DESCRIPTOR = "Landroid/util/AttributeSet;"
    private const val VIEW_GROUP_DESCRIPTOR = "Landroid/view/ViewGroup;"
    private const val ENDIAN_CONSTANT = 0x12345678
    private const val NO_INDEX = -1

    private val cache = Collections.synchronizedMap(WeakHashMap<ClassLoader, MutableMap<String, Method>>())

    fun createViewGroup(loader: ClassLoader, className: String, context: Context): ViewGroup {
        val targetClass = loader.loadClass(className)
        require(ViewGroup::class.java.isAssignableFrom(targetClass)) { "TARGET_NOT_VIEW_GROUP: $className" }
        try {
            return targetClass.getConstructor(Context::class.java).newInstance(context) as ViewGroup
        } catch (_: NoSuchMethodException) {
        }
        val factoryMethod = cachedCreateMethod(loader, className)
        return try {
            factoryMethod.invoke(null, context) as ViewGroup
        } catch (exception: InvocationTargetException) {
            val cause = exception.cause
            if (cause is Error) throw cause
            throw exception
        }
    }

    private fun cachedCreateMethod(loader: ClassLoader, className: String): Method {
        val perLoader = cache.getOrPut(loader) { mutableMapOf() }
        synchronized(perLoader) {
            return perLoader.getOrPut(className) {
                val targetDescriptor = "L${className.replace('.', '/')};"
                val dexBytes = buildViewGroupFactoryDex(targetDescriptor)
                val dexLoader = InMemoryDexClassLoader(ByteBuffer.wrap(dexBytes), loader)
                dexLoader.loadClass(FACTORY_BINARY_NAME).getMethod("create", Context::class.java)
            }
        }
    }

    internal fun buildViewGroupFactoryDex(targetDescriptor: String): ByteArray {
        val rawStrings = linkedSetOf(
            "<init>",
            CONTEXT_DESCRIPTOR,
            ATTR_SET_DESCRIPTOR,
            VIEW_GROUP_DESCRIPTOR,
            OBJECT_DESCRIPTOR,
            FACTORY_DESCRIPTOR,
            targetDescriptor,
            "LL",
            "V",
            "VLL",
            "create",
        ).sortedWith { a, b -> compareUnsignedBytes(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8)) }

        fun strIdx(value: String): Int = rawStrings.indexOf(value).also { check(it >= 0) }

        val typeDescriptors = linkedSetOf(
            CONTEXT_DESCRIPTOR,
            ATTR_SET_DESCRIPTOR,
            VIEW_GROUP_DESCRIPTOR,
            OBJECT_DESCRIPTOR,
            FACTORY_DESCRIPTOR,
            targetDescriptor,
            "V",
        ).sortedBy { strIdx(it) }

        fun typeIdx(descriptor: String): Int = typeDescriptors.indexOf(descriptor).also { check(it >= 0) }

        data class ProtoSpec(val shorty: String, val returnType: String, val params: List<String>) {
            val shortyIdx get() = strIdx(shorty)
            val returnTypeIdx get() = typeIdx(returnType)
            val paramTypeIdxs get() = params.map(::typeIdx)
        }

        val protos = listOf(
            ProtoSpec("LL", VIEW_GROUP_DESCRIPTOR, listOf(CONTEXT_DESCRIPTOR)),
            ProtoSpec("VLL", "V", listOf(CONTEXT_DESCRIPTOR, ATTR_SET_DESCRIPTOR)),
        ).sortedWith { a, b ->
            val r = a.returnTypeIdx.compareTo(b.returnTypeIdx)
            if (r != 0) r else compareIntLists(a.paramTypeIdxs, b.paramTypeIdxs)
        }

        val createProtoIdx = protos.indexOfFirst { it.shorty == "LL" }
        val initProtoIdx = protos.indexOfFirst { it.shorty == "VLL" }

        data class MethodSpec(val declaringType: String, val protoIdx: Int, val name: String) {
            val classIdx get() = typeIdx(declaringType)
            val nameIdx get() = strIdx(name)
        }

        val methods = listOf(
            MethodSpec(VIEW_GROUP_DESCRIPTOR, initProtoIdx, "<init>"),
            MethodSpec(FACTORY_DESCRIPTOR, createProtoIdx, "create"),
        ).sortedWith { a, b ->
            val c = a.classIdx.compareTo(b.classIdx)
            if (c != 0) c else {
                val n = a.nameIdx.compareTo(b.nameIdx)
                if (n != 0) n else a.protoIdx.compareTo(b.protoIdx)
            }
        }

        val viewGroupInitMethodIdx = methods.indexOfFirst { it.declaringType == VIEW_GROUP_DESCRIPTOR }
        val createMethodIdx = methods.indexOfFirst { it.declaringType == FACTORY_DESCRIPTOR }
        val targetTypeIdx = typeIdx(targetDescriptor)

        // 按 DEX 节顺序计算偏移: header -> string_ids -> type_ids -> proto_ids -> method_ids -> class_defs -> data
        val headerSize = 0x70
        val stringIdsOff = headerSize
        val typeIdsOff = stringIdsOff + rawStrings.size * 4
        val protoIdsOff = typeIdsOff + typeDescriptors.size * 4
        val methodIdsOff = protoIdsOff + protos.size * 12
        val classDefsOff = methodIdsOff + methods.size * 8
        val dataOff = classDefsOff + 32

        val dataStream = ByteArrayOutputStream()
        fun dataCursor(): Int = dataOff + dataStream.size()
        fun alignData4() {
            while ((dataOff + dataStream.size()) % 4 != 0) dataStream.write(0)
        }

        // 1. type_list (4 字节对齐)
        val protoParamOffsets = IntArray(protos.size)
        for ((i, proto) in protos.withIndex()) {
            alignData4()
            protoParamOffsets[i] = dataCursor()
            writeInt(dataStream, proto.params.size)
            for (pIdx in proto.paramTypeIdxs) writeShort(dataStream, pIdx)
        }

        // 2. code_item (4 字节对齐)
        alignData4()
        val codeItemOff = dataCursor()
        // registers=3 (v0, v1, v2=Context), ins=1, outs=3, tries=0, debug_info=0, insns_size=7
        writeShort(dataStream, 3)
        writeShort(dataStream, 1)
        writeShort(dataStream, 3)
        writeShort(dataStream, 0)
        writeInt(dataStream, 0)
        writeInt(dataStream, 7)
        // new-instance v0, targetTypeIdx
        writeShort(dataStream, 0x0022)
        writeShort(dataStream, targetTypeIdx)
        // const/4 v1, #0
        writeShort(dataStream, 0x0112)
        // invoke-direct {v0, v2, v1}, ViewGroup.<init>(Context, AttributeSet)
        writeShort(dataStream, 0x3070)
        writeShort(dataStream, viewGroupInitMethodIdx)
        writeShort(dataStream, 0x0120)
        // return-object v0
        writeShort(dataStream, 0x0011)

        // 3. class_data_item (ULEB128 编码)
        val classDataOff = dataCursor()
        writeUleb128(dataStream, 0) // static_fields_size
        writeUleb128(dataStream, 0) // instance_fields_size
        writeUleb128(dataStream, 1) // direct_methods_size
        writeUleb128(dataStream, 0) // virtual_methods_size
        writeUleb128(dataStream, createMethodIdx)
        writeUleb128(dataStream, 0x0009) // PUBLIC | STATIC
        writeUleb128(dataStream, codeItemOff)

        // 4. string_data_item
        val stringDataOffsets = IntArray(rawStrings.size)
        for ((i, s) in rawStrings.withIndex()) {
            stringDataOffsets[i] = dataCursor()
            writeUleb128(dataStream, s.length)
            dataStream.write(s.toByteArray(Charsets.UTF_8))
            dataStream.write(0)
        }

        // 5. map_list (4 字节对齐)
        alignData4()
        val mapOff = dataCursor()
        data class MapItem(val type: Int, val size: Int, val offset: Int)
        val mapItems = listOf(
            MapItem(0x0000, 1, 0),
            MapItem(0x0001, rawStrings.size, stringIdsOff),
            MapItem(0x0002, typeDescriptors.size, typeIdsOff),
            MapItem(0x0003, protos.size, protoIdsOff),
            MapItem(0x0005, methods.size, methodIdsOff),
            MapItem(0x0006, 1, classDefsOff),
            MapItem(0x1001, protos.size, protoParamOffsets[0]),
            MapItem(0x2001, 1, codeItemOff),
            MapItem(0x2000, 1, classDataOff),
            MapItem(0x2002, rawStrings.size, stringDataOffsets[0]),
            MapItem(0x1000, 1, mapOff),
        )
        writeInt(dataStream, mapItems.size)
        for (item in mapItems) {
            writeShort(dataStream, item.type)
            writeShort(dataStream, 0)
            writeInt(dataStream, item.size)
            writeInt(dataStream, item.offset)
        }

        val dataBytes = dataStream.toByteArray()
        val fileSize = dataOff + dataBytes.size

        val out = ByteArrayOutputStream(fileSize)
        out.write("dex\n035\u0000".toByteArray(Charsets.US_ASCII))
        writeInt(out, 0) // checksum 占位
        out.write(ByteArray(20)) // SHA-1 占位
        writeInt(out, fileSize)
        writeInt(out, headerSize)
        writeInt(out, ENDIAN_CONSTANT)
        writeInt(out, 0) // link_size
        writeInt(out, 0) // link_off
        writeInt(out, mapOff)
        writeInt(out, rawStrings.size)
        writeInt(out, stringIdsOff)
        writeInt(out, typeDescriptors.size)
        writeInt(out, typeIdsOff)
        writeInt(out, protos.size)
        writeInt(out, protoIdsOff)
        writeInt(out, 0) // field_ids_size
        writeInt(out, 0) // field_ids_off
        writeInt(out, methods.size)
        writeInt(out, methodIdsOff)
        writeInt(out, 1) // class_defs_size
        writeInt(out, classDefsOff)
        writeInt(out, dataBytes.size)
        writeInt(out, dataOff)

        for (off in stringDataOffsets) writeInt(out, off)
        for (desc in typeDescriptors) writeInt(out, strIdx(desc))
        for ((i, proto) in protos.withIndex()) {
            writeInt(out, proto.shortyIdx)
            writeInt(out, proto.returnTypeIdx)
            writeInt(out, protoParamOffsets[i])
        }
        for (m in methods) {
            writeShort(out, m.classIdx)
            writeShort(out, m.protoIdx)
            writeInt(out, m.nameIdx)
        }
        // class_def_item (32 字节)
        writeInt(out, typeIdx(FACTORY_DESCRIPTOR))
        writeInt(out, 0x0011) // PUBLIC | FINAL
        writeInt(out, typeIdx(OBJECT_DESCRIPTOR))
        writeInt(out, 0) // interfaces_off
        writeInt(out, NO_INDEX) // source_file_idx
        writeInt(out, 0) // annotations_off
        writeInt(out, classDataOff)
        writeInt(out, 0) // static_values_off

        out.write(dataBytes)

        val result = out.toByteArray()
        check(result.size == fileSize)

        val digest = MessageDigest.getInstance("SHA-1").apply {
            update(result, 32, result.size - 32)
        }.digest()
        System.arraycopy(digest, 0, result, 12, 20)

        val adler = Adler32().apply {
            update(result, 12, result.size - 12)
        }.value.toInt()
        result[8] = (adler and 0xFF).toByte()
        result[9] = ((adler ushr 8) and 0xFF).toByte()
        result[10] = ((adler ushr 16) and 0xFF).toByte()
        result[11] = ((adler ushr 24) and 0xFF).toByte()

        return result
    }

    private fun writeShort(stream: ByteArrayOutputStream, value: Int) {
        stream.write(value and 0xFF)
        stream.write((value ushr 8) and 0xFF)
    }

    private fun writeInt(stream: ByteArrayOutputStream, value: Int) {
        stream.write(value and 0xFF)
        stream.write((value ushr 8) and 0xFF)
        stream.write((value ushr 16) and 0xFF)
        stream.write((value ushr 24) and 0xFF)
    }

    private fun writeUleb128(stream: ByteArrayOutputStream, value: Int) {
        var remaining = value
        while (true) {
            val chunk = remaining and 0x7F
            remaining = remaining ushr 7
            if (remaining == 0) {
                stream.write(chunk)
                return
            }
            stream.write(chunk or 0x80)
        }
    }

    private fun compareUnsignedBytes(a: ByteArray, b: ByteArray): Int {
        val min = minOf(a.size, b.size)
        for (i in 0 until min) {
            val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return a.size - b.size
    }

    private fun compareIntLists(a: List<Int>, b: List<Int>): Int {
        val min = minOf(a.size, b.size)
        for (i in 0 until min) {
            val diff = a[i].compareTo(b[i])
            if (diff != 0) return diff
        }
        return a.size - b.size
    }
}
