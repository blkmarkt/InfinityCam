package com.infinity.cam

import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfInt
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.core.TermCriteria
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video

/** Multi-frame merge: pick sharpest frame, align others (ECC), reject ghosts, average, sharpen. */
object Merge {
    private var ready = false
    fun init(): Boolean {
        if (!ready) ready = try { OpenCVLoader.initLocal() } catch (e: Throwable) { false }
        return ready
    }

    private fun decode(b: ByteArray): Mat {
        val raw = Mat(1, b.size, CvType.CV_8U); raw.put(0, 0, b)
        val m = Imgcodecs.imdecode(raw, Imgcodecs.IMREAD_COLOR); raw.release(); return m
    }
    private fun smallGray(m: Mat, s: Double): Mat {
        val g = Mat(); Imgproc.cvtColor(m, g, Imgproc.COLOR_BGR2GRAY)
        val o = Mat(); Imgproc.resize(g, o, Size(), s, s, Imgproc.INTER_AREA); g.release(); return o
    }

    fun merge(frames: List<ByteArray>): ByteArray? {
        if (frames.isEmpty()) return null
        if (frames.size == 1 || !init()) return frames.maxByOrNull { it.size }
        val best = frames.indices.maxByOrNull { frames[it].size }!!   // bigger JPEG ~ more detail
        val sc = 0.25
        val ref = decode(frames[best])
        val rs = smallGray(ref, sc); val rf = Mat(); rs.convertTo(rf, CvType.CV_32F, 1.0 / 255); rs.release()
        val acc = Mat(); ref.convertTo(acc, CvType.CV_16UC3)
        val cnt = Mat(ref.size(), CvType.CV_8UC1, Scalar(1.0))
        val one = Mat(ref.size(), CvType.CV_8UC1, Scalar(1.0))
        val refG = Mat(); Imgproc.cvtColor(ref, refG, Imgproc.COLOR_BGR2GRAY)
        Imgproc.GaussianBlur(refG, refG, Size(5.0, 5.0), 0.0)
        for (i in frames.indices) {
            if (i == best) continue
            val cur = decode(frames[i])
            if (cur.empty() || cur.size() != ref.size()) { cur.release(); continue }
            val cs = smallGray(cur, sc); val cf = Mat(); cs.convertTo(cf, CvType.CV_32F, 1.0 / 255); cs.release()
            val warp = Mat.eye(2, 3, CvType.CV_32F)
            try {
                Video.findTransformECC(rf, cf, warp, Video.MOTION_EUCLIDEAN,
                    TermCriteria(TermCriteria.COUNT + TermCriteria.EPS, 40, 1e-4), Mat(), 5)
            } catch (e: Exception) { cur.release(); cf.release(); warp.release(); continue }
            warp.put(0, 2, warp.get(0, 2)[0] / sc); warp.put(1, 2, warp.get(1, 2)[0] / sc)
            val al = Mat()
            Imgproc.warpAffine(cur, al, warp, ref.size(), Imgproc.INTER_LINEAR + Imgproc.WARP_INVERSE_MAP, Core.BORDER_REFLECT)
            val g = Mat(); Imgproc.cvtColor(al, g, Imgproc.COLOR_BGR2GRAY); Imgproc.GaussianBlur(g, g, Size(5.0, 5.0), 0.0)
            val d = Mat(); Core.absdiff(refG, g, d)
            val mask = Mat(); Imgproc.threshold(d, mask, 22.0, 255.0, Imgproc.THRESH_BINARY_INV)   // 255 = same as reference
            Core.add(acc, al, acc, mask, CvType.CV_16U)
            Core.add(cnt, one, cnt, mask)
            cur.release(); cf.release(); warp.release(); al.release(); g.release(); d.release(); mask.release()
        }
        ref.release(); rf.release(); refG.release(); one.release()
        val c3 = Mat(); Core.merge(listOf(cnt, cnt, cnt), c3)
        val c16 = Mat(); c3.convertTo(c16, CvType.CV_16UC3); c3.release(); cnt.release()
        val out16 = Mat(); Core.divide(acc, c16, out16, 1.0, CvType.CV_16U); acc.release(); c16.release()
        val out = Mat(); out16.convertTo(out, CvType.CV_8UC3); out16.release()
        val bl = Mat(); Imgproc.GaussianBlur(out, bl, Size(0.0, 0.0), 1.4)
        Core.addWeighted(out, 1.45, bl, -0.45, 0.0, out); bl.release()
        val mob = MatOfByte()
        Imgcodecs.imencode(".jpg", out, mob, MatOfInt(Imgcodecs.IMWRITE_JPEG_QUALITY, 96))
        out.release()
        return mob.toArray()
    }
}
