#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# pylint: disable-next=undefined-variable
if limit > 3:
    limit = 3


# pylint: disable-next=missing-function-docstring
def undescribed(value):
    return value


# Doubles a value
# pylint: disable-next=missing-function-docstring
def doubled(value):
    return 2 * value


# noinspection PyUnusedLocal
# pylint: disable-next=missing-function-docstring
@cached
def halved(value):
    # noinspection PyRedundantParentheses
    return (value / 2)


# pylint: disable=missing-function-docstring
class Table:
    rows = 0


def statements(values):
    # pylint: disable-next=consider-using-enumerate
    for i in range(3):
        values.append(i)

    # Removes them again
    # pylint: disable-next=consider-using-enumerate
    for i in range(3):
        values.pop()

    # ----------------------------
    # pylint: disable-next=use-implicit-booleaness-not-len
    if len(values) > 0:
        values.clear()

    # @step: Check the result
    # pylint: disable-next=use-implicit-booleaness-not-len
    if len(values) == 0:
        return
    # @end

    try:
        values.clear()
    except ValueError:
        # pylint: disable-next=bare-except
        values.append(1)

    # fmt: off
    if values:
        values.clear()
    # fmt: on

    # fmt: off
    # Fills it again
    if not values:
        values.append(1)
    # fmt: on
