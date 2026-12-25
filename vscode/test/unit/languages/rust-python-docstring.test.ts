import assert from 'node:assert/strict';
import { test } from 'node:test';
import { parseDocstring, type PythonDocstring } from '../../../src/languages/python/docstring.ts';
import { trimIndent } from '../textSupport.ts';

// Ported from PythonDocstringParserTest of the JetBrains plugin.

function parse(content: string, summary = ''): PythonDocstring {
    return parseDocstring(`"""${summary}\n${trimIndent(content)}\n"""`);
}

test('python: docstrings: all quote styles and prefixes are read', () => {
    const literals = [
        '"""Load a file."""', "'''Load a file.'''", '"Load a file."', "'Load a file.'",
        'r"""Load a file."""', "R'Load a file.'", 'u"Load a file."', "U'''Load a file.'''",
        '"""\n    Load a file.\n    """', '"""\\\nLoad a file.\n"""',
    ];
    for (const literal of literals) {
        assert.deepEqual(parseDocstring(literal), { prose: ['Load a file.'], facts: [] }, literal);
    }
});

test('python: docstrings: only escapes of quotes, backslashes, and line breaks are resolved', () => {
    assert.deepEqual(parseDocstring(String.raw`"Split \"a\\b\" at \n and \'x\'."`).prose, [String.raw`Split "a\b" at \n and 'x'.`]);
    assert.deepEqual(parseDocstring(String.raw`r'''Match \"\\d\".'''`).prose, [String.raw`Match \"\\d\".`]);
    assert.deepEqual(parseDocstring('"""One \\\nlong sentence."""').prose, ['One long sentence.']);
});

test('python: docstrings: empty and unterminated literals are tolerated', () => {
    for (const literal of ['', '""""""', "''", '"""', '"""\n\n"""', 'Args']) {
        assert.deepEqual(parseDocstring(literal), { prose: [], facts: [] }, literal);
    }
    assert.deepEqual(parseDocstring('"""Load\n    a file\n').prose, ['Load', 'a file']);
});

test('python: docstrings: prose keeps lines and drops blank ones', () => {
    const { prose } = parse(`
        Summary.

        First paragraph
        on two lines.

            indented example
    `);
    assert.deepEqual(prose, ['Summary.', 'First paragraph', 'on two lines.', 'indented example']);
});

test('python: docstrings: Google sections become facts', () => {
    const { prose, facts } = parse(`
        Send a mail.

        Args:
            to (str | None): Recipient,
                or nobody.

            - subject:  Shown   in the inbox.
            **headers: Extra headers.
        Keyword Args:
            retries: How often to try.
        Returns:
            bool: Whether it was accepted.
            Not whether it was read.
        Raises:
            smtplib.SMTPException: If the server refuses.
            ValueError
        Yields:
            Progress in percent.
        Note:
            Not thread safe.
    `);
    assert.deepEqual(prose, ['Send a mail.']);
    assert.deepEqual(facts, [
        'Parameter to (str | None): Recipient, or nobody.',
        'Parameter subject: Shown in the inbox.',
        'Parameter **headers: Extra headers.',
        'Parameter retries: How often to try.',
        'Returns bool: Whether it was accepted. Not whether it was read.',
        'Raises smtplib.SMTPException: If the server refuses.',
        'Raises ValueError',
        'Yields Progress in percent.',
    ]);
});

test('python: docstrings: only known titles followed by an indented body start a Google section', () => {
    const docstring = parse(`
        Usage notes:
            call it twice
        Note: this is slow.
        Args:
        nothing indented here
        Example:
    `);
    assert.deepEqual(docstring, {
        prose: ['Usage notes:', 'call it twice', 'Note: this is slow.', 'Args:', 'nothing indented here', 'Example:'],
        facts: [],
    });
});

test('python: docstrings: NumPy sections become facts', () => {
    const { prose, facts } = parse(`
        Fit a line.

        Parameters
        ----------
        x, y : array_like
            Coordinates.

            Both of the same length.
        weights: ndarray, optional
        *args
            Passed on.

        Returns
        -------
        float
            The slope.

        See Also
        --------
        polyfit : More general.

        Raises
        ------
        LinAlgError
            If there is no solution.
    `);
    assert.deepEqual(prose, ['Fit a line.']);
    assert.deepEqual(facts, [
        'Parameter x, y (array_like): Coordinates. Both of the same length.',
        'Parameter weights (ndarray, optional)',
        'Parameter *args: Passed on.',
        'Returns float: The slope.',
        'Raises LinAlgError: If there is no solution.',
    ]);
});

test('python: docstrings: an underlined first line is the title', () => {
    const docstring = parse(`
        Mail client
        ===========

        Sends mails.

        Usage
        -----
        Call it.
    `);
    assert.deepEqual(docstring, { prose: ['Mail client', 'Sends mails.'], facts: [] });
    assert.deepEqual(parse('\nParameters\n----------\nx : int\n'), { prose: [], facts: ['Parameter x (int)'] });
});

test('python: docstrings: reStructuredText fields become facts', () => {
    const { prose, facts } = parse(String.raw`
        :class:${'`Mail`'} factory.

        :type to: str
        :param to: Recipient
        :param int retries: How often
            to try
        :param \*args: Passed on
        :type port: int
        :rtype: Mail
        :return: The mail
        :raise ValueError: if to is empty
        :raises ValueError: if it is no address
        :ivar state: Current state
        :unknown field: ignored
        :meta private:

        Trailing remarks are not part of the summary.
    `);
    assert.deepEqual(prose, [':class:`Mail` factory.']);
    assert.deepEqual(facts, [
        'Parameter to (str): Recipient',
        'Parameter retries (int): How often to try',
        'Parameter *args: Passed on',
        'Parameter port (int)',
        'Returns Mail: The mail',
        'Raises ValueError: if to is empty',
        'Raises ValueError: if it is no address',
        'Attribute state: Current state',
    ]);
});

test('python: docstrings: long facts are clipped', () => {
    const [fact = ''] = parse(`Args:\n    x: ${'word '.repeat(60)}\n`, 'Go.').facts;
    assert.equal(fact.length, 160);
    assert.ok(fact.startsWith('Parameter x: word word'));
    assert.ok(fact.endsWith('…'));
});
