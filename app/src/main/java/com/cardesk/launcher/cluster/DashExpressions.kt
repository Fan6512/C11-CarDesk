package com.cardesk.launcher.cluster

import kotlin.math.abs

private typealias Eval = (Map<String, Any>, Long) -> Any?

internal class DashExpressions {
    private val compiled = mutableMapOf<String, Eval>()
    private val template = Regex("""\{\{(.*?)}}""")
    var values: Map<String, Any> = emptyMap()
    var time = 0L

    fun evaluate(source: String): Any? {
        val code = source.trim().removeSurrounding("{{", "}}").trim()
        return compiled.getOrPut(code) { Parser(code).parse() }(values, time)
    }

    fun expand(text: String) = template.replace(text) { evaluate(it.groupValues[1])?.toString() ?: "--" }

    private class Parser(val source: String) {
        var index = 0

        fun accept(s: String): Boolean {
            while (source.getOrNull(index)?.isWhitespace() == true) index++
            if (!source.startsWith(s, index)) return false
            index += s.length
            return true
        }

        fun parse(): Eval {
            val result = expression()
            require(accept("") && index == source.length) { source }
            return result
        }

        fun expression(level: Int = 0): Eval {
            if (level == operators.size) return atom()
            var result = expression(level + 1)
            while (true) {
                val op = operators[level].firstOrNull { accept(it) } ?: break
                val left = result
                val right = expression(level + 1)
                result = { data, time ->
                    val a = left(data, time)
                    when (op) {
                        "&&" -> truth(a) && truth(right(data, time))
                        "||" -> truth(a) || truth(right(data, time))
                        else -> binary(a, op, right(data, time))
                    }
                }
            }
            if (level != 0 || !accept("?")) return result
            val yes = expression()
            require(accept(":")) { source }
            val no = expression()
            return { data, time -> (if (truth(result(data, time))) yes else no)(data, time) }
        }

        fun atom(): Eval {
            if (accept("(")) return expression().also { require(accept(")")) { source } }
            if (accept("!")) {
                val inner = atom()
                return { d, t -> !truth(inner(d, t)) }
            }
            if (accept("-")) {
                val inner = atom()
                return { d, t -> number(inner(d, t))?.unaryMinus() }
            }
            val token = word.matchAt(source, index)?.value ?: error(source)
            index += token.length
            if (token.first() in "'\"") return { _, _ -> token.drop(1).dropLast(1) }
            token.toDoubleOrNull()?.let { n -> return { _, _ -> n } }
            if (token in listOf("true", "false")) return { _, _ -> token.toBoolean() }
            if (!accept("(")) return { d, _ -> d[token] }
            val args = mutableListOf(expression())
            while (accept(",")) args.add(expression())
            require(accept(")")) { source }
            return { d, t ->
                fun arg(i: Int) = args[i](d, t)
                fun num(i: Int) = number(arg(i)) ?: Double.NaN
                when (token) {
                    "if" -> arg(if (truth(arg(0))) 1 else 2)
                    "cycle" -> (t / (1000 * num(0)).toLong().coerceAtLeast(1)) % num(1).toInt().coerceAtLeast(1)
                    "notEmpty" -> !arg(0)?.toString().isNullOrEmpty()
                    "abs" -> abs(num(0))
                    "min" -> minOf(num(0), num(1))
                    "max" -> maxOf(num(0), num(1))
                    "clamp" -> num(0).coerceIn(num(1), num(2))
                    else -> error("Unknown function $token")
                }
            }
        }
    }

    companion object {
        private val word = Regex("""'[^']*'|"[^"]*"|[\w.]+""")
        private val operators = listOf(listOf("||"), listOf("&&"), listOf("==", "!="),
            listOf(">=", "<=", ">", "<"), listOf("+", "-"), listOf("*", "/", "%"))

        fun truth(v: Any?) = when (v) {
            null, false, "", "false", "0" -> false
            is Number -> v.toDouble() != 0.0 && v.toDouble().isFinite()
            else -> true
        }

        private fun number(v: Any?) = v?.toString()?.toDoubleOrNull()

        private fun binary(a: Any?, op: String, b: Any?): Any? {
            val x = number(a) ?: Double.NaN
            val y = number(b) ?: Double.NaN
            return when (op) {
                "==" -> a == b || x == y
                "!=" -> a != b && x != y
                ">=" -> x >= y
                "<=" -> x <= y
                ">" -> x > y
                "<" -> x < y
                "+" -> if (a is String || b is String) (a ?: "--").toString() + (b ?: "--") else x + y
                "-" -> x - y
                "*" -> x * y
                "/" -> x / y
                else -> x % y
            }
        }
    }
}
