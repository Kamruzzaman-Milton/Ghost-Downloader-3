package com.example.features

object BatchUrlExpander {
    private val numericRange = Regex("^(\\d+)-(\\d+)(?::(\\d+))?$")
    private val charRange = Regex("^([a-zA-Z])-([a-zA-Z])$")

    private data class DelimitedToken(val range: IntRange, val inner: String)

    private fun findDelimitedTokens(line: String, open: Char, close: Char): List<DelimitedToken> {
        val out = mutableListOf<DelimitedToken>()
        var idx = 0
        while (idx < line.length) {
            val start = line.indexOf(open, idx)
            if (start < 0) break
            val end = line.indexOf(close, start + 1)
            if (end < 0) break
            val nestedOpen = line.indexOf(open, start + 1)
            if (nestedOpen in 0 until end) {
                idx = nestedOpen
                continue
            }
            if (end > start + 1) {
                out.add(DelimitedToken(start..end, line.substring(start + 1, end)))
            }
            idx = end + 1
        }
        return out
    }

    fun hasPattern(input: String): Boolean {
        return input.lines().any { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() && hasExpandableToken(trimmed)
        }
    }

    private fun hasExpandableToken(line: String): Boolean {
        findDelimitedTokens(line, '[', ']').forEach { token ->
            if (numericRange.matches(token.inner) || charRange.matches(token.inner)) return true
        }
        return findDelimitedTokens(line, '{', '}').isNotEmpty()
    }

    fun expandAll(rawInput: String, maxUrls: Int = 300): List<String> {
        val result = linkedSetOf<String>()
        rawInput.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isNotEmpty()) {
                val expanded = expandSingleTemplate(line, maxUrls - result.size)
                result.addAll(expanded)
                if (result.size >= maxUrls) return result.toList()
            }
        }
        return result.toList()
    }

    fun previewCount(rawInput: String, cap: Int = 999): Int {
        var total = 0
        rawInput.lines().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isNotEmpty()) {
                total = (total + countSingleTemplate(line)).coerceAtMost(cap)
            }
        }
        return total
    }

    private fun countSingleTemplate(template: String): Int {
        var count = 1L
        findDelimitedTokens(template, '[', ']').forEach { token ->
            val values = expandBracketToken(token.inner)
            if (values != null) count = (count * values.size).coerceAtMost(10_000L)
        }
        findDelimitedTokens(template, '{', '}').forEach { token ->
            val parts = token.inner.split(',')
            count = (count * parts.size).coerceAtMost(10_000L)
        }
        return count.toInt()
    }

    private fun expandSingleTemplate(template: String, limit: Int): List<String> {
        if (limit <= 0) return emptyList()
        data class TokenSlot(val range: IntRange, val values: List<String>)

        val slots = mutableListOf<TokenSlot>()
        findDelimitedTokens(template, '[', ']').forEach { token ->
            val values = expandBracketToken(token.inner)
            if (values != null) {
                slots.add(TokenSlot(token.range, values))
            }
        }
        findDelimitedTokens(template, '{', '}').forEach { token ->
            val values = token.inner.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            if (values.isNotEmpty()) {
                slots.add(TokenSlot(token.range, values))
            }
        }

        if (slots.isEmpty()) return listOf(template)
        slots.sortBy { it.range.first }

        // Remove overlapping matches defensively
        val cleanSlots = mutableListOf<TokenSlot>()
        var lastEnd = -1
        for (slot in slots) {
            if (slot.range.first > lastEnd) {
                cleanSlots.add(slot)
                lastEnd = slot.range.last
            }
        }

        var current = listOf(StringBuilder())
        var cursor = 0
        for (slot in cleanSlots) {
            val prefix = template.substring(cursor, slot.range.first)
            val nextList = ArrayList<StringBuilder>((current.size * slot.values.size).coerceAtMost(limit))
            outer@ for (sb in current) {
                for (value in slot.values) {
                    val nextSb = StringBuilder(sb).append(prefix).append(value)
                    nextList.add(nextSb)
                    if (nextList.size >= limit) break@outer
                }
            }
            current = nextList
            cursor = slot.range.last + 1
        }
        val tail = template.substring(cursor)
        return current.map { it.append(tail).toString() }
    }

    private fun expandBracketToken(token: String): List<String>? {
        numericRange.matchEntire(token)?.let { m ->
            val startStr = m.groupValues[1]
            val endStr = m.groupValues[2]
            val step = m.groupValues[3].toIntOrNull()?.coerceAtLeast(1) ?: 1
            val start = startStr.toIntOrNull() ?: return null
            val end = endStr.toIntOrNull() ?: return null
            val padWidth = if (startStr.length > 1 && startStr.startsWith('0')) startStr.length else 0
            val out = mutableListOf<String>()
            if (start <= end) {
                var i = start
                while (i <= end && out.size < 500) {
                    out.add(if (padWidth > 0) i.toString().padStart(padWidth, '0') else i.toString())
                    i += step
                }
            } else {
                var i = start
                while (i >= end && out.size < 500) {
                    out.add(if (padWidth > 0) i.toString().padStart(padWidth, '0') else i.toString())
                    i -= step
                }
            }
            return out
        }

        charRange.matchEntire(token)?.let { m ->
            val start = m.groupValues[1][0]
            val end = m.groupValues[2][0]
            val out = mutableListOf<String>()
            if (start <= end) {
                var c = start
                while (c <= end) {
                    out.add(c.toString())
                    c++
                }
            } else {
                var c = start
                while (c >= end) {
                    out.add(c.toString())
                    c--
                }
            }
            return out
        }
        return null
    }
}
