package town.aly.kirakira

import java.io.File
import java.io.IOException

object AtomicWriteTest {
    @JvmStatic
    fun main(args: Array<String>) {
        val prefix = "0123456789abcdef-"
        val target = File(args[0], "atomic/${prefix}123.json")
        writeAtomic(target, byteArrayOf(1))
        val failure = runCatching {
            writeAtomic(target) { out ->
                out.write(2)
                check(target.readBytes().single() == 1.toByte())
                val staged = target.parentFile!!.listFiles()!!.single { it != target }
                check(staged.name.startsWith(prefix)) { "Account cleanup would miss an interrupted write" }
                throw IOException("Interrupted encode")
            }
        }
        check(failure.exceptionOrNull() is IOException)
        check(target.readBytes().single() == 1.toByte())
        writeAtomic(target) { outer ->
            outer.write(3)
            writeAtomic(target, byteArrayOf(4))
            check(target.readBytes().single() == 4.toByte())
        }
        check(target.readBytes().single() == 3.toByte())
        check(target.parentFile?.listFiles()?.single() == target)
        println("Atomic writes preserve existing files on failure, isolate writers and clean up temporary files")
    }
}
