// Upload service: CIO server; POST /upload receives multipart/form-data, streams every part, answers one line per
// part "<name> <bytes> <sha256>". Used by the workload's load generator.
package cpb

import io.ktor.http.content.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import java.security.MessageDigest

fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toInt() ?: 8090
    embeddedServer(CIO, port = port, host = "127.0.0.1") {
        routing {
            post("/upload") {
                val out = StringBuilder()
                val mp = call.receiveMultipart(formFieldLimit = Long.MAX_VALUE)
                while (true) {
                    val part = mp.readPart() ?: break
                    val md = MessageDigest.getInstance("SHA-256")
                    var n = 0L
                    when (part) {
                        is PartData.FileItem, is PartData.BinaryChannelItem, is PartData.FormItem -> {
                            val ch: ByteReadChannel = when (part) {
                                is PartData.FileItem -> part.provider()
                                is PartData.BinaryChannelItem -> part.provider()
                                else -> ByteReadChannel((part as PartData.FormItem).value.toByteArray())
                            }
                            val buf = ByteArray(65536)
                            while (true) {
                                val r = ch.readAvailable(buf, 0, buf.size)
                                if (r == -1) break
                                if (r > 0) { md.update(buf, 0, r); n += r }
                            }
                        }
                        else -> {}
                    }
                    out.append(part.name).append(' ').append(n).append(' ')
                    md.digest().joinTo(out, "") { "%02x".format(it) }
                    out.append('\n')
                    part.dispose()
                }
                call.respondText(out.toString())
            }
        }
    }.start(wait = true)
}
