package cn.linchuan.life

import android.graphics.BitmapFactory
import java.io.File
import java.io.FileOutputStream

object LifeImageFiles {
    @Synchronized
    fun save(root: File,bytes: ByteArray,mime: String?,limit: Int): Pair<String,String> {
        require(mime in setOf("image/jpeg","image/png","image/webp") && bytes.size in 1..limit)
        val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
        require(options.outWidth in 1..10000 && options.outHeight in 1..10000 && options.outWidth.toLong()*options.outHeight<=20000000)
        require(options.outMimeType in setOf("image/jpeg","image/png","image/webp"))
        val hash=LifeMediaPolicy.hashBytes(bytes);val name=hash+".image";val directory=root.canonicalFile
        directory.mkdirs();val target=File(directory,name).canonicalFile;require(target.parentFile==directory)
        if(!target.exists()) {
            val partial=File(directory,name+".partial")
            try { FileOutputStream(partial).use { it.write(bytes);it.fd.sync() };check(partial.renameTo(target)) }
            finally { partial.delete() }
        } else require(LifeMediaPolicy.hashBytes(target.readBytes())==hash)
        return name to hash
    }
}
