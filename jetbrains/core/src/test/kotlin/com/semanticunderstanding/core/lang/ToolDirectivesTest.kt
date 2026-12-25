package com.semanticunderstanding.core.lang

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDirectivesTest {

    @Test
    fun recognizesDirectivesOfCommonTools() {
        val directives = listOf(
            "noqa", "noqa: E501", "flake8: noqa", "ruff: noqa: F401", "type: ignore", "type: ignore[arg-type]",
            "pylint: disable=invalid-name", "pyright: basic", "pragma: no cover", "isort: skip", "nosec B101",
            "fmt: off", "fmt: on", "fmt: skip",
            "eslint-disable-next-line no-console", "eslint-enable", "@ts-ignore", "@ts-expect-error: legacy API",
            "@ts-nocheck", "prettier-ignore", "biome-ignore lint: reason", "istanbul ignore next",
            "NOLINT", "NOLINT(google-explicit-constructor)", "NOLINTNEXTLINE", "clang-format off",
            "noinspection JSUnusedGlobalSymbols", "@formatter:off", "language=SQL", "NOSONAR",
            "NOPMD", "NOPMD - generated name", "CHECKSTYLE:OFF", "CHECKSTYLE.ON: MagicNumber", "CHECKSTYLE IGNORE LineLength",
            "cppcheck-suppress unusedFunction", "cppcheck-suppress[nullPointer]", "IWYU pragma: keep",
        )
        for (directive in directives) assertTrue(directive, ToolDirectives.matches(directive))
    }

    @Test
    fun recognizesDirectivesInNestedComments() {
        assertTrue(ToolDirectives.matches("explained here  # noqa: E501"))
        assertTrue(ToolDirectives.matches("explained here // NOLINT"))
    }

    @Test
    fun tellsDirectivesForTheCodeBelowFromOthers() {
        val below = listOf(
            "// eslint-disable-next-line no-console -- needed", "/* eslint-disable-next-line */", "// tslint:disable-next-line",
            "{/* @ts-expect-error */}", "/** @ts-ignore */", "//@ts-ignore", "  // prettier-ignore", "// biome-ignore lint: reason",
            "/* istanbul ignore else */", "/* c8 ignore next 3 */", "// cspell:disable-next-line",
            "// NOLINTNEXTLINE(foo)", "// explained here // NOLINTNEXTLINE", "// cppcheck-suppress unusedFunction",
            "//noinspection unused", "# noinspection PyUnusedLocal", "# pylint: disable-next=foo", "// language=SQL",
            "// language=JavaScript prefix=\"(\" suffix=\")\"", "#language=C#",
            "# pragma: allowlist nextline secret", "// CHECKSTYLE IGNORE MagicNumber FOR NEXT 2 LINES",
        )
        for (line in below) {
            assertTrue(line, ToolDirectives.isForCodeBelow(line))
            assertTrue(line, ToolDirectives.matches(line.trim(' ', '/', '*', '#', '{', '}')))
        }
        val others = listOf(
            "#!/usr/bin/env python", "# -*- coding: utf-8 -*-", "// @ts-check", "// @ts-nocheck", "/* eslint-disable no-console */",
            "// eslint-disable-line", "// clang-format off", "# fmt: off", "// NOLINTBEGIN", "// NOLINT", "// @formatter:off",
            "// IWYU pragma: keep", "# pylint: disable=foo", "# type: ignore", "# noqa: E501", "/* istanbul ignore file */",
            "/* v8 ignore start */", "// biome-ignore-all lint: reason", "// cppcheck-suppress-begin foo", "// prettier-ignore-start",
            "// CHECKSTYLE:OFF", "// Prose", "", "foo(); // prettier-ignore", "/* prettier-ignore */ foo();", "/* prettier-ignore",
            "// NOLINTNEXTLINE */", "/* a */ foo(); /* prettier-ignore */", "/* prettier-ignore */ foo(); /* b */",
            "#language='en';", "#language=navigator.language;",
        )
        for (line in others) assertFalse(line, ToolDirectives.isForCodeBelow(line))
    }

    @Test
    fun leavesProseAlone() {
        val prose = listOf(
            "type of the value", "types: ignored here", "Ignore empty lines", "see https://eslint.org/eslint-disable",
            "fmt: rounded", "language of the user", "no lint errors expected", "TODO: pragma support",
            "Checkstyle rules apply here", "IWYU is not used",
        )
        for (text in prose) assertFalse(text, ToolDirectives.matches(text))
    }
}
