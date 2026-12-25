#[test]
fn wrapped_assertions() -> Result<(), Error> {
    assert_eq!(
        parse("a long line that makes rustfmt wrap")?,
        limit(),
    );
    assert_ne!(
        rows
            .iter()
            .filter(|row| row.is_valid())
            .map(|row| {
                let size = row.size()?;
                Ok(size * 2)
            })
            .collect::<Vec<_>>(),
        vec![first()?, second()?,],
    );
    assert!(
        parse("valid")?,
    );
    debug_assert_eq!(parse("1")?, 1, "unexpected {}", describe()?,);
    let (size, count) = dbg!(size()?, count().await);
    dbg!(assert!(dbg!(nested()?, 1).0,), last()?);
    assert_eq![left()?, right()?,];
    other_assert!(opaque()?, 1,);
    Ok(())
}
