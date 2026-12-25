import assert from 'node:assert/strict';
import { test } from 'node:test';
import { isDirectiveForCodeBelow, isToolDirective } from '../../../src/core/lang/toolDirectives.ts';

test('toolDirectives: recognizes directives of common tools', () => {
    const directives = [
        ...['noqa', 'noqa: E501', 'flake8: noqa', 'ruff: noqa: F401', 'type: ignore', 'type: ignore[arg-type]'],
        ...['pylint: disable=invalid-name', 'pyright: basic', 'pragma: no cover', 'isort: skip', 'nosec B101'],
        ...['fmt: off', 'fmt: on', 'fmt: skip'],
        ...['eslint-disable-next-line no-console', 'eslint-enable', '@ts-ignore', '@ts-expect-error: legacy API'],
        ...['@ts-nocheck', 'prettier-ignore', 'biome-ignore lint: reason', 'istanbul ignore next'],
        ...['NOLINT', 'NOLINT(google-explicit-constructor)', 'NOLINTNEXTLINE', 'clang-format off'],
        ...['noinspection JSUnusedGlobalSymbols', '@formatter:off', 'language=SQL', 'NOSONAR'],
        ...['NOPMD', 'NOPMD - generated name', 'CHECKSTYLE:OFF', 'CHECKSTYLE.ON: MagicNumber', 'CHECKSTYLE IGNORE LineLength'],
        ...['cppcheck-suppress unusedFunction', 'cppcheck-suppress[nullPointer]', 'IWYU pragma: keep'],
    ];
    for (const directive of directives) {
        assert.equal(isToolDirective(directive), true, directive);
    }
});

test('toolDirectives: recognizes directives in nested comments', () => {
    assert.equal(isToolDirective('explained here  # noqa: E501'), true);
    assert.equal(isToolDirective('explained here // NOLINT'), true);
});

test('toolDirectives: tells directives for the code below from others', () => {
    const below = [
        ...['// eslint-disable-next-line no-console -- needed', '/* eslint-disable-next-line */', '// tslint:disable-next-line'],
        ...['{/* @ts-expect-error */}', '/** @ts-ignore */', '//@ts-ignore', '  // prettier-ignore', '// biome-ignore lint: reason'],
        ...['/* istanbul ignore else */', '/* c8 ignore next 3 */', '// cspell:disable-next-line'],
        ...['// NOLINTNEXTLINE(foo)', '// explained here // NOLINTNEXTLINE', '// cppcheck-suppress unusedFunction'],
        ...['//noinspection unused', '# noinspection PyUnusedLocal', '# pylint: disable-next=foo', '// language=SQL'],
        ...['// language=JavaScript prefix="(" suffix=")"', '#language=C#'],
        ...['# pragma: allowlist nextline secret', '// CHECKSTYLE IGNORE MagicNumber FOR NEXT 2 LINES'],
    ];
    for (const line of below) {
        assert.equal(isDirectiveForCodeBelow(line), true, line);
        assert.equal(isToolDirective(line.replace(/^[ /*#{]+|[ /*}]+$/g, '')), true, line);
    }
    const others = [
        ...['#!/usr/bin/env python', '# -*- coding: utf-8 -*-', '// @ts-check', '// @ts-nocheck', '/* eslint-disable no-console */'],
        ...['// eslint-disable-line', '// clang-format off', '# fmt: off', '// NOLINTBEGIN', '// NOLINT', '// @formatter:off'],
        ...['// IWYU pragma: keep', '# pylint: disable=foo', '# type: ignore', '# noqa: E501', '/* istanbul ignore file */'],
        ...['/* v8 ignore start */', '// biome-ignore-all lint: reason', '// cppcheck-suppress-begin foo', '// prettier-ignore-start'],
        ...['// CHECKSTYLE:OFF', '// Prose', '', 'foo(); // prettier-ignore', '/* prettier-ignore */ foo();', '/* prettier-ignore'],
        ...['// NOLINTNEXTLINE */', '/* a */ foo(); /* prettier-ignore */', '/* prettier-ignore */ foo(); /* b */'],
        ...["#language='en';", '#language=navigator.language;'],
    ];
    for (const line of others) {
        assert.equal(isDirectiveForCodeBelow(line), false, line);
    }
});

test('toolDirectives: leaves prose alone', () => {
    const prose = [
        ...['type of the value', 'types: ignored here', 'Ignore empty lines', 'see https://eslint.org/eslint-disable'],
        ...['fmt: rounded', 'language of the user', 'no lint errors expected', 'TODO: pragma support'],
        ...['Checkstyle rules apply here', 'IWYU is not used'],
    ];
    for (const text of prose) {
        assert.equal(isToolDirective(text), false, text);
    }
});
