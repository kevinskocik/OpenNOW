package com.opencloudgaming.opennow
fun main(args: Array<String>) {
    val p = 16683350L
    val random = kotlin.random.Random(5905)
    for (file in args + "synthetic") {
        val rows = if (file == "synthetic") emptyList() else java.io.File(file).readLines().drop(1)
        val ref = original.SurfacePresentationClock(60, original.SurfacePresentationMode.LowLatencyDisplaySync, true)
        val tuned = SurfacePresentationClock(60, SurfacePresentationMode.LowLatencyDisplaySync, true)
        var prev = 0L; var before = 0; var after = 0; var delta = 0L; var max = 0L; var a=0L; var b=0L; var changed=0;var short=0;var oldShort=0
        val count = if (rows.isEmpty()) 72000 else rows.size
        repeat(count) { i ->
            val rec = rows.getOrNull(i)?.split(',')
            val media = i*16666667L
            val now = rec?.get(3)?.toLong() ?: (media + random.nextLong(p/16,15*p/16))
            val sample = rec?.get(2)?.toLong()?.minus(4*p) ?: ((now/p/30*30-1)*p + (i/30%5)*p/48)
            val old = ref.next(media, now, original.DisplayRefresh(sample,p))
            val release = tuned.next(media, now, DisplayRefresh(sample,p))
            if (ref.expectedVsyncNs-a<p/2) before++
            if (tuned.expectedVsyncNs-b<p/2) after++
            if (release-now<8000000) short++
            if (old-now<8000000) oldShort++
            if (old!=release) changed++
            max=maxOf(max,release-old)
            check(release>=now && release>=prev)
            check(tuned.expectedVsyncNs==ref.expectedVsyncNs && release==old)
            prev=release
            a=ref.expectedVsyncNs
            b=tuned.expectedVsyncNs
        }
        println("$file shared=$before->$after changed=$changed maxAddedNs=$max short=$oldShort->$short")
    }
}
