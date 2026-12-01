/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.input.calculator

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.pow

internal object CalculatorExpression {

    private const val MAX_EXPRESSION_LENGTH = 256
    private const val MAX_PLAIN_RESULT_LENGTH = 12
    private const val MAX_DECIMAL_PLACES = 3
    private const val MAX_FACTORIAL = 1000
    private const val MAX_POWER_EXPONENT = 10000
    private val mathContext = MathContext.DECIMAL64

    fun extractSuggestion(textBeforeCursor: String): String? {
        val trimmedEnd = textBeforeCursor.trimEnd()
        if (trimmedEnd.isEmpty() || trimmedEnd.last() != '=') return null

        val expressionEnd = trimmedEnd.length - 1
        if (expressionEnd <= 0) return null

        // Parse the complete mathematical tail, never a valid suffix of an invalid
        // expression (for example, the 1 in √-1). A standalone '=' separates
        // previous calculations, while the '=' in >= or <= belongs to this one.
        var start = expressionEnd
        while (start > 0) {
            val character = trimmedEnd[start - 1]
            if (character == '=' &&
                trimmedEnd.getOrNull(start - 2) !in listOf('<', '>', '=') &&
                trimmedEnd.getOrNull(start) != '='
            ) break
            if (character == '\n' || character == '\r') break
            if (!character.isDigit() && !character.isWhitespace() &&
                character !in ".()+-*/!^√<>≥≤=%‰"
            ) break
            start--
        }
        return evaluate(trimmedEnd.substring(start, expressionEnd).trim())
    }

