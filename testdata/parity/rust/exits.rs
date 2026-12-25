fn import(path: &Path, strict: bool) -> Result<Vec<Row>, Error> {
    let text = std::fs::read_to_string(path)?.trim().parse::<Table>()?;
    if text.is_empty() {
        return Ok(vec![]);
    }
    ensure!(text.width() < 100, "too wide: {}", text.width());

    println!("{} of {}", text.first()?, path.display());
    log::debug!("opaque {}", text.last()?);
    debug_assert!(text.is_sorted()?, "unsorted: {}", text.first()?);
    writeln!(report(), "{first}", first = dbg!(text.first()?))?;
    let bounds = vec![text.min()?, text.max()?];
    assert_eq!(bounds.len(), limit()?);

    let rows = text.rows().map(|row| {
        if row.len() > 80 {
            return Err(Error::TooLong { line: row.line, limit: 80, file: path.to_owned() });
        }
        row.parse().map_err(Error::from)
    });
    for row in rows {
        match row {
            Ok(row) if row.skip => continue,
            Ok(_) => {}
            Err(_) if !strict => break,
            Err(error) => anyhow::bail!(error),
        }
    }

    let kind = 'search: {
        if strict { break 'search Kind::Strict; }
        Kind::Lenient
    };
    match kind {
        Kind::Strict => todo!(),
        Kind::Lenient => unimplemented!("lenient mode"),
        Kind::Other => panic!(),
    }
    // return is not an exit in a comment, and "break?" not in a string
    let label = "return early? break; panic!()";
    return Err(Error::Unreachable(label));
}
