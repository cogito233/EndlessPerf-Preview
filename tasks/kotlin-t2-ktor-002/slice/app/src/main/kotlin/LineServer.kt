// Line-ingest service: CIO server; POST /ingest streams the request body and reads it line by line with
// ByteReadChannel.readUTF8LineTo (CR, LF and CRLF are line delimiters). Answers "<lines> <chars> <hash>", where hash
// is h = 31 * h + line.hashCode() over all lines (64-bit). Used by the workload's load generator.
package cpb

import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*

fun main(args: Array<String>) {
    val port = args.getOrNull(0)?.toInt() ?: 8091
    embeddedServer(CIO, port = port, host = "127.0.0.1") {
        routing {
            post("/ingest") {
                val ch = call.receiveChannel()
                val line = StringBuilder()
                var lines = 0L
                var chars = 0L
                var h = 0L
                while (true) {
                    line.setLength(0)
                    if (!ch.readUTF8LineTo(line)) break
                    lines++
                    chars += line.length
                    h = 31 * h + line.toString().hashCode()
                }
                call.respondText("$lines $chars $h\n")
            }
        }
    }.start(wait = true)
}
