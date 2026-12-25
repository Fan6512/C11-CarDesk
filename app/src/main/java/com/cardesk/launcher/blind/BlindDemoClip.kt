package com.cardesk.launcher.blind

import java.security.MessageDigest

/** Fixed first-party synthetic diagnostic clip. Not a source adapter and has no device or permission evidence. */
internal object BlindDemoClip {
    const val SHA256 = "1319cd1f9c46ddd66f118145bfe3319e8cbba1d01347f8ec5ff7446af75369e0"
    const val SIZE = 29314
    const val FRAME_COUNT = 7
    const val PLAYBACK_FRAMES = 4 // extra encoded pictures allow bounded decoder delay; no final tail flush
    const val FRAME_PERIOD_US = 333333L // generated demonstration cadence, not source capture time
    data class Clip(val config: BlindAvcPicture.Config, val units: List<ByteArray>)
    fun parse(bytes: ByteArray): Clip {
        require(bytes.size == SIZE)
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        require(sha == SHA256)
        // The immutable generated fixture has explicit AUDs. Use the same SPS/PPS and picture parser
        // as live input; grouping here is only for this hash-pinned local clip, not a second source parser.
        val groups = mutableListOf<MutableList<ByteArray>>()
        for (nal in BlindProtocol.splitAnnexB(bytes)) {
            if ((nal[0].toInt() and 31) == 9) groups.add(mutableListOf())
            require(groups.isNotEmpty()); groups.last().add(nal)
        }
        require(groups.size == FRAME_COUNT)
        val sps = mutableMapOf<Int,BlindAvcPicture.Sps>()
        val pps = mutableMapOf<Int,BlindAvcPicture.Pps>()
        var config: BlindAvcPicture.Config? = null
        val units = groups.mapIndexed { i, group ->
            var slice: BlindAvcPicture.Slice? = null
            for (nal in group) when (nal[0].toInt() and 31) {
                9 -> require(slice == null)
                7 -> { require(i == 0 && slice == null); val s = BlindAvcPicture.sps(nal); sps[s.id] = s }
                8 -> { require(i == 0 && slice == null); val p = BlindAvcPicture.pps(nal); pps[p.id] = p }
                1, 5 -> {
                    val v = BlindAvcPicture.slice(nal,sps,pps)
                    require(v.identity.idr == (i == 0))
                    val old = slice
                    require(if (old == null) v.firstMb == 0 else v.identity == old.identity && v.firstMb > old.firstMb)
                    require(config?.same(v.config) != false)
                    config = v.config; slice = v
                }
                else -> error("Unexpected synthetic fixture NAL")
            }
            requireNotNull(slice)
            group.fold(byteArrayOf()) { out, nal -> out + byteArrayOf(0,0,0,1) + nal }
        }
        val c = requireNotNull(config)
        require(c.width == FisheyeProjection.SOURCE_WIDTH && c.height == FisheyeProjection.SOURCE_HEIGHT)
        return Clip(c,units)
    }
}
