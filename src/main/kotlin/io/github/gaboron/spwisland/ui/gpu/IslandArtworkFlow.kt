// SPDX-License-Identifier: AGPL-3.0-only
// Adapted from GaBoron's AMLL into SPW standard ArtworkFlowRenderer and BlurredCoverArtwork.
// Grain and vignette from AMLL mesh.frag.glsl (832bad5f), SteveXMH and AMLL contributors.
package io.github.gaboron.spwisland.ui.gpu

import io.github.gaboron.spwisland.core.CoverArtwork
import org.jetbrains.skia.*

/** The island's existing render loop drives the flow. Only a new cover needs a blurred texture. */
internal class IslandArtworkFlow(private val resources: IslandGpuResources) : AutoCloseable {
    private class Texture(val image: Image) : AutoCloseable {
        val shader = try {
            image.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR)
        } catch (error: Throwable) {
            image.close()
            throw error
        }

        override fun close() {
            shader.close()
            image.close()
        }
    }

    private val effect = RuntimeEffect.makeForShader(SOURCE)
    private val builder = RuntimeShaderBuilder(effect)
    private val paint = Paint().apply { isAntiAlias = true }
    private var incoming: Texture? = null
    private var outgoing: Texture? = null
    private var artwork: CoverArtwork? = null
    private var hasMissingSince = false
    private var missingSince = 0L
    private var transitionStart = 0L
    private var hasOrigin = false
    private var origin = 0L

    fun draw(canvas: Canvas, path: Path, frame: IslandGpuFrame, fill: Float, now: Long) {
        if (!hasOrigin) {
            origin = now
            hasOrigin = true
        }
        val start = origin
        val cover = frame.snapshot.metadata.cover
        // Metadata can arrive after the track change. Keep the previous artwork during that gap.
        if (cover != null || artwork == null) {
            hasMissingSince = false
        } else if (!hasMissingSince) {
            missingSince = now
            hasMissingSince = true
        }
        val pending = hasMissingSince && now - missingSince < 450_000_000L
        if (incoming == null || (artwork !== cover && !pending)) retarget(cover, now)
        val blend = transition(now)
        if (outgoing != null && blend >= 1f) {
            builder.child("previousArt", checkNotNull(incoming).shader)
            outgoing?.close()
            outgoing = null
        }

        // Anchor the field to the lyric island so opening controls or the queue doesn't move its colors.
        val main = frame.controlIsland?.main
        builder.uniform("origin", main?.x?.toFloat() ?: 0f, main?.y?.toFloat() ?: 0f)
        builder.uniform("resolution", (main?.width ?: frame.width).coerceAtLeast(1).toFloat(),
            (main?.height ?: frame.height).coerceAtLeast(1).toFloat())
        builder.uniform("phase", (((now - start) / 3_500_000_000.0) % (Math.PI * 8)).toFloat())
        builder.uniform("blend", blend)
        builder.uniform("progress", fill, frame.progressOpacity.toFloat())
        builder.makeShader().use { shader ->
            paint.setAlphaf(frame.settings.opacity / 100f)
            paint.shader = shader
            try { canvas.drawPath(path, paint) } finally { paint.shader = null }
        }
    }

    private fun transition(now: Long): Float {
        if (outgoing == null) return 1f
        val t = ((now - transitionStart) / 1_800_000_000.0).coerceIn(0.0, 1.0).toFloat()
        return t * t * (3f - 2f * t)
    }

    private fun retarget(cover: CoverArtwork?, now: Long) {
        val current = incoming
        val previous = outgoing
        val blend = transition(now)
        // Flatten an interrupted fade once so rapid skips never jump to the last target.
        val visible = if (previous != null && current != null && blend < 1f) {
            Texture(mix(previous.image, current.image, blend))
        } else current
        outgoing = visible
        incoming = null
        if (current !== visible) current?.close()
        previous?.close()
        val next = Texture(blurred(cover ?: DEFAULT_ART))
        incoming = next
        artwork = cover
        transitionStart = now
        builder.child("previousArt", (visible ?: next).shader)
        builder.child("nextArt", next.shader)
    }

    private fun mix(first: Image, second: Image, amount: Float): Image =
        Surface.makeRasterN32Premul(EDGE, EDGE).use { target ->
            target.canvas.clear(0)
            Paint().use { weight ->
                weight.blendMode = BlendMode.PLUS
                weight.setAlphaf(1f - amount)
                target.canvas.drawImage(first, 0f, 0f, weight)
                weight.setAlphaf(amount)
                target.canvas.drawImage(second, 0f, 0f, weight)
            }
            target.makeImageSnapshot()
        }

    private fun blurred(cover: CoverArtwork): Image {
        val side = minOf(cover.width, cover.height).toFloat()
        val crop = Rect.makeXYWH((cover.width - side) / 2, (cover.height - side) / 2, side, side)
        // Preserve AMLL's circular 512px crop, 90px transparent margin and 40px blur at thumbnail size.
        val scale = EDGE / 692f
        val bounds = Rect.makeXYWH(90f * scale, 90f * scale, 512f * scale, 512f * scale)
        return Surface.makeRasterN32Premul(EDGE, EDGE).use { source ->
            source.canvas.clear(0)
            source.canvas.clipRRect(RRect.makeXYWH(bounds.left, bounds.top, bounds.width, bounds.height, bounds.width / 2), true)
            source.canvas.drawImageRect(resources.cover(cover), crop, bounds, SamplingMode.LINEAR, null, true)
            Surface.makeRasterN32Premul(EDGE, EDGE).use { target ->
                target.canvas.clear(0)
                ImageFilter.makeBlur(40f * scale, 40f * scale, FilterTileMode.DECAL).use { blur ->
                    Paint().use { filter ->
                        filter.imageFilter = blur
                        source.makeImageSnapshot().use { target.canvas.drawImage(it, 0f, 0f, filter) }
                    }
                }
                target.makeImageSnapshot()
            }
        }
    }

    override fun close() {
        paint.close()
        builder.close()
        effect.close()
        incoming?.close()
        outgoing?.close()
    }

    private companion object {
        const val EDGE = 96
        val DEFAULT_ART = CoverArtwork(2, 2, intArrayOf(
            0xff284a89.toInt(), 0xff387a7d.toInt(), 0xff8a5687.toInt(), 0xff443e86.toInt()))

        const val SOURCE = """
            uniform shader previousArt;
            uniform shader nextArt;
            uniform float2 origin;
            uniform float2 resolution;
            uniform float phase;
            uniform float blend;
            uniform float2 progress;

            float2 rotate(float2 p, float angle) {
                float s = sin(angle);
                float c = cos(angle);
                return float2(c * p.x - s * p.y, s * p.x + c * p.y);
            }

            half4 artwork(float2 uv) {
                float2 coord = clamp(uv, 0.0, 1.0) * float($EDGE);
                if (blend >= 1.0) return nextArt.eval(coord);
                if (blend <= 0.0) return previousArt.eval(coord);
                return mix(previousArt.eval(coord), nextArt.eval(coord), blend);
            }

            half3 layer(half3 base, float2 p, float2 center, float radius, float angle, float opacity) {
                half4 sample = artwork(rotate((p - center) / radius * 0.5, angle) + 0.5);
                return base * (1.0 - sample.a * opacity) + sample.rgb * opacity;
            }

            half4 main(float2 pixel) {
                float2 local = pixel - origin;
                float2 uv = local / resolution;
                float extent = max(resolution.x, resolution.y);
                float2 p = (local - resolution * 0.5) / extent;
                float2 corner = resolution / (2.0 * extent);
                half4 base = artwork(rotate(p / 3.0, -phase * 0.25) + 0.5);
                half3 color = base.rgb + half3(0.025, 0.025, 0.03) * (1.0 - base.a);
                color = layer(color, p, float2(0.0), 1.0, phase * 0.5, 0.75);
                color = layer(color, p, -corner, 0.75, phase, 0.5);
                color = layer(color, p, corner, 0.65, -phase * 0.75, 0.5);

                half3 weights = half3(0.2126, 0.7152, 0.0722);
                float luminance = dot(color, weights);
                color = max(half3(luminance) + (color - luminance) * 1.18, half3(0.0));
                color *= 0.90 / (1.0 + max(0.0, dot(color, weights) - 0.22) * 1.4);
                float vignette = 1.0 - smoothstep(0.3, 0.8, distance(uv, float2(0.5)));
                color *= 0.85 + vignette * 0.15;
                float noise = fract(52.9829189 * fract(dot(local, float2(0.06711056, 0.00583715))));
                color += (noise - 0.5) / 255.0;
                float light = dot(color * color, weights);
                color *= sqrt(0.13 / max(light, 0.13));
                if (uv.x >= 0.0 && uv.x < progress.x && uv.y >= 0.0 && uv.y <= 1.0) {
                    color = mix(color, half3(1.0), 0.11 * progress.y);
                }
                return half4(color, 1.0);
            }
        """
    }
}