    fun evaluate(expression: String): String? {
        if (expression.length > MAX_EXPRESSION_LENGTH) return null
        return try {
            Parser(expression).parse()
        } catch (_: ArithmeticException) {
            null
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun format(value: BigDecimal): String {
        if (value.compareTo(BigDecimal.ZERO) == 0) return "0"

        // Decide before setScale/toPlainString, which would expand a large power.
        if (value.abs() >= BigDecimal.ONE.movePointLeft(MAX_DECIMAL_PLACES) &&
            value.precision().toLong() - value.scale() <= MAX_PLAIN_RESULT_LENGTH
        ) {
            val rounded = value.setScale(MAX_DECIMAL_PLACES, RoundingMode.HALF_UP)
            val plain = rounded.stripTrailingZeros().toPlainString()
            if (plain.length <= MAX_PLAIN_RESULT_LENGTH) return plain
        }

        return DecimalFormat(
            "0.###E0",
            DecimalFormatSymbols(Locale.US),
        ).apply {
            roundingMode = RoundingMode.HALF_UP
        }.format(value)
    }

    private class Parser(private val source: String) {
        private var position = 0

        fun parse(): String? {
            var value = parseExpression() ?: return null
            var comparison: Boolean? = null
            while (true) {
                skipWhitespace()
                val operator = when {
                    consume('≥') -> ">="
                    consume('≤') -> "<="
                    consume('>') -> if (consume('=')) ">=" else ">"
                    consume('<') -> if (consume('=')) "<=" else "<"
                    else -> break
                }
                val right = parseExpression() ?: return null
                val order = value.compareTo(right)
                val matches = when (operator) {
                    ">=" -> order >= 0
                    "<=" -> order <= 0
                    ">" -> order > 0
                    else -> order < 0
                }
                comparison = (comparison ?: true) && matches
                value = right
            }
            if (position != source.length) return null
            return comparison?.toString() ?: format(value)
        }

        private fun parseExpression(): BigDecimal? {
            var value = parseTerm() ?: return null
            while (true) {
                skipWhitespace()
                value = when {
                    consume('+') -> value.add(parseTerm() ?: return null, mathContext)
                    consume('-') -> value.subtract(parseTerm() ?: return null, mathContext)
                    else -> return value
                }
            }
        }

        private fun parseTerm(): BigDecimal? {
            var value = parseFactor() ?: return null
            while (true) {
                skipWhitespace()
                value = when {
                    consume('*') -> value.multiply(parseFactor() ?: return null, mathContext)
                    consume('/') -> value.divide(parseFactor() ?: return null, mathContext)
                    else -> return value
                }
            }
        }

        private fun parseFactor(): BigDecimal? {
            skipWhitespace()
            if (consume('+')) return parseFactor()
            if (consume('-')) return parseFactor()?.negate()
            if (consume('√')) return squareRoot(parseFactor() ?: return null)
            return parsePower()
        }

        private fun parsePower(): BigDecimal? {
            val base = parsePostfix() ?: return null
            skipWhitespace()
            // Parsing the exponent as a factor makes powers right-associative
            // and permits negative exponents without changing -2^2 == -(2^2).
            if (consume('^')) return power(base, parseFactor() ?: return null)
            return base
        }

        private fun parsePostfix(): BigDecimal? {
            val value = parsePrimary() ?: return null
            skipWhitespace()
            if (!consume('!')) return value
            val count = value.intValueExact()
            if (count !in 0..MAX_FACTORIAL) return null
            var result = BigDecimal.ONE
            for (factor in 2..count) result = result.multiply(BigDecimal.valueOf(factor.toLong()))
            return result
        }

        private fun parsePrimary(): BigDecimal? {
            skipWhitespace()
            if (consume('(')) {
                val value = parseExpression() ?: return null
                skipWhitespace()
                if (!consume(')')) return null
                return value
            }
            return parseNumber()
        }

        private fun power(base: BigDecimal, exponent: BigDecimal): BigDecimal? {
            if (exponent.abs() > BigDecimal.valueOf(MAX_POWER_EXPONENT.toLong())) return null
            val result = if (exponent.stripTrailingZeros().scale() <= 0) {
                base.pow(exponent.intValueExact(), mathContext)
            } else if (exponent.abs().compareTo(BigDecimal("0.5")) == 0) {
                val root = squareRoot(base) ?: return null
                if (exponent.signum() < 0) BigDecimal.ONE.divide(root, mathContext) else root
            } else {
                if (base.signum() < 0) return null
                val approximate = base.toDouble().pow(exponent.toDouble())
                if (!approximate.isFinite() || approximate == 0.0 && base.signum() != 0) return null
                BigDecimal.valueOf(approximate).round(mathContext)
            }
            val magnitude = result.precision().toLong() - result.scale() - 1
            return result.takeIf { magnitude in -MAX_POWER_EXPONENT..MAX_POWER_EXPONENT }
        }

        private fun squareRoot(value: BigDecimal): BigDecimal? {
            if (value.signum() < 0) return null
            if (value.signum() == 0) return BigDecimal.ZERO
            // BigDecimal.sqrt is unavailable on the oldest supported Android.
            // Keep guard digits through subsequent signs, powers and comparisons.
            val context = MathContext(mathContext.precision + 4, mathContext.roundingMode)
            val exponent = value.precision() - value.scale() - 1
            var guess = BigDecimal.ONE.scaleByPowerOfTen(Math.floorDiv(exponent, 2))
            val two = BigDecimal.valueOf(2)
            repeat(context.precision + 10) {
                val next = guess.add(value.divide(guess, context), context).divide(two, context)
                if (next.compareTo(guess) == 0) return next
                guess = next
            }
            return guess
        }

        private fun parseNumber(): BigDecimal? {
            skipWhitespace()
            val start = position
            var digits = 0
            while (position < source.length && source[position].isDigit()) {
                position++
                digits++
            }
            if (position < source.length && source[position] == '.') {
                position++
                while (position < source.length && source[position].isDigit()) {
                    position++
                    digits++
                }
            }
            if (digits == 0) {
                position = start
                return null
            }
            return BigDecimal(source.substring(start, position))
        }

        private fun consume(character: Char): Boolean {
            if (position >= source.length || source[position] != character) return false
            position++
            return true
        }

        private fun skipWhitespace() {
            while (position < source.length && source[position].isWhitespace()) {
                position++
            }
        }
    }
}
