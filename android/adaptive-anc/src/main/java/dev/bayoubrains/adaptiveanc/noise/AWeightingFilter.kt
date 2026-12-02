/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 * Copyright (C) 2026 Bayou-Brains
 *
 * IEC 61672-1 A-weighting analog poles, bilinear-transformed at the capture
 * rate and normalized to 0 dB at 1 kHz. This is a standard filter, not a
 * calibration of the phone microphone. Results stay estimated dBA.
 */
package dev.bayoubrains.adaptiveanc.noise

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

class AWeightingFilter private constructor(
    private val sections: Array<Biquad>,
) {
    fun reset() {
        sections.forEach { it.reset() }
    }

    fun process(sample: Double): Double {
        var value = sample
        for (section in sections) {
            value = section.process(value)
            if (!value.isFinite()) {
                reset()
                return 0.0
            }
        }
        return value
    }

    fun process(samples: DoubleArray): DoubleArray = DoubleArray(samples.size) { process(samples[it]) }

    private class Biquad(
        private val b0: Double,
        private val b1: Double,
        private val b2: Double,
        private val a1: Double,
        private val a2: Double,
    ) {
        private var s1 = 0.0
        private var s2 = 0.0

        fun reset() {
            s1 = 0.0
            s2 = 0.0
        }

        fun process(input: Double): Double {
            val output = b0 * input + s1
            s1 = b1 * input - a1 * output + s2
            s2 = b2 * input - a2 * output
            return output
        }
    }

    companion object {
        fun design(sampleRate: Int): AWeightingFilter {
            require(sampleRate > 0)
            val f1 = 20.598997
            val f2 = 107.65265
            val f3 = 737.86223
            val f4 = 12194.217
            val w1 = 2.0 * PI * f1
            val w2 = 2.0 * PI * f2
            val w3 = 2.0 * PI * f3
            val w4 = 2.0 * PI * f4
            val k = 2.0 * sampleRate
            val sections = arrayOf(
                bilinear(k, 1.0, 0.0, 0.0, 1.0, 2.0 * w1, w1 * w1),
                bilinear(k, 1.0, 0.0, 0.0, 1.0, 2.0 * w4, w4 * w4),
                bilinear(k, 0.0, 0.0, 1.0, 1.0, w2 + w3, w2 * w3),
            )
            val gain = magnitudeAt(sections, sampleRate, 1000.0)
            val scale = if (gain == 0.0) 1.0 else 1.0 / gain
            // Spread the 1 kHz normalization across sections so no coefficient is huge.
            val each = scale.pow(1.0 / sections.size)
            for (index in sections.indices) {
                sections[index] = sections[index].scaled(each)
            }
            return AWeightingFilter(sections.map { it.toBiquad() }.toTypedArray())
        }

        private data class Coeffs(
            val b0: Double,
            val b1: Double,
            val b2: Double,
            val a1: Double,
            val a2: Double,
        ) {
            fun scaled(scale: Double) = copy(b0 = b0 * scale, b1 = b1 * scale, b2 = b2 * scale)
            fun toBiquad() = Biquad(b0, b1, b2, a1, a2)
        }

        private fun bilinear(
            k: Double,
            b0: Double,
            b1: Double,
            b2: Double,
            a0: Double,
            a1: Double,
            a2: Double,
        ): Coeffs {
            val bb0 = b0 * k * k + b1 * k + b2
            val bb1 = 2.0 * b2 - 2.0 * b0 * k * k
            val bb2 = b0 * k * k - b1 * k + b2
            val aa0 = a0 * k * k + a1 * k + a2
            val aa1 = 2.0 * a2 - 2.0 * a0 * k * k
            val aa2 = a0 * k * k - a1 * k + a2
            return Coeffs(bb0 / aa0, bb1 / aa0, bb2 / aa0, aa1 / aa0, aa2 / aa0)
        }

        private fun magnitudeAt(sections: Array<Coeffs>, sampleRate: Int, frequency: Double): Double {
            val angle = -2.0 * PI * frequency / sampleRate
            val z1 = Complex(cos(angle), sin(angle))
            val z2 = z1 * z1
            var h = Complex(1.0, 0.0)
            for (section in sections) {
                val numerator = Complex(section.b0, 0.0) + Complex(section.b1, 0.0) * z1 + Complex(section.b2, 0.0) * z2
                val denominator = Complex(1.0, 0.0) + Complex(section.a1, 0.0) * z1 + Complex(section.a2, 0.0) * z2
                h *= numerator / denominator
            }
            return h.abs()
        }
    }
}

private data class Complex(val re: Double, val im: Double) {
    operator fun plus(other: Complex) = Complex(re + other.re, im + other.im)
    operator fun times(other: Complex) = Complex(re * other.re - im * other.im, re * other.im + im * other.re)
    operator fun div(other: Complex): Complex {
        val d = other.re * other.re + other.im * other.im
        return Complex((re * other.re + im * other.im) / d, (im * other.re - re * other.im) / d)
    }
    fun abs() = kotlin.math.sqrt(re * re + im * im)
}
