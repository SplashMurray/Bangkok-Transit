import com.splashmurray.bangkoktransit.core.*
import java.io.File

/** Works out walking distances between stops: network.bin + walk.bin -> transfers.bin. See tools/transfers.sh. */
fun main(args: Array<String>) {
    val d = File(args.getOrElse(0) { "app/src/main/assets" })
    val net = Network.read(File(d, "network.bin").inputStream())
    val t0 = System.nanoTime()
    val t = Router(net, streets = WalkGraph.read(File(d, "walk.bin").inputStream())).transfers()
    t.write(File(d, "transfers.bin").outputStream())
    println("${t.to.sumOf { it.size }} walks between ${t.to.size} stops, ${(System.nanoTime() - t0) / 1_000_000} ms")
    check(t.to.sumOf { it.size } > 50_000)
}
