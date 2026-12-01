/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fxboomk.fcitx5.android.input.calculator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalculatorExpressionTest {

    @Test
    fun `honors arithmetic precedence`() {
        assertEquals("31", CalculatorExpression.evaluate("12+34-5*6/2"))
    }

    @Test
    fun `supports whitespace decimals and parentheses`() {
        assertEquals(
            "7.5",
            CalculatorExpression.evaluate(" ( 1.5 + 2.5 ) * 2 - .5 "),
        )
    }

    @Test
    fun `supports unary signs`() {
        assertEquals("-6", CalculatorExpression.evaluate("-(2 + 1) * +2"))
    }

    @Test
    fun `formats repeating decimal division with a bounded precision`() {
        assertEquals("0.333", CalculatorExpression.evaluate("1 / 3"))
    }

    @Test
    fun `uses scientific notation for long results`() {
        assertEquals("1.235E12", CalculatorExpression.evaluate("1234567890123"))
        assertEquals("1.235E-6", CalculatorExpression.evaluate("0.0000012345"))
    }

    @Test
    fun `rejects malformed expressions`() {
        assertNull(CalculatorExpression.evaluate("1 + * 2"))
        assertNull(CalculatorExpression.evaluate("(1 + 2"))
        assertNull(CalculatorExpression.evaluate("1 / 0"))
        assertNull(CalculatorExpression.evaluate("1..2"))
    }

    @Test
    fun `extracts the longest valid expression ending at equals`() {
        assertEquals(
            "31",
            CalculatorExpression.extractSuggestion("total: 12 + 34 - 5 * 6 / 2="),
        )
    }

    @Test
    fun `accepts whitespace after equals`() {
        assertEquals("5", CalculatorExpression.extractSuggestion("1.25 * (2 + 2) = "))
    }

    @Test
    fun `extracts an expression after a long text prefix`() {
        val prefix = "x".repeat(400)
        assertEquals(
            "6",
            CalculatorExpression.extractSuggestion("$prefix 1.5 * (2 + 2) ="),
        )
    }

    @Test
    fun `requires equals at the end of the input`() {
        assertNull(CalculatorExpression.extractSuggestion("1 + 2"))
        assertNull(CalculatorExpression.extractSuggestion("1 + 2= text"))
    }

    @Test
    fun `supports factorials of nonnegative integers`() {
        assertSuggestion("1", "0!")
        assertSuggestion("120", "5!")
        assertSuggestion("720", "(2 * 3)!")
        assertSuggestion("12", "2 * 3!")
        assertSuggestion("-6", "-3!")
        assertSuggestion("1", "0.0!")
    }

    @Test
    fun `supports powers with right associativity and mathematical sign precedence`() {
        assertSuggestion("8", "2^3")
        assertSuggestion("512", "2^3^2")
        assertSuggestion("-4", "-2^2")
        assertSuggestion("4", "(-2)^2")
        assertSuggestion("0.125", "2^-3")
        assertSuggestion("2", "4^0.5")
        assertSuggestion("64", "2^3!")
        assertSuggestion("36", "3!^2")
    }

    @Test
    fun `supports square roots and mixed arithmetic`() {
        assertSuggestion("0", "√0")
        assertSuggestion("3", "√9")
        assertSuggestion("1.414", "√2")
        assertSuggestion("3", "√(4 + 5)")
        assertSuggestion("0.5", "√.25")
        assertSuggestion("4", "√√256")
        assertSuggestion("130", "5! + 2^3 + √4")
    }

    @Test
    fun `compares arithmetic results using both keyboard and ASCII operators`() {
        for ((expression, expected) in listOf(
            "3>2" to "true", "2>3" to "false", "2>2" to "false",
            "2<3" to "true", "3<2" to "false", "2<2" to "false",
            "2≥2" to "true", "1≥2" to "false", "3≥2" to "true",
            "2≤2" to "true", "3≤2" to "false", "1≤2" to "true",
            "2>=2" to "true", "1>=2" to "false",
            "2<=2" to "true", "3<=2" to "false",
            "3! + 1 > 2^2" to "true", "√9 ≤ (1+2)" to "true",
            "1 < 2 ≤ 3" to "true", "3 < 2 < 1" to "false",
        )) {
            assertSuggestion(expected, expression)
        }
    }

    @Test
    fun `compares values before rounding their display text`() {
        assertSuggestion("true", "1.0001 > 1")
        assertSuggestion("false", "1.0001 ≤ 1")
        assertSuggestion("true", "0.1 + 0.2 ≥ 0.3")
        assertSuggestion("true", "√3 * √3 >= 3")
        assertSuggestion("true", "(√3)^2 >= 3")
        assertSuggestion("true", "√2 > 1.414213562373095")
        assertSuggestion("true", "(-√3)^2 >= 3")
        assertSuggestion("true", "-√2 < -1.414213562373095")
    }

    @Test
    fun `rejects invalid new operations without suggesting a valid suffix`() {
        for (expression in listOf(
            "(-1)!", "1.5!", "1001!", "3!!", "√(-1)", "√ -1",
            "0^-1", "(-2)^0.5", "2^10001", "2^", "√",
            "1+*2", "1 / 0 + 2", "(1 + 2", "1..2",
            "1 >", "1><2", "1>==2", "1 < 2 <",
        )) {
            assertNull(expression, CalculatorExpression.evaluate(expression))
            assertNull(expression, CalculatorExpression.extractSuggestion("$expression="))
            assertNull(expression, CalculatorExpression.extractSuggestion("result: $expression="))
        }
    }

    @Test
    fun `extracts new operations after prose and previous calculations`() {
        assertEquals("3", CalculatorExpression.extractSuggestion("开方：√9="))
        assertEquals("5", CalculatorExpression.extractSuggestion("1+1=2+3="))
        assertEquals("true", CalculatorExpression.extractSuggestion("1+1=2>=1="))
        assertEquals("false", CalculatorExpression.extractSuggestion("比较：2≤1= "))
    }

    @Test(timeout = 1000)
    fun `bounds expensive operations and formats large powers without expanding them`() {
        assertSuggestion("1E10000", "10^10000")
        assertSuggestion("1E-10000", "10^-10000")
        assertSuggestion("1E5000", "√(10^10000)")
        assertSuggestion("1E500", "(10^1000)^0.5")
        assertSuggestion("1E-500", "(10^-1000)^0.5")
        assertSuggestion("4.024E2567", "1000!")
        assertNull(CalculatorExpression.evaluate("(10^10000)^10000"))
        assertNull(CalculatorExpression.extractSuggestion("1+".repeat(128) + "2="))
    }

    private fun assertSuggestion(expected: String, expression: String) {
        assertEquals(expression, expected, CalculatorExpression.evaluate(expression))
        assertEquals(expression, expected, CalculatorExpression.extractSuggestion("$expression="))
    }
}
