/// Applies the header of a request.
pub fn apply(lines: &[&str]) -> Result<Header, Error> {
    let first = lines.first().ok_or(Error::Empty)?;
    // Values may be missing
    for line in lines {
        let Some((name, value)) = line.split_once(':') else { continue };
        if name == "end" {
            break;
        }
        store(name.parse()?, value.parse()?)?;
    }
    if first.is_empty() {
        return Err(Error::Missing);
    }
    Ok(Header::new(first))
}

/// Unknown versions are a bug of the caller.
pub fn version(number: u8) -> Version {
    match number {
        1 => Version::One,
        _ => panic!("unknown version {number}"),
    }
}
